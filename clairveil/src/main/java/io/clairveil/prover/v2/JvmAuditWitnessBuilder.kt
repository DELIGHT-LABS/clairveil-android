package io.clairveil.prover.v2

import io.clairveil.core.amount.Amount128
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.audit.v2.AuditPlaintext
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.NoteCommitments
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.transaction.v2.V2OutputEffects
import io.clairveil.core.transaction.v2.V2OutputPreparation
import java.math.BigInteger
import java.nio.ByteBuffer

/** Explicit development backend. JVM private-field arithmetic/objects do not meet native secure-memory guarantees. */
public class JvmAuditWitnessBuilder {
    public suspend fun build(
        prepared: AuditProofPreparation,
        inputs: List<SpendableNote>,
        outputs: List<ClairveilNote>,
        outputPreparations: List<V2OutputPreparation>,
        signer: AuditOwnerSigner? = null
    ): GnarkAuditWitness {
        prepared.requireOpen()
        val kind = prepared.intent.kind
        kind.validateCounts(inputs.size, outputs.size)
        require(outputPreparations.size == outputs.size)
        require(outputPreparations.map { it.effect.commitment } == prepared.intent.outputs.map { it.commitment })
        require(outputs.map(NoteCommitments::noteCommitment) == prepared.intent.outputs.map { it.commitment })
        require(V2OutputEffects.encodeAux(kind, outputPreparations.map { it.effect }).contentEquals(V2OutputEffects.encodeAux(kind, prepared.intent.outputs)))
        AuditPlaintext.fromNotes(kind, inputs.map { it.note }, outputs).close()
        val all = inputs.map { it.note } + outputs
        val asset = all.first().assetField
        if (kind == AuditKind.DEPOSIT || kind == AuditKind.WITHDRAW) {
            require(prepared.intent.publicAmount == Amount128.fromBaseUnits(all.single().amount))
            require(BigInteger(1, requireNotNull(prepared.intent.publicAsset).toByteArray()) == asset)
        }
        inputs.forEachIndexed { i, input ->
            require(input.commitment == NoteCommitments.noteCommitment(input.note))
            require(V2Encoding.noteNullifier(input.note) == prepared.intent.nullifiers[i])
            require(input.nullifier == null || input.nullifier == prepared.intent.nullifiers[i])
            validatePath(input, requireNotNull(prepared.intent.merkleRoot).toByteArray())
        }
        val blindings = outputPreparations.map { it.exportDisclosureBlindings() }
        val raw = ByteBuffer.allocate(prepared.publicInputs.circuit.secretFieldCount * 32)
        fun put(value: BigInteger) { val bytes = V2Encoding.field(value); try { raw.put(bytes) } finally { bytes.fill(0) } }
        fun num(value: Int) = put(BigInteger.valueOf(value.toLong()))
        fun point(note: ClairveilNote, view: Boolean) {
            put(if (view) note.receiverViewPubKeyX else note.receiverSpendPubKeyX)
            put(if (view) note.receiverViewPubKeyY else note.receiverSpendPubKeyY)
        }
        fun paths(capacity: Int, helpers: Boolean) = repeat(capacity) { i ->
            repeat(32) { j ->
                val input = inputs.getOrNull(i)
                if (helpers) {
                    num(input?.let { pathBits(it)[j] } ?: 0)
                } else {
                    put(input?.merklePath?.siblings?.get(j)?.let { BigInteger(1, it.toByteArray()) } ?: BigInteger.ZERO)
                }
            }
        }
        suspend fun signature() {
            val bytes = requireNotNull(signer) { "Privacy owner signer is required" }.sign(prepared.ownerIntent())
            try {
                require(bytes.size == 64)
                val r = GoClairveilCompat.decodePoint(bytes.copyOf(32))
                val s = BigInteger(1, bytes.copyOfRange(32, 64))
                require(s < GoClairveilCompat.curveOrder)
                put(r.x); put(r.y); put(s)
            } finally { bytes.fill(0) }
        }
        try {
            val scalar = prepared.exportWitnessScalar()
            try { raw.put(scalar) } finally { scalar.fill(0) }
            raw.put(ByteArray(16) + prepared.envelope.nonce)
            when (kind) {
                AuditKind.DEPOSIT -> {
                    val note = outputs.single()
                    raw.put(NoteCommitments.noteCommitment(note).toByteArray()); point(note, false); point(note, true); put(note.randomness)
                }
                AuditKind.WITHDRAW -> {
                    val note = inputs.single().note
                    raw.put(prepared.intent.nullifiers.single().toByteArray()); point(note, false); point(note, true); signature(); put(note.randomness)
                    paths(1, false); paths(1, true)
                }
                AuditKind.TRANSFER -> {
                    prepared.intent.nullifiers.forEach { raw.put(it.toByteArray()) }
                    prepared.intent.outputs.forEach { raw.put(it.commitment.toByteArray()) }
                    num(prepared.intent.outputs[0].userPrivacyPolicy)
                    raw.put(prepared.intent.outputs[0].userDisclosureDigest?.toByteArray() ?: ByteArray(32))
                    raw.put(requireNotNull(prepared.intent.outputs[0].selfFullDisclosureDigest).toByteArray()); put(asset)
                    inputs.forEach { put(it.note.amount.value) }; inputs.forEach { put(it.note.randomness) }
                    paths(2, false); paths(2, true); signature()
                    inputs.forEach { point(it.note, false) }; inputs.forEach { point(it.note, true) }
                    outputs.forEach { put(it.amount.value) }; outputs.forEach { put(it.randomness) }
                    outputs.forEach { point(it, false) }; outputs.forEach { point(it, true) }
                    raw.put(blindings[0].first.toByteArray()); raw.put(blindings[0].second.toByteArray())
                }
                AuditKind.BATCH_TRANSFER -> {
                    val owner = inputs.first().note
                    put(asset); point(owner, false); point(owner, true); signature()
                    repeat(16) { put(inputs.getOrNull(it)?.note?.amount?.value ?: BigInteger.ZERO) }
                    repeat(16) { put(inputs.getOrNull(it)?.note?.randomness ?: BigInteger.ZERO) }
                    repeat(16) { point(inputs.getOrNull(it)?.note ?: owner, false) }; repeat(16) { point(inputs.getOrNull(it)?.note ?: owner, true) }
                    paths(16, false); paths(16, true)
                    repeat(32) { put(outputs.getOrNull(it)?.amount?.value ?: BigInteger.ZERO) }
                    repeat(32) { put(outputs.getOrNull(it)?.randomness ?: BigInteger.ZERO) }
                    repeat(32) { point(outputs.getOrNull(it) ?: owner, false) }; repeat(32) { point(outputs.getOrNull(it) ?: owner, true) }
                    repeat(32) { num(prepared.intent.outputs.getOrNull(it)?.userPrivacyPolicy ?: 0) }
                    repeat(32) { raw.put(blindings.getOrNull(it)?.first?.toByteArray() ?: ByteArray(32)) }
                    repeat(32) { raw.put(blindings.getOrNull(it)?.second?.toByteArray() ?: ByteArray(32)) }
                }
            }
            check(!raw.hasRemaining()) { "Tagged gnark witness layout mismatch" }
            val witness = GnarkAuditWitness.fromFields(prepared.publicInputs, raw.array())
            return try { witness.validateFor(prepared); witness } catch (error: Throwable) { witness.close(); throw error }
        } finally { raw.array().fill(0) }
    }

    private fun pathBits(input: SpendableNote): List<Int> {
        val path = input.merklePath
        require(path.leafIndex in 0..0xffffffffL && path.siblings.size == 32)
        val expected = List(32) { ((path.leafIndex ushr it) and 1).toInt() }
        require(path.pathHelper.isEmpty() || path.pathHelper == expected) { "Merkle path helper/index mismatch" }
        return expected
    }
    private fun validatePath(input: SpendableNote, expected: ByteArray) {
        val bits = pathBits(input)
        var current = BigInteger(1, input.commitment.toByteArray())
        input.merklePath.siblings.forEachIndexed { i, raw ->
            val sibling = V2Encoding.field(raw.toByteArray())
            current = GoClairveilCompat.mimcHash(
                GoClairveilCompat.domainFieldV1("clairveil.note-tree-node.v1"),
                BigInteger.valueOf(i.toLong()),
                if (bits[i] == 0) current else sibling,
                if (bits[i] == 0) sibling else current
            )
        }
        require(V2Encoding.field(current).contentEquals(expected) && input.merklePath.root.toByteArray().contentEquals(expected)) { "Merkle path does not match the prepared root" }
    }
}
