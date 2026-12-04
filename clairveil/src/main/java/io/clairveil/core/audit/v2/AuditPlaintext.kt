package io.clairveil.core.audit.v2

import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.v2.V2NoteCodec
import io.clairveil.core.types.Bytes32

/** Secret fields may only be exported deliberately for a trusted prover, never logged or stored. */
public class AuditPlaintext(public val kind: AuditKind, fields: List<Bytes32>) : AutoCloseable {
    private val values = fields.map { it.toByteArray() }
    private var closed = false
    init {
        require(values.size == kind.plaintextFields) { "Audit plaintext field count mismatch" }
        values.forEach { V2Encoding.field(it) }
    }
    public fun exportFields(): List<Bytes32> {
        check(!closed) { "Audit plaintext was cleared" }
        return values.map(Bytes32::from)
    }
    override fun close() {
        values.forEach { it.fill(0) }
        closed = true
    }
    override fun toString(): String = "AuditPlaintext(<redacted>)"

    public companion object {
        /** Derive the exact asset/Cin/output layout from the normal selected notes, not parallel amounts. */
        public fun fromNotes(kind: AuditKind, inputs: List<ClairveilNote>, outputs: List<ClairveilNote>): AuditPlaintext {
            kind.validateCounts(inputs.size, outputs.size)
            val notes = inputs + outputs
            notes.forEach(V2NoteCodec::validate)
            val asset = notes.first().assetField
            require(notes.all { it.assetField == asset }) { "Audit notes must use one asset" }
            Amount128.sum(inputs.map { it.amount })
            Amount128.sum(outputs.map { it.amount })
            if (kind == AuditKind.TRANSFER || kind == AuditKind.BATCH_TRANSFER) {
                require(inputs.fold(BaseUnits.ZERO) { sum, note -> sum + note.amount } == outputs.fold(BaseUnits.ZERO) { sum, note -> sum + note.amount })
            }
            if (kind == AuditKind.WITHDRAW) Amount128.fromBaseUnits(inputs.single().amount).requirePositive()
            val fields = mutableListOf(asset)
            val inputCommitments = inputs.map { it.verifiedIdentity().commitment }
            require(inputCommitments.distinct().size == inputs.size) { "Duplicate audit inputs" }
            require(outputs.map { it.verifiedIdentity().commitment }.distinct().size == outputs.size) { "Duplicate audit outputs" }
            if (inputs.isNotEmpty()) {
                val owner = inputs.first()
                fun sameOwner(note: ClairveilNote): Boolean = note.receiverSpendPubKeyX == owner.receiverSpendPubKeyX &&
                    note.receiverSpendPubKeyY == owner.receiverSpendPubKeyY && note.receiverViewPubKeyX == owner.receiverViewPubKeyX &&
                    note.receiverViewPubKeyY == owner.receiverViewPubKeyY
                require(inputs.all(::sameOwner)) { "Audit inputs must belong to one privacy account" }
                if (kind == AuditKind.TRANSFER) require(sameOwner(outputs[1])) { "Transfer change must return to the input owner" }
            }
            if (kind == AuditKind.DEPOSIT) {
                val note = outputs.single()
                fields += listOf(note.amount.value, note.receiverSpendPubKeyX, note.receiverSpendPubKeyY, note.receiverViewPubKeyX, note.receiverViewPubKeyY)
            } else {
                val capacity = if (kind == AuditKind.BATCH_TRANSFER) 16 else inputs.size
                repeat(capacity) { i ->
                    fields += inputCommitments.getOrNull(i)?.let { V2Encoding.field(it.toByteArray()) } ?: java.math.BigInteger.ZERO
                }
                val outputCapacity = if (kind == AuditKind.BATCH_TRANSFER) 32 else outputs.size
                repeat(outputCapacity) { i ->
                    if (i < outputs.size) {
                        val note = outputs[i]
                        fields += listOf(note.amount.value, note.receiverSpendPubKeyX, note.receiverSpendPubKeyY, note.receiverViewPubKeyX, note.receiverViewPubKeyY)
                    } else {
                        repeat(5) { fields += java.math.BigInteger.ZERO }
                    }
                }
            }
            return AuditPlaintext(kind, fields.map { Bytes32.from(V2Encoding.field(it)) })
        }
    }
}
