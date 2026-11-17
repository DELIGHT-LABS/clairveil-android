package io.clairveil.core.audit.v2

import io.clairveil.core.crypto.SecretBytes32

/** Trusted audit-key runtime. A production implementation must use reviewed constant-time secret operations. */
public interface AuditDecryptionProvider {
    public fun decrypt(context: AuditContextV2, envelope: AuditEnvelopeV2, expectedRoot: AuditCipherRoot, secretKey: SecretBytes32): AuditPlaintext
}
