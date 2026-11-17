package io.clairveil.core.audit.v2

/** Trusted cryptographic runtime port. SDK clients never select a development provider implicitly. */
public interface AuditEncryptionProvider {
    public fun encrypt(context: AuditContextV2, plaintext: AuditPlaintext): AuditEncryption
}
