package io.clairveil.cosmos.transaction.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.transaction.v2.V2OutputEffect
import io.clairveil.cosmos.transaction.CosmosClairveilMsg
import io.clairveil.cosmos.transaction.CosmosProto as Proto

/** Exact proto3 bytes for the pinned clairveil.privacy.v2/tx.proto, with default scalars omitted. */
internal object CosmosV2MessageCodec {
    fun encode(message: CosmosClairveilMsg.AuditV2): ByteArray {
        val verified = message.verified
        val intent = verified.intent
        val audit = Proto.message(
            Proto.bytes(1, verified.audit.keyId.toByteArray()),
            Proto.uint64(2, verified.audit.epoch),
            Proto.bytes(3, verified.audit.envelope.toByteArray())
        )
        return when (intent.kind) {
            AuditKind.DEPOSIT -> Proto.message(
                Proto.string(1, message.creator),
                Proto.string(2, requireNotNull(message.amount)),
                Proto.bytes(3, encodeOutput(intent.outputs.single())),
                Proto.bytes(4, verified.proof),
                Proto.int64(5, intent.expiresAtUnix),
                Proto.bytes(6, audit)
            )
            AuditKind.WITHDRAW -> Proto.message(
                Proto.string(1, message.creator),
                Proto.string(2, requireNotNull(message.amount)),
                Proto.string(3, requireNotNull(message.recipient)),
                Proto.bytes(4, requireNotNull(intent.merkleRoot).toByteArray()),
                Proto.bytes(5, intent.nullifiers.single().toByteArray()),
                Proto.bytes(6, verified.proof),
                Proto.int64(7, intent.expiresAtUnix),
                Proto.bytes(8, audit)
            )
            AuditKind.TRANSFER, AuditKind.BATCH_TRANSFER -> Proto.message(
                listOf(Proto.string(1, message.creator), Proto.bytes(2, requireNotNull(intent.merkleRoot).toByteArray())) +
                    intent.nullifiers.map { Proto.bytes(3, it.toByteArray()) } +
                    intent.outputs.map { Proto.bytes(4, encodeOutput(it)) } +
                    listOf(Proto.bytes(5, verified.proof), Proto.int64(6, intent.expiresAtUnix), Proto.bytes(7, audit))
            )
        }
    }

    internal fun encodeOutput(effect: V2OutputEffect): ByteArray = Proto.message(
        Proto.bytes(1, effect.commitment.toByteArray()),
        Proto.bytes(2, effect.ciphertext),
        Proto.bytesOrNull(3, effect.viewTag),
        Proto.uint32(4, effect.userPrivacyPolicy),
        Proto.uint32(5, effect.userDisclosureMode.wireValue),
        effect.userDisclosureDigest?.let { Proto.bytes(6, it.toByteArray()) },
        Proto.bytesOrNull(7, effect.userDisclosureTargetPubKey),
        Proto.bytesOrNull(8, effect.userDisclosurePayload),
        effect.selfFullDisclosureDigest?.let { Proto.bytes(9, it.toByteArray()) },
        Proto.bytesOrNull(10, effect.selfViewDisclosurePayload)
    )
}
