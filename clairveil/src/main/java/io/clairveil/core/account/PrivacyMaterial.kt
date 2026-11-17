package io.clairveil.core.account

import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.types.Bytes32

public class PrivacyMaterial(
    rootSeed: SecretBytes32,
    /** Domain-separated SDK metadata, never an encryption key or a protocol identity. */
    public val rootFingerprint: Bytes32,
    spendKey: SecretBytes32,
    viewKey: SecretBytes32,
    disclosureKey: SecretBytes32,
    public val disclosurePublicKey: ShieldedPublicKey? = null,
    public val encryptionPublicKey: Bytes32,
    public val shieldedAddress: ShieldedAddress,
    public val spendPublicKey: ShieldedPublicKey? = shieldedAddress.spendPublicKey,
    public val viewPublicKey: ShieldedPublicKey? = shieldedAddress.viewPublicKey
) : AutoCloseable {
    private val secrets: List<SecretBytes32> = buildList {
        try {
            for (secret in listOf(rootSeed, spendKey, viewKey, disclosureKey)) add(secret.duplicate())
        } catch (error: Throwable) {
            forEach(SecretBytes32::close)
            throw error
        }
    }
    public val rootSeed: SecretBytes32 get() = secrets[0]
    public val spendKey: SecretBytes32 get() = secrets[1]
    public val viewKey: SecretBytes32 get() = secrets[2]
    public val disclosureKey: SecretBytes32 get() = secrets[3]

    public fun requireOpen() { secrets.forEach { it.requireOpen() } }

    public fun copy(
        rootSeed: SecretBytes32 = this.rootSeed,
        rootFingerprint: Bytes32 = this.rootFingerprint,
        spendKey: SecretBytes32 = this.spendKey,
        viewKey: SecretBytes32 = this.viewKey,
        disclosureKey: SecretBytes32 = this.disclosureKey,
        disclosurePublicKey: ShieldedPublicKey? = this.disclosurePublicKey,
        encryptionPublicKey: Bytes32 = this.encryptionPublicKey,
        shieldedAddress: ShieldedAddress = this.shieldedAddress,
        spendPublicKey: ShieldedPublicKey? = this.spendPublicKey,
        viewPublicKey: ShieldedPublicKey? = this.viewPublicKey
    ): PrivacyMaterial = PrivacyMaterial(
        rootSeed, rootFingerprint, spendKey, viewKey, disclosureKey,
        disclosurePublicKey, encryptionPublicKey, shieldedAddress, spendPublicKey, viewPublicKey
    )

    override fun close() {
        rootSeed.close()
        spendKey.close()
        viewKey.close()
        disclosureKey.close()
    }

    override fun toString(): String = "PrivacyMaterial(<redacted>)"
}
