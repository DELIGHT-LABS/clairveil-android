package io.clairveil.core.proof.v2

import io.clairveil.core.audit.v2.AuditContextV2
import io.clairveil.core.audit.v2.AuditEnvelopeV2
import io.clairveil.core.audit.v2.AuditFieldCipher
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.disclosure.v2.BatchDisclosureHash
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.transaction.v2.V2OutputEffects
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

/** Exact final PI23, constructed locally from the immutable intent and public audit envelope. */
public class AuditPublicInputs private constructor(public val context: AuditContextV2, fields: List<Bytes32>) {
    private val values = fields.toList()
    public val circuit: AuditFieldCircuit = AuditFieldCircuit.forKind(context.kind)
    public val fields: List<Bytes32> get() = values.toList()
    public fun ownerIntent(envelope: AuditEnvelopeV2): Bytes32 {
        require(context.kind != AuditKind.DEPOSIT) { "Deposit has no owner intent signature" }
        require(AuditFieldCipher.computeRoot(context, envelope).let { it.left == values[21] && it.right == values[22] })
        val transcript = context.transcript(envelope.nonce)
        return Bytes32.from(
            V2Encoding.field(
                GoClairveilCompat.mimcHash(
                    GoClairveilCompat.domainFieldV1("clairveil.audit.field.owner.v1"),
                    * (transcript + values.drop(21).map { V2Encoding.field(it.toByteArray()) }).toTypedArray()
                )
            )
        )
    }

    public companion object {
        public fun context(runtime: V2RuntimeSnapshot, intent: AuditProofIntent): AuditContextV2 {
            val zero = Bytes32.from(ByteArray(32))
            val fields = MutableList(21) { zero }
            fun scalar(n: Long): Bytes32 = Bytes32.from(V2Encoding.field(BigInteger.valueOf(n)))
            fun limbs(digest: Bytes32, index: Int) {
                val raw = digest.toByteArray()
                fields[index] = Bytes32.from(ByteArray(16) + raw.copyOf(16))
                fields[index + 1] = Bytes32.from(ByteArray(16) + raw.copyOfRange(16, 32))
            }
            limbs(runtime.networkDigest, 0)
            limbs(runtime.auditKey.key.keyId, 2)
            fields[4] = Bytes32.from(V2Encoding.field(runtime.auditKey.epoch))
            fields[5] = Bytes32.from(V2Encoding.field(runtime.auditKey.key.point.x))
            fields[6] = Bytes32.from(V2Encoding.field(runtime.auditKey.key.point.y))
            fields[7] = scalar(intent.expiresAtUnix)
            fields[8] = intent.merkleRoot ?: zero
            fields[9] = scalar(intent.nullifiers.size.toLong())
            fields[10] = scalar(intent.outputs.size.toLong())
            val batch = intent.kind == AuditKind.BATCH_TRANSFER
            fields[11] = AuditVectorRoots.root("nullifier", intent.nullifiers, if (batch) 16 else intent.nullifiers.size)
            fields[12] = AuditVectorRoots.root("commitment", intent.outputs.map { it.commitment }, if (batch) 32 else intent.outputs.size)
            when (intent.kind) {
                AuditKind.TRANSFER -> {
                    val output = intent.outputs[0]
                    fields[13] = Bytes32.from(
                        V2Encoding.field(
                            GoClairveilCompat.mimcHash(
                                GoClairveilCompat.domainFieldV1("clairveil.audit.user-2x2.v1"),
                                BigInteger.valueOf(output.userPrivacyPolicy.toLong()),
                                V2Encoding.field((output.userDisclosureDigest ?: zero).toByteArray())
                            )
                        )
                    )
                    fields[14] = requireNotNull(output.selfFullDisclosureDigest)
                }
                AuditKind.BATCH_TRANSFER -> {
                    fields[13] = Bytes32.from(
                        V2Encoding.field(
                            BatchDisclosureHash.userDisclosureVectorRoot(
                                intent.outputs.size,
                                List(32) { intent.outputs.getOrNull(it)?.userPrivacyPolicy ?: 0 },
                                List(32) { V2Encoding.field((intent.outputs.getOrNull(it)?.userDisclosureDigest ?: zero).toByteArray()) }
                            )
                        )
                    )
                    fields[14] = AuditVectorRoots.root("full_disclosure", intent.outputs.map { requireNotNull(it.selfFullDisclosureDigest) }, 32)
                }
                else -> Unit
            }
            intent.publicAmount?.let { fields[15] = Bytes32.from(it.toBytes32()) }
            intent.publicAsset?.let { fields[16] = it }
            if (intent.principal.isNotEmpty()) limbs(AuditContextV2.publicTargetDigest(intent.kind, intent.principal), 17)
            limbs(V2OutputEffects.auxDigest(intent.kind, intent.outputs), 19)
            return AuditContextV2(intent.kind, fields)
        }

        public fun finalize(context: AuditContextV2, envelope: AuditEnvelopeV2): AuditPublicInputs {
            val root = AuditFieldCipher.computeRoot(context, envelope)
            return AuditPublicInputs(context, context.publicInputs + listOf(root.left, root.right))
        }
    }
}
