package io.clairveil.wallet

import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditContextV2
import io.clairveil.core.audit.v2.AuditEncryption
import io.clairveil.core.audit.v2.AuditEncryptionProvider
import io.clairveil.core.audit.v2.AuditEnvelopeV2
import io.clairveil.core.audit.v2.AuditFieldCipher
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.audit.v2.AuditPlaintext
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.encoding.Hex
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.merkle.TreeState
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.NoteSource
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.core.query.CommitmentPathsAtRoot
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.runtime.AuditConfigurationV2
import io.clairveil.core.runtime.AuditKeyQueryV2
import io.clairveil.core.runtime.PrivacyBlockId
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanOutputV2
import io.clairveil.core.scan.PrivacyScanPageV2
import io.clairveil.core.scan.PrivacyScanSummaryV2
import io.clairveil.core.transaction.TxResult
import io.clairveil.core.types.Bytes32
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.operation.v2.ClairveilV2Submitter
import io.clairveil.prover.v2.AuditFieldProver
import io.clairveil.prover.v2.UnverifiedAuditProof
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.query.runtime.PinnedRuntimeQueries
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.StoredNote
import io.clairveil.support.RealWalletFixture
import org.json.JSONObject
import java.math.BigInteger
import java.nio.ByteBuffer
import java.util.Collections

/** Both independently decryptable helper outputs have real paths from the frozen transfer witness. */
internal class PointHelperWithdrawalFixture(val f: RealWalletFixture) : AutoCloseable {
    private val runtime = f.real.runtime
    private val material = f.material
    val asset = AssetId("uclair")
    val scope = PrivacyNoteScope.auditV2(runtime.chain, "privacy", material.shieldedAddress.encoded, runtime.trust.networkNonce)
    val receiptHeight = 19L
    val receipt = TxResult("0x" + "13".repeat(32), receiptHeight)
    val root = requireNotNull(f.prepared.intent.merkleRoot)
    val primary = row(f.inputs.first().note, receiptHeight, receipt.txHash)
    val change = row(f.inputs.last().note, receiptHeight, receipt.txHash)
    val amount = primary.note.amount
    private val recipient = "0x" + "31".repeat(20)
    private val expiry = f.prepared.intent.expiresAtUnix
    private val parents = listOf(rowWithAmount(10, 532, 5), rowWithAmount(amount - BaseUnits.of(10), 533, 6))
    val effects = ClairveilHelperEffects(
        scope,
        asset,
        parents.map { requireNotNull(it.nullifier) },
        listOf(primary.commitment, change.commitment),
        listOf(encrypt(primary, 0), encrypt(change, 1))
    )
    val legacyEffects = ClairveilHelperEffects(scope, asset, effects.inputs, effects.outputs)
    val notes = InMemoryClairveilNoteStore()
    val storage = ClairveilStorage(notes, ClairveilReservationIndex(InMemoryClairveilNoteReservationStore(), ByteArray(32) { 3 })) { PrivacySubmissionObserver.untracked }

    data class PointRequest(val height: Long, val ids: List<Bytes32>)
    val scanHeights = Collections.synchronizedList(mutableListOf<Long>())
    val blockHeights = Collections.synchronizedList(mutableListOf<Long>())
    val treeHeights = Collections.synchronizedList(mutableListOf<Long>())
    val pathRequests = Collections.synchronizedList(mutableListOf<PointRequest>())
    val nullifierRequests = Collections.synchronizedList(mutableListOf<PointRequest>())
    var head = 20L
    var blockHashes = true
    var missingBlocks = emptySet<Long>()
    var receiptFork = 0
    var previousTreeSize = 0L
    var previouslySpent = emptySet<Bytes32>()
    var receiptSpent = effects.inputs.toSet()
    var spent = effects.inputs.toSet()
    var unknown = emptySet<Bytes32>()
    var changeTree: (Long, TreeState) -> TreeState = { _, tree -> tree }
    var changePaths: (Long, CommitmentPathsAtRoot) -> CommitmentPathsAtRoot = { _, paths -> paths }
    var rejectedCompanionPaths = emptySet<Bytes32>()
    var afterSplitProof: () -> Unit = {}
    var beforeSend: () -> Unit = {}
    var broadcasts = 0
    var withdrawalProofRequests = 0
        private set
    private var companionDiscovery: PrivacyScanPageV2? = null

    private val api: ClairveilPrivacyReadApi = object : ClairveilPrivacyReadApi by f.api, PinnedRuntimeQueries by runtime.api {
        override suspend fun blockId(height: Long?): PrivacyBlockId? {
            val at = height ?: head
            blockHeights += at
            if (!blockHashes || at > head || at in missingBlocks) return null
            val hash = ByteBuffer.allocate(32).putLong(at).putInt(if (at == receiptHeight) receiptFork else 0).array()
            return PrivacyBlockId(runtime.chain, at, Bytes32.from(hash))
        }

        override suspend fun getAuditConfigurationV2(stateHeight: Long?): AuditConfigurationV2 =
            f.api.getAuditConfigurationV2(20).let { AuditConfigurationV2(it.networkNonce, it.initialHeight, it.circuitIdentity, stateHeight ?: head) }

        override suspend fun getAuditKeyScheduleV2(stateHeight: Long?) = f.api.getAuditKeyScheduleV2(20).copy(stateHeight = stateHeight ?: head)

        override suspend fun getAuditKeyV2(epoch: BigInteger, stateHeight: Long?): AuditKeyQueryV2 =
            f.api.getAuditKeyV2(epoch, 20).let { AuditKeyQueryV2(it.record, it.storeKey, stateHeight ?: head) }

        override suspend fun getTreeStateAtHeight(stateHeight: Long): TreeState {
            require(stateHeight in receiptHeight - 1..head)
            treeHeights += stateHeight
            val tree = if (stateHeight < receiptHeight) TreeState(previousRoot(), stateHeight, previousTreeSize) else TreeState(root, stateHeight, f.inputs.size.toLong())
            return changeTree(stateHeight, tree)
        }

        override suspend fun getCommitmentPathsAtRoot(commitments: List<Bytes32>, root: Bytes32, snapshotHeight: Long, stateHeight: Long?): CommitmentPathsAtRoot {
            val height = requireNotNull(stateHeight)
            require(height in receiptHeight..head && root == this@PointHelperWithdrawalFixture.root)
            pathRequests += PointRequest(height, commitments.toList())
            // A synthetic path lets a stale candidate reach the authoritative initial nullifier check.
            // Only the alternate's real fixture path can reach witness generation and verification.
            val known = commitments.map { if (it in rejectedCompanionPaths) primary.commitment else it }
            val result = f.api.getCommitmentPathsAtRoot(known, root, snapshotHeight, height)
            return changePaths(
                height,
                result.copy(
                    snapshotHeight = receiptHeight,
                    paths = result.paths.zip(commitments) { path, id -> path.copy(commitment = id) }
                )
            )
        }

        override suspend fun checkNullifiersAtHeight(nullifiers: List<Bytes32>, stateHeight: Long): List<NullifierStatus> {
            require(stateHeight in receiptHeight - 1..head)
            nullifierRequests += PointRequest(stateHeight, nullifiers.toList())
            val spentAtHeight = when {
                stateHeight < receiptHeight -> previouslySpent
                stateHeight == receiptHeight -> receiptSpent
                else -> spent
            }
            return nullifiers.map { id ->
                if (id in unknown) NullifierStatus.unknown(id) else NullifierStatus.fromUsed(id, id in spentAtHeight)
            }
        }

        override suspend fun getPrivacyScanAtHeight(cursor: PrivacyScanCursorV1, stateHeight: Long): PrivacyScanPageV2 {
            scanHeights += stateHeight
            return companionDiscovery?.takeIf { it.nextCursor.advancesFrom(cursor) }
                ?: PrivacyScanPageV2(emptyList(), emptyList(), cursor, hasMore = false)
        }
    }

    private val withdrawProving by lazy {
        val vector = JSONObject(requireNotNull(javaClass.getResourceAsStream("/conformance/point_helper_withdraw_v2.json")).bufferedReader().use { it.readText() })
        val jvm = JvmClairveilCryptography.forDevelopmentOnly()
        val crypto = object : ClairveilCryptography by jvm {
            override val auditEncryption: AuditEncryptionProvider = object : AuditEncryptionProvider {
                override fun encrypt(context: AuditContextV2, plaintext: AuditPlaintext): AuditEncryption {
                    val envelope = AuditEnvelopeV2.parse(AuditKind.WITHDRAW, 1, 0, Hex.decode(vector.getString("audit_envelope_hex")))
                    val scalar = Hex.decode(vector.getString("synthetic_audit_scalar_hex"))
                    return try { AuditEncryption.fromProvider(context, envelope, AuditFieldCipher.computeRoot(context, envelope), scalar) } finally { scalar.fill(0) }
                }
            }
        }
        ClairveilProving(
            AuditFieldProver { request ->
                withdrawalProofRequests++
                UnverifiedAuditProof(request.publicInputs.circuit, request.artifactHash, request.publicInputs.fields, Hex.decode(vector.getString("proof_hex")))
            },
            f.real.artifacts,
            crypto
        )
    }

    private val splitProving by lazy {
        val repeatableOutputs = object : ClairveilCryptography by f.crypto {
            override fun createNote(asset: AssetId, amount: BaseUnits, recipient: ShieldedAddress, memo: String?): ClairveilNote {
                if (f.noteIndex == f.outputs.size) f.noteIndex = 0
                return f.crypto.createNote(asset, amount, recipient, memo)
            }
        }
        ClairveilProving(
            AuditFieldProver { request -> f.proving.prover.prove(request).also { afterSplitProof() } },
            f.real.artifacts,
            repeatableOutputs
        )
    }

    fun reopen(split: Boolean = false) = ClairveilWallet(
        runtime.trust,
        api,
        material,
        storage,
        if (split) splitProving else withdrawProving,
        Hex::decode,
        { error("Unexpected funding signature") },
        {
            ClairveilV2Submitter { _, observer ->
                beforeSend()
                observer.beforeBroadcast(byteArrayOf(8), "test-hash")
                broadcasts++
                error("Unexpected broadcast")
            }
        },
        { 100 }
    )

    suspend fun seed(legacy: Boolean = false, companionState: NoteSpendState? = null, includeOlderExact: Boolean = true) {
        require(f.kind == AuditKind.TRANSFER)
        notes.bindScope(scope)
        val other = (1..8).map { rowWithAmount(it.toLong(), 700L + it, 8) }
        val discovered = when {
            legacy -> listOf(primary, change, rowWithAmount(amount, 617, 10))
            companionState != null -> listOf(row(primary.note, 9, "cached-companion").copy(state = companionState))
            includeOlderExact -> listOf(rowWithAmount(amount, 617, 10)) // Never fall back to this older exact note.
            else -> emptyList()
        }
        notes.upsert(parents + other + discovered)
    }

    /** The compatibility scan discovers the older deposit and also sees the already point-verified zero helper. */
    suspend fun discoverCompanionDeposit(effects: ClairveilHelperEffects) {
        val audit = f.real.snapshots.load().runtime.auditKey
        fun deposit(
            sequence: Long,
            height: Long,
            txHash: ByteArray,
            recovery: ClairveilHelperOutput,
            leafIndex: Long
        ): Pair<PrivacyScanSummaryV2, PrivacyScanOutputV2> {
            val summary = PrivacyScanSummaryV2(
                globalSequence = sequence,
                height = height,
                txHash = txHash,
                eventType = "deposit",
                outputCount = 1,
                circuitSetId = AuditContextV2.CIRCUIT_SET_ID,
                payloadVersion = "privacy-fixed-v2",
                auditKeyId = audit.key.keyId.toHex(),
                auditTargetPubKey = audit.key.point64(),
                effectId = ByteArray(32) { sequence.toByte() },
                auditEpoch = audit.epoch
            )
            val output = PrivacyScanOutputV2(
                globalSequence = sequence,
                height = height,
                outputIndex = 0,
                effectId = summary.effectId,
                commitment = recovery.commitment,
                encryptedNote = recovery.ciphertext,
                leafIndex = leafIndex,
                leafIndexFound = true,
                circuitSetId = summary.circuitSetId,
                payloadVersion = summary.payloadVersion,
                auditKeyId = summary.auditKeyId,
                auditTargetPubKey = summary.auditTargetPubKey,
                txHash = txHash,
                eventType = summary.eventType,
                auditEpoch = summary.auditEpoch
            )
            return summary to output
        }
        val older = V2NoteCipher().encryptDeposit(primary.note, material)
        val companion = ClairveilHelperOutput(primary.commitment, older.envelope.toByteArray(), older.viewTag)
        val (summaries, outputs) = listOf(
            deposit(1, 9, ByteArray(32) { 11 }, companion, f.inputs.first().merklePath.leafIndex),
            deposit(2, receiptHeight, Hex.decode(receipt.txHash), effects.recoveryOutputs.single(), f.inputs.last().merklePath.leafIndex)
        ).unzip()
        companionDiscovery = PrivacyScanPageV2(
            summaries,
            outputs,
            PrivacyScanCursorV1(scope.chainId, receiptHeight, 2),
            hasMore = false
        )
    }

    suspend fun prepare(on: ClairveilWallet) = on.prepareWithdrawStep(asset, amount, recipient, expiry, selfView = false)

    suspend fun prepareSplit(on: ClairveilWallet) = on.prepareWithdrawStep(asset, f.outputs.first().amount, recipient, expiry, selfView = false)

    suspend fun complete(on: ClairveilWallet = reopen(), recorded: ClairveilHelperEffects = effects) =
        on.prepareAfterHelper(recorded, receipt.txHash, receipt) { prepare(this) }

    fun zeroHelper(): ClairveilHelperEffects {
        previousTreeSize = 1L
        val recovery = V2NoteCipher().encryptDeposit(change.note, material)
        return ClairveilHelperEffects(
            scope,
            asset,
            emptyList(),
            listOf(change.commitment),
            listOf(ClairveilHelperOutput(change.commitment, recovery.envelope.toByteArray(), recovery.viewTag))
        )
    }

    fun encrypt(note: StoredNote, index: Int, commitment: Bytes32 = note.commitment): ClairveilHelperOutput {
        val recovery = V2NoteCipher().encryptTransfer(note.note, index)
        return ClairveilHelperOutput(commitment, recovery.envelope.toByteArray(), recovery.viewTag)
    }

    fun row(note: ClairveilNote, height: Long, tx: String): StoredNote {
        val sourced = note.withMetadata(origin = NoteSource(height, tx))
        val identity = sourced.verifiedIdentity()
        return StoredNote(runtime.chain, identity.commitment, sourced, nullifier = identity.nullifier)
    }

    private fun rowWithAmount(value: Long, salt: Long, height: Long) = rowWithAmount(BaseUnits.of(value), salt, height)

    private fun rowWithAmount(value: BaseUnits, salt: Long, height: Long): StoredNote =
        row(primary.note.copy(amount = value, randomness = BigInteger.valueOf(salt)), height, "older-$height")

    private fun previousRoot(): Bytes32 = when (previousTreeSize) {
        0L -> emptyTreeRoot
        1L -> {
            val domain = GoClairveilCompat.domainFieldV1("clairveil.note-tree-node.v1")
            val single = (0L until 32).fold(BigInteger(1, primary.commitment.toByteArray())) { current, level ->
                GoClairveilCompat.mimcHash(domain, BigInteger.valueOf(level), current, BigInteger.ZERO)
            }
            Bytes32.from(V2Encoding.field(single))
        }
        else -> root
    }

    override fun close() = storage.close()

    companion object {
        private val emptyTreeRoot by lazy {
            val domain = GoClairveilCompat.domainFieldV1("clairveil.note-tree-node.v1")
            val root = (0L until 32).fold(BigInteger.ZERO) { empty, level ->
                GoClairveilCompat.mimcHash(domain, BigInteger.valueOf(level), empty, empty)
            }
            Bytes32.from(V2Encoding.field(root))
        }
    }
}
