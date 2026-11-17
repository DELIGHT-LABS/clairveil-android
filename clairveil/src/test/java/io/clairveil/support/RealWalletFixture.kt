package io.clairveil.support

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditEncryption
import io.clairveil.core.audit.v2.AuditEncryptionProvider
import io.clairveil.core.audit.v2.AuditFieldCipher
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.encoding.Hex
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.merkle.TreeState
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.NoteCommitments
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.query.AssetRegistryEntry
import io.clairveil.core.query.AssetRegistryLookup
import io.clairveil.core.query.CommitmentPathAtRoot
import io.clairveil.core.query.CommitmentPathsAtRoot
import io.clairveil.core.transaction.v2.V2OutputPreparation
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.v2.AuditFieldProver
import io.clairveil.prover.v2.GnarkAuditWitness
import io.clairveil.prover.v2.UnverifiedAuditProof
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.wallet.ClairveilCryptography
import io.clairveil.wallet.ClairveilProving
import io.clairveil.wallet.JvmClairveilCryptography
import java.math.BigInteger

/** Frozen real proofs exercise the default native verifier; chain submission remains a test double. */
internal class RealWalletFixture private constructor(val real: RealProofFixture, val prepared: AuditProofPreparation) : AutoCloseable {
    val kind = prepared.intent.kind
    val c = real.vectors.cases[kind.wireValue - 1]
    val material = RootSeed.fromBytes(ByteArray(32) { 3 }).use { ClairveilCore().derivePrivacyMaterial(it) }
    private val raw = Hex.decode(c.getString("full_witness_hex"))
    private val names = V2ProofFixture().case(kind).getJSONArray("secret_names")
    private val fields = List(names.length()) { i -> names.getString(i) to BigInteger(1, raw.copyOfRange(12 + (23 + i) * 32, 12 + (24 + i) * 32)) }.toMap()
    private fun field(name: String) = requireNotNull(fields[name]) { name }
    private fun note(amount: BigInteger, randomness: BigInteger): ClairveilNote = ClairveilCore().createNote(AssetId("uclair"), BaseUnits(amount), material.shieldedAddress)
        .copy(randomness = randomness)
    val inputs: List<SpendableNote> = List(prepared.intent.nullifiers.size) { i ->
        val withdraw = kind == AuditKind.WITHDRAW
        val n = note(if (withdraw) prepared.intent.publicAmount!!.value else field("InputAmounts_$i"), field(if (withdraw) "Randomness" else "InputRandomness_$i"))
        val siblings = List(32) { j -> Bytes32.from(V2Encoding.field(field(if (withdraw) "Path_$j" else "InputPaths_${i}_$j"))) }
        val helpers = List(32) { j -> field(if (withdraw) "PathHelper_$j" else "InputPathHelpers_${i}_$j").toInt() }
        val index = helpers.foldIndexed(0L) { j, sum, bit -> sum or (bit.toLong() shl j) }
        SpendableNote(n, NoteCommitments.noteCommitment(n), MerklePath(prepared.intent.merkleRoot!!, siblings, index, helpers), prepared.intent.nullifiers[i])
    }
    val outputs: List<ClairveilNote> = List(prepared.intent.outputs.size) { i ->
        note(if (kind == AuditKind.DEPOSIT) prepared.intent.publicAmount!!.value else field("OutputAmounts_$i"), field(if (kind == AuditKind.DEPOSIT) "Randomness" else "OutputRandomness_$i"))
    }
    var requests = 0
    var outputIndex = 0
    var noteIndex = 0
    var witnessCalls = 0
    var wrongProof = false
    var pathSnapshotHeight = 20L
    var queriedPathStateHeight: Long? = null
    var queriedRootSnapshotHeight = -1L
    val crypto: ClairveilCryptography = object : ClairveilCryptography by JvmClairveilCryptography.forDevelopmentOnly() {
        override val auditEncryption: AuditEncryptionProvider = object : AuditEncryptionProvider {
            override fun encrypt(context: io.clairveil.core.audit.v2.AuditContextV2, plaintext: io.clairveil.core.audit.v2.AuditPlaintext): AuditEncryption {
                val scalar = prepared.exportWitnessScalar()
                return try { AuditEncryption.fromProvider(context, prepared.envelope, AuditFieldCipher.computeRoot(context, prepared.envelope), scalar) } finally { scalar.fill(0) }
            }
        }
        override fun createNote(asset: AssetId, amount: BaseUnits, recipient: io.clairveil.core.account.ShieldedAddress, memo: String?): ClairveilNote {
            val n = outputs[noteIndex++]
            require(n.assetId == asset && n.amount == amount && n.recipient == recipient)
            return n
        }
        override fun prepareOutput(kind: AuditKind, note: ClairveilNote, owner: PrivacyMaterial, index: Int, disclosure: io.clairveil.core.disclosure.TransferDisclosureOptions, selfView: Boolean): V2OutputPreparation {
            require(kind == this@RealWalletFixture.kind && NoteCommitments.noteCommitment(note) == prepared.intent.outputs[index].commitment)
            outputIndex++
            return V2OutputPreparation(prepared.intent.outputs[index], Bytes32.from(ByteArray(32)), Bytes32.from(ByteArray(32)))
        }
        override suspend fun witness(prepared: AuditProofPreparation, owner: PrivacyMaterial, inputs: List<SpendableNote>, outputs: List<ClairveilNote>, preparations: List<V2OutputPreparation>): GnarkAuditWitness {
            witnessCalls++
            require(inputs.map { it.commitment } == this@RealWalletFixture.inputs.map { it.commitment })
            return GnarkAuditWitness.fromEncoded(prepared.publicInputs, raw)
        }
    }
    val proving = ClairveilProving(
        AuditFieldProver { request ->
            requests++
            UnverifiedAuditProof(request.publicInputs.circuit, request.artifactHash, request.publicInputs.fields, real.vectors.proof(if (wrongProof) real.vectors.cases[(kind.wireValue) % 4] else c))
        },
        real.artifacts,
        crypto
    )
    val api = object : ClairveilPrivacyReadApi by real.runtime.api {
        override suspend fun getTreeStateAtHeight(stateHeight: Long): TreeState = TreeState(prepared.intent.merkleRoot!!, stateHeight, 2)
        override suspend fun getCommitmentPathsAtRoot(commitments: List<Bytes32>, root: Bytes32, snapshotHeight: Long, stateHeight: Long?): CommitmentPathsAtRoot {
            queriedPathStateHeight = stateHeight
            queriedRootSnapshotHeight = snapshotHeight
            return CommitmentPathsAtRoot(root, pathSnapshotHeight, 2, commitments.map { commitment -> inputs.single { it.commitment == commitment }.let { CommitmentPathAtRoot(commitment, it.merklePath.leafIndex, it.merklePath.siblings, it.merklePath.pathHelper) } })
        }
        override suspend fun getAssetByDenom(canonicalDenom: String): AssetRegistryLookup = AssetRegistryLookup(AssetRegistryEntry(canonicalDenom, AssetId(canonicalDenom).toFieldBytes()), "asset-registry-v1")
    }
    override fun close() { prepared.close(); material.close(); raw.fill(0) }
    companion object {
        suspend fun create(kind: AuditKind): RealWalletFixture {
            val f = RealProofFixture()
            return RealWalletFixture(f, f.prepared(f.vectors.cases[kind.wireValue - 1]))
        }
    }
}
