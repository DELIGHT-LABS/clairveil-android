package io.clairveil.core.transaction.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.types.Bytes32
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

public object V2OutputEffects {
    /** Consensus Aux excludes commitments, mandatory audit envelope, proof, creator and fee payer. */
    public fun encodeAux(kind: AuditKind, outputs: List<V2OutputEffect>): ByteArray {
        require(
            when (kind) {
                AuditKind.DEPOSIT -> outputs.size == 1
                AuditKind.WITHDRAW -> outputs.isEmpty()
                AuditKind.TRANSFER -> outputs.size == 2
                AuditKind.BATCH_TRANSFER -> outputs.size in 1..32
            }
        ) { "Aux output count mismatch" }
        require(outputs.map { it.commitment }.distinct().size == outputs.size) { "Duplicate output commitment" }
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            fun lp(bytes: ByteArray) {
                data.writeInt(bytes.size)
                data.write(bytes)
            }
            data.writeShort(1)
            data.writeByte(kind.wireValue)
            data.writeByte(outputs.size)
            outputs.forEachIndexed { index, output ->
                output.validate(kind, index)
                lp(output.ciphertext)
                lp(output.viewTag)
                data.writeInt(output.userPrivacyPolicy)
                data.writeByte(output.userDisclosureMode.wireValue)
                data.write(output.userDisclosureDigest?.toByteArray() ?: ByteArray(32))
                lp(output.userDisclosureTargetPubKey)
                lp(output.userDisclosurePayload)
                data.write(output.selfFullDisclosureDigest?.toByteArray() ?: ByteArray(32))
                lp(output.selfViewDisclosurePayload)
            }
        }
        return out.toByteArray()
    }
    public fun auxDigest(kind: AuditKind, outputs: List<V2OutputEffect>): Bytes32 =
        Bytes32.from(CryptoPrimitives.sha256("clairveil.audit.aux.v1".encodeToByteArray(), encodeAux(kind, outputs)))
}
