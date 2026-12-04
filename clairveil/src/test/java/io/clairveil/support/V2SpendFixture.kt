package io.clairveil.support

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditFieldCipher
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.audit.v2.AuditPlaintext
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.proof.v2.AuditProofIntent
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.transaction.v2.V2OutputBuilder
import io.clairveil.core.transaction.v2.V2OutputPreparation
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.v2.AuditFieldProofJson
import io.clairveil.prover.v2.AuditFieldProofSession
import io.clairveil.prover.v2.AuditFieldProver
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.AuditProofVerifier
import io.clairveil.prover.v2.AuditWitnessProvider
import io.clairveil.prover.v2.GnarkAuditWitness
import io.clairveil.prover.v2.UnverifiedAuditProof

/** Lifecycle-only fixture: real note/envelope values, synthetic paths/private fields and verifier stub. */
internal class V2SpendFixture : AutoCloseable {
    val f = V2ProofFixture()
    private val core = ClairveilCore()
    val material = RootSeed.fromBytes(ByteArray(32) { 3 }).use { core.derivePrivacyMaterial(it) }
    var now = 100L
    var proverCalls = 0
    var onSnapshot: suspend () -> Unit = {}
    var onWitness: suspend () -> Unit = {}
    var onProof: suspend () -> Unit = {}
    var verify: suspend () -> Boolean = { true }
    private val outputs = mutableListOf<V2OutputPreparation>()
    private val attempts = mutableListOf<AuditProofPreparation>()
    val snapshots = AuditProofSnapshotSource { onSnapshot(); f.snapshot() }
    val session = AuditFieldProofSession(
        AuditFieldProver { request ->
            proverCalls++
            onProof()
            val frame = AuditFieldProofJson.decode(f.response(request.publicInputs.context.kind)).proof
            UnverifiedAuditProof(request.publicInputs.circuit, request.artifactHash, request.publicInputs.fields, frame)
        },
        AuditWitnessProvider { prepared ->
            onWitness()
            val fields = ByteArray(prepared.publicInputs.circuit.secretFieldCount * 32)
            val scalar = prepared.exportWitnessScalar()
            try {
                scalar.copyInto(fields)
                prepared.envelope.nonce.copyInto(fields, 48)
                GnarkAuditWitness.fromFields(prepared.publicInputs, fields)
            } finally { scalar.fill(0); fields.fill(0) }
        },
        snapshots,
        f.artifacts,
        AuditProofVerifier { _, _, _, _ -> verify() },
        { now }
    )

    suspend fun spend(kind: AuditKind): Pair<AuditProofPreparation, List<SpendableNote>> {
        fun note(amount: Long) = core.createNote(AssetId("uclair"), BaseUnits.of(amount), material.shieldedAddress)
        val root = Bytes32.from(ByteArray(31) + byteArrayOf(9))
        val notes = if (kind == AuditKind.WITHDRAW) listOf(note(7)) else listOf(note(7), note(0))
        val inputs = notes.mapIndexed { i, n -> SpendableNote(n, core.noteCommitment(n), MerklePath(root, List(32) { Bytes32.from(ByteArray(32)) }, i.toLong()), V2Encoding.noteNullifier(n)) }
        val outNotes = if (kind == AuditKind.WITHDRAW) emptyList() else listOf(note(6), note(1))
        val effects = outNotes.mapIndexed { i, n -> V2OutputBuilder().prepare(kind, n, material, i, includeSelfView = false).also(outputs::add) }
        val intent = AuditProofIntent(
            kind,
            2000000000,
            root,
            inputs.map { it.nullifier!! },
            effects.map { it.effect },
            if (kind == AuditKind.WITHDRAW) Amount128.parse("7") else null,
            if (kind == AuditKind.WITHDRAW) Bytes32.from(V2Encoding.field(notes.first().assetField)) else null,
            if (kind == AuditKind.WITHDRAW) ByteArray(20) { 0x31 } else ByteArray(0)
        )
        val prepared = AuditPlaintext.fromNotes(kind, notes, outNotes).use {
            AuditProofPreparation.prepare(f.snapshot(), intent, it, AuditFieldCipher.developmentJvm())
        }.also(attempts::add)
        return prepared to inputs
    }

    override fun close() {
        attempts.forEach { it.close() }
        outputs.forEach { it.close() }
        material.close()
    }
}
