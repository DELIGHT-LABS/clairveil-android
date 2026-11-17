package io.clairveil.core.transaction.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.disclosure.v2.V2DisclosureCodec
import io.clairveil.core.disclosure.v2.V2DisclosurePlane
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.types.Bytes32

/** Public V2 transaction output only. Contains no note plaintext or disclosure blindings. */
public class V2OutputEffect(
    public val commitment: Bytes32,
    ciphertext: ByteArray,
    viewTag: ByteArray = ByteArray(0),
    public val userPrivacyPolicy: Int = 0,
    public val userDisclosureMode: UserDisclosureMode = UserDisclosureMode.NONE,
    public val userDisclosureDigest: Bytes32? = null,
    userDisclosureTargetPubKey: ByteArray = ByteArray(0),
    userDisclosurePayload: ByteArray = ByteArray(0),
    public val selfFullDisclosureDigest: Bytes32? = null,
    selfViewDisclosurePayload: ByteArray = ByteArray(0)
) {
    private val recovery = ciphertext.copyOf()
    private val view = viewTag.copyOf()
    private val target = userDisclosureTargetPubKey.copyOf()
    private val user = userDisclosurePayload.copyOf()
    private val self = selfViewDisclosurePayload.copyOf()
    public val ciphertext: ByteArray get() = recovery.copyOf()
    public val viewTag: ByteArray get() = view.copyOf()
    public val userDisclosureTargetPubKey: ByteArray get() = target.copyOf()
    public val userDisclosurePayload: ByteArray get() = user.copyOf()
    public val selfViewDisclosurePayload: ByteArray get() = self.copyOf()
    init {
        V2Encoding.field(commitment.toByteArray(), true)
        require(userPrivacyPolicy in 0..7) { "Invalid output privacy policy" }
        userDisclosureDigest?.let { V2Encoding.field(it.toByteArray(), true) }
        selfFullDisclosureDigest?.let { V2Encoding.field(it.toByteArray()) }
    }

    public fun validate(kind: AuditKind, outputIndex: Int) {
        require(kind != AuditKind.WITHDRAW)
        require(outputIndex in 0..(if (kind == AuditKind.BATCH_TRANSFER) 31 else if (kind == AuditKind.TRANSFER) 1 else 0))
        V2EncryptedEnvelope.decode(recovery, if (kind == AuditKind.DEPOSIT) V2EnvelopeKind.DEPOSIT_NOTE else V2EnvelopeKind.TRANSFER_NOTE)
        require(if (kind == AuditKind.DEPOSIT) view.isEmpty() else view.size == 2) { "Invalid view tag length" }
        if (kind == AuditKind.DEPOSIT || kind == AuditKind.TRANSFER && outputIndex == 1) {
            require(
                userPrivacyPolicy == 0 && userDisclosureMode == UserDisclosureMode.NONE &&
                    userDisclosureDigest == null && target.isEmpty() && user.isEmpty() &&
                    selfFullDisclosureDigest == null && self.isEmpty()
            ) { "Deposit/change output must omit all disclosure fields" }
            return
        }
        V2Encoding.field(requireNotNull(selfFullDisclosureDigest).toByteArray(), true)
        if (self.isNotEmpty()) V2EncryptedEnvelope.decode(self, V2EnvelopeKind.SELF_VIEW_DISCLOSURE)
        when (userDisclosureMode) {
            UserDisclosureMode.NONE -> require(userPrivacyPolicy == 0 && userDisclosureDigest == null && target.isEmpty() && user.isEmpty())
            UserDisclosureMode.PUBLIC -> {
                require(userPrivacyPolicy != 0 && userDisclosureDigest != null && target.isEmpty())
                val plain = V2DisclosureCodec.decode(user)
                require(
                    plain.plane == V2DisclosurePlane.USER && plain.policy.toInt() == userPrivacyPolicy &&
                        plain.commitment == commitment && plain.outputIndex == outputIndex.toLong()
                ) { "Public disclosure metadata mismatch" }
                require(V2DisclosureCodec.digest(plain, kind) == userDisclosureDigest) { "Public disclosure digest mismatch" }
            }
            UserDisclosureMode.RECIPIENT_ENCRYPTED -> {
                require(userPrivacyPolicy != 0 && userDisclosureDigest != null && target.size == 32)
                GoClairveilCompat.decodePoint(target)
                V2EncryptedEnvelope.decode(user, V2EnvelopeKind.USER_DISCLOSURE)
            }
        }
    }
}
