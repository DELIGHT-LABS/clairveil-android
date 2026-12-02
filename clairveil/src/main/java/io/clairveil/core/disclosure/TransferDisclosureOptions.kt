package io.clairveil.core.disclosure

import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.types.Bytes32

public data class TransferDisclosureOptions(
    public val policy: TransferDisclosurePolicy = TransferDisclosurePolicy.ALL_PRIVATE,
    public val mode: UserDisclosureMode = UserDisclosureMode.NONE,
    public val targetPubKey: ByteArray = ByteArray(0)
) {
    init {
        if (policy == TransferDisclosurePolicy.ALL_PRIVATE) {
            clairveilRequire(mode == UserDisclosureMode.NONE, ClairveilErrorCode.INVALID_PAYLOAD) {
                "All-private transfers must use user disclosure mode NONE"
            }
            clairveilRequire(targetPubKey.isEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
                "All-private transfers must not set a user disclosure target public key"
            }
        } else {
            clairveilRequire(mode != UserDisclosureMode.NONE, ClairveilErrorCode.INVALID_PAYLOAD) {
                "Non-private transfer disclosure requires PUBLIC or RECIPIENT_ENCRYPTED mode"
            }
            when (mode) {
                UserDisclosureMode.PUBLIC -> clairveilRequire(targetPubKey.isEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Public user disclosure must not set a target public key"
                }
                UserDisclosureMode.RECIPIENT_ENCRYPTED -> clairveilRequire(targetPubKey.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_PAYLOAD) {
                    "Recipient-encrypted user disclosure target public key must be ${Bytes32.SIZE} bytes"
                }
                UserDisclosureMode.NONE -> Unit
            }
        }
    }

    public companion object {
        public fun allPrivate(): TransferDisclosureOptions = TransferDisclosureOptions()

        public fun publicDisclosure(policy: TransferDisclosurePolicy): TransferDisclosureOptions =
            TransferDisclosureOptions(policy = policy, mode = UserDisclosureMode.PUBLIC)

        /** Use the address's encryption key unless the recipient explicitly supplied another disclosure target. */
        public fun recipientEncrypted(policy: TransferDisclosurePolicy, recipient: ShieldedAddress, target: Bytes32? = null): TransferDisclosureOptions =
            recipientEncrypted(policy, (target ?: recipient.encryptionPublicKey).toByteArray())

        public fun recipientEncrypted(
            policy: TransferDisclosurePolicy,
            targetPubKey: ByteArray
        ): TransferDisclosureOptions = TransferDisclosureOptions(
            policy = policy,
            mode = UserDisclosureMode.RECIPIENT_ENCRYPTED,
            targetPubKey = targetPubKey
        )
    }
}
