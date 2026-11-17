package io.clairveil.core.proof.v2

import io.clairveil.core.audit.v2.AuditAuthorizationV2
import io.clairveil.core.audit.v2.AuditEncryption
import io.clairveil.core.audit.v2.AuditEncryptionProvider
import io.clairveil.core.audit.v2.AuditEnvelopeV2
import io.clairveil.core.audit.v2.AuditPlaintext
import io.clairveil.core.types.Bytes32

/** One encryption/proving attempt, never a restart-safe DTO. Closing invalidates secret exports. */
public class AuditProofPreparation private constructor(
    public val snapshot: AuditProofSnapshot,
    public val intent: AuditProofIntent,
    private val encryption: AuditEncryption,
    public val publicInputs: AuditPublicInputs
) : AutoCloseable {
    @Volatile
    private var closed = false
    private var claimed = false
    public val envelope: AuditEnvelopeV2 get() = encryption.envelope

    public fun ownerIntent(): Bytes32 {
        requireOpen()
        return publicInputs.ownerIntent(envelope)
    }

    public fun exportWitnessScalar(): ByteArray {
        requireOpen()
        return encryption.exportWitnessScalar()
    }

    public fun authorization(): AuditAuthorizationV2 {
        requireOpen()
        return encryption.authorization(publicInputs.context)
    }

    @Synchronized
    public fun requireOpen() {
        check(!closed) { "Audit proof preparation was cleared" }
    }

    @Synchronized
    internal fun claim() {
        requireOpen()
        check(!claimed) { "Audit preparation already has a proving attempt" }
        claimed = true
    }

    public fun validFor(current: AuditProofSnapshot, nowUnix: Long): Boolean = !closed && snapshot.sameNamespace(current) &&
        current.runtime.stateHeight >= snapshot.runtime.stateHeight && !current.runtime.schedule.halted && nowUnix >= 0 && nowUnix < intent.expiresAtUnix

    @Synchronized
    override fun close() {
        closed = true
        encryption.close()
    }

    override fun toString(): String = "AuditProofPreparation(<redacted>)"

    public companion object {
        /** The provider owns cryptographic correctness; public binding is checked here. */
        public fun prepare(
            snapshot: AuditProofSnapshot,
            intent: AuditProofIntent,
            plaintext: AuditPlaintext,
            provider: AuditEncryptionProvider
        ): AuditProofPreparation {
            require(!snapshot.runtime.schedule.halted) { "Audit runtime is halted" }
            require(plaintext.kind == intent.kind)
            val context = AuditPublicInputs.context(snapshot.runtime, intent)
            val encryption = provider.encrypt(context, plaintext)
            try {
                encryption.authorization(context)
                return AuditProofPreparation(snapshot, intent, encryption, AuditPublicInputs.finalize(context, encryption.envelope))
            } catch (error: Throwable) {
                encryption.close()
                throw error
            }
        }
    }
}
