package io.clairveil.wallet

import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.merkle.TreeState
import io.clairveil.core.merkle.requireMembership
import io.clairveil.core.note.NoteSource
import io.clairveil.core.note.v2.V2NoteRecovery
import io.clairveil.core.query.NullifierUsage
import io.clairveil.core.query.PrivacyBlockSource
import io.clairveil.core.runtime.PrivacyBlockId
import io.clairveil.core.transaction.TxResult
import io.clairveil.core.types.Bytes32
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.NoteReservationPolicy
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.StoredNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.math.BigInteger

/** Reconcile only the journaled V2 effects. This never runs discovery or publishes inventory state. */
internal object PointHelperProjection {
    /** Only this signals that the caller may switch to the scoped scan-based compatibility path. */
    class Unavailable : IllegalStateException("Height-pinned helper observation is not supported")

    internal val emptyTreeRoot: Bytes32 by lazy {
        val domain = GoClairveilCompat.domainFieldV1("clairveil.note-tree-node.v1")
        var root = BigInteger.ZERO
        repeat(32) { root = GoClairveilCompat.mimcHash(domain, BigInteger.valueOf(it.toLong()), root, root) }
        Bytes32.from(V2Encoding.field(root))
    }

    suspend fun observe(
        session: WalletSession,
        effects: ClairveilHelperEffects,
        receipt: TxResult,
        recoverCompanions: (suspend () -> List<StoredNote>?)? = null
    ): HelperProjection? = withContext(Dispatchers.IO) {
        require(effects.scope == session.scope) { "Helper belongs to another wallet or network" }
        val height = requireNotNull(receipt.heightOrBlock)
        require(height > 0 && receipt.txHash.isNotBlank()) { "Helper receipt must identify a committed transaction" }
        // Bad encrypted metadata must not be reinterpreted as a legacy intent.
        val outputs = recover(session, effects, NoteSource(height, receipt.txHash))
        val blocks = session.api as? PrivacyBlockSource ?: throw Unavailable()
        val current = pointQuery { session.reads.runtime() } ?: return@withContext null
        if (current.stateHeight < height) return@withContext null
        require(height >= current.trust.initialHeight) { "Helper receipt is below the trusted chain's initial height" }
        val tip = current.block ?: throw Unavailable()
        // No committed prior tree exists at the configured start. Do not assume a genesis tree is empty.
        if (height == current.trust.initialHeight) throw Unavailable()
        val previousHeight = height - 1
        val (receiptBlock, previousBlock) = coroutineScope {
            val checkpoint = async { session.verifyHelperCheckpoint(current) }
            val previous = async { blockAt(blocks, tip.chainId, previousHeight) }
            val receiptId = if (height == tip.height) tip else blockAt(blocks, tip.chainId, height)
            checkpoint.await()
            receiptId to previous.await()
        }
        if (receiptBlock == null || previousBlock == null) return@withContext null

        val recoveredNullifiers = outputs.map { requireNotNull(it.nullifier) }
        val visible = coroutineScope {
            val previousTree = async { treeAt(session.api, previousHeight) }
            val earlier = async {
                verifyNullifiers(session.api, effects.inputs, previousHeight, NullifierUsage.VERIFIED_UNSPENT, "A helper input was already spent before the receipt")
            }
            val consumed = async { verifyNullifiers(session.api, effects.inputs, height, NullifierUsage.SPENT) }
            // Never mix public consumed inputs and unspent private output nullifiers in one request.
            // The operator still observes these individual requests; this does not provide unlinkability.
            val unspent = async {
                verifyNullifiers(session.api, recoveredNullifiers, tip.height, NullifierUsage.VERIFIED_UNSPENT, "A confirmed helper output is already spent")
            }
            val receiptTree = treeAt(session.api, height)
            val prior = previousTree.await()
            val included = receiptTree != null && prior != null && verifyReceiptMembership(session.api, effects.outputs, receiptTree, prior.size, height)
            included && earlier.await() && consumed.await() && unspent.await()
        }
        if (!visible || outputsReserved(session.reservations, recoveredNullifiers)) return@withContext null

        // Both historical membership and current nullifiers must belong to the pinned chain.
        val stable = coroutineScope {
            listOf(previousBlock, receiptBlock, tip).distinct().map { async { stillCanonical(blocks, it) } }.awaitAll().all { it }
        }
        if (!stable) return@withContext null
        session.material.requireOpen()

        val evidence = HelperChainEvidence.bindPoint(blocks, current, receiptBlock)
        val excluded = (effects.inputs + recoveredNullifiers).toSet()
        val ownCommitments = effects.outputs.toSet()
        HelperProjection.fromPointEvidence(outputs.map { it.copy(state = NoteSpendState.VERIFIED_UNSPENT) }, evidence, recoverCompanions) {
            session.notes.localHelperCandidates(effects.asset, excluded).filter { it.commitment !in ownCommitments }
        }
    }

    private fun recover(session: WalletSession, effects: ClairveilHelperEffects, source: NoteSource): List<StoredNote> {
        val material = session.material
        material.requireOpen()
        val deposit = effects.inputs.isEmpty()
        val kind = if (deposit) V2EnvelopeKind.DEPOSIT_NOTE else V2EnvelopeKind.TRANSFER_NOTE
        val recovery = effects.recoveryOutputs
        require(recovery.map { it.commitment } == effects.outputs) { "Recovery envelopes do not match the helper output order" }
        val assetField = GoClairveilCompat.assetIdField(effects.asset.value)
        val distinctNullifiers = effects.inputs.toMutableSet()
        effects.inputs.forEach { V2Encoding.field(it.toByteArray(), nonzero = true) }
        return recovery.mapIndexed { index, output ->
            V2Encoding.field(output.commitment.toByteArray(), nonzero = true)
            val envelope = V2EncryptedEnvelope.decode(output.ciphertext, kind)
            val viewTag = output.viewTag
            require(viewTag.size == if (deposit) 0 else 2) { "Invalid helper output view tag" }
            val note = requireNotNull(session.proving.cryptography.recover(V2NoteRecovery(envelope, viewTag), material, output.commitment, index, effects.asset)) {
                "Cannot recover the journaled helper output for this wallet"
            }
            val identity = note.verifiedIdentity()
            require(identity.commitment == output.commitment && distinctNullifiers.add(identity.nullifier)) { "Unrelated or duplicate helper output identity" }
            require(note.assetId == effects.asset && note.assetField == assetField && note.recipient.encoded == material.shieldedAddress.encoded) {
                "Helper output belongs to another asset or wallet"
            }
            require(!deposit || note.amount.isZero()) { "A deposit helper must create a zero note" }
            StoredNote(effects.scope.chainId, identity.commitment, note.withMetadata(origin = source), nullifier = identity.nullifier)
        }
    }

    private suspend fun treeAt(api: ClairveilPrivacyReadApi, height: Long): TreeState? = pointQuery { api.getTreeStateAtHeight(height) }?.also { tree ->
        require(tree.height in 0..height && tree.size in 0..(1L shl 32) && (tree.depth == 0 || tree.depth == 32)) { "Invalid helper receipt tree bounds" }
        V2Encoding.field(tree.root.toByteArray(), nonzero = tree.size > 0)
        // The REST decoder supports omitted protobuf zero counts. A missing count on a nonempty tree is not absence.
        require(tree.size != 0L || tree.root == emptyTreeRoot) { "An empty helper receipt tree must have the canonical empty root" }
    }

    private suspend fun verifyReceiptMembership(api: ClairveilPrivacyReadApi, outputs: List<Bytes32>, tree: TreeState, previousSize: Long, height: Long): Boolean {
        require(previousSize <= tree.size) { "Helper receipt tree regressed" }
        if (tree.size < outputs.size) return false
        val paths = pointQuery { api.getCommitmentPathsAtRoot(outputs, tree.root, stateHeight = height) } ?: return false
        require(paths.root == tree.root && paths.leafCount == tree.size && paths.snapshotHeight in 0..height) { "Helper paths do not match the receipt tree" }
        val pathCommitments = paths.paths.map { it.commitment }
        require(pathCommitments.distinct().size == pathCommitments.size && pathCommitments.all { it in outputs }) { "Unrelated or duplicate helper paths" }
        require(paths.paths.map { it.leafIndex }.distinct().size == paths.paths.size) { "Duplicate helper leaf positions" }
        for (path in paths.paths) {
            require(path.leafIndex in previousSize until tree.size) { "Helper leaf was not appended at the receipt height" }
            MerklePath(tree.root, path.siblings, path.leafIndex, path.pathHelper).requireMembership(path.commitment, tree.root)
        }
        return paths.paths.size == outputs.size
    }

    private suspend fun verifyNullifiers(
        api: ClairveilPrivacyReadApi,
        requested: List<Bytes32>,
        height: Long,
        expected: NullifierUsage,
        rejectSpent: String? = null
    ): Boolean {
        if (requested.isEmpty()) return true
        val statuses = pointQuery { api.checkNullifiersAtHeight(requested, height) } ?: return false
        val byId = statuses.associateBy { it.nullifier }
        require(byId.size == statuses.size && byId.keys.all { it in requested }) { "Unrelated or duplicate helper nullifier evidence" }
        if (rejectSpent != null) check(statuses.none { it.used }) { rejectSpent }
        return requested.all { byId[it]?.usage == expected }
    }

    private suspend fun outputsReserved(reservations: ClairveilNoteReservationManager, outputs: List<Bytes32>): Boolean {
        var reserved = false
        for (id in outputs) {
            val records = reservations.store.findReservationsByLookupKey(reservations.ownerKeyId, reservations.lookupKeyForNullifier(id))
            check(records.none { it.status == NoteReservationStatus.CONFIRMED_SPENT }) { "A confirmed helper output is already spent" }
            reserved = reserved || records.any { NoteReservationPolicy.isActive(it.status) }
        }
        return reserved
    }

    private suspend fun blockAt(blocks: PrivacyBlockSource, chainId: String, height: Long): PrivacyBlockId? = pointQuery { blocks.blockId(height) }?.also {
        require(it.chainId == chainId && it.height == height) { "Query returned an unrelated helper block" }
    }

    private suspend fun stillCanonical(blocks: PrivacyBlockSource, anchor: PrivacyBlockId): Boolean {
        val canonical = pointQuery { blocks.blockId(anchor.height) } ?: return false
        check(canonical == anchor) { "Canonical block changed during helper observation" }
        return true
    }

    private suspend fun <T> pointQuery(read: suspend () -> T): T? = try {
        read()
    } catch (error: ClairveilException) {
        when (error.code) {
            ClairveilErrorCode.UNSUPPORTED_OPERATION -> throw Unavailable()
            ClairveilErrorCode.NETWORK_ERROR, ClairveilErrorCode.QUERY_UNAVAILABLE -> null
            else -> throw error
        }
    } catch (_: UnsupportedOperationException) {
        throw Unavailable()
    }
}
