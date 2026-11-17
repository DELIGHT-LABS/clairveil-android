package io.clairveil.core.disclosure.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.disclosure.PreparedDisclosure
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

public object V2DisclosureService {
    public fun prepareUser(payload: V2DisclosurePlaintext, mode: UserDisclosureMode, target: Bytes32? = null, kind: AuditKind = AuditKind.TRANSFER): PreparedDisclosure {
        require(payload.plane == V2DisclosurePlane.USER) { "User plaintext required" }
        val plain = V2DisclosureCodec.encode(payload)
        try {
            val encoded = when (mode) {
                UserDisclosureMode.PUBLIC -> {
                    require(target == null)
                    plain.copyOf()
                }
                UserDisclosureMode.RECIPIENT_ENCRYPTED -> {
                    val point = GoClairveilCompat.decodePoint(requireNotNull(target).toByteArray())
                    V2EncryptedEnvelope.wrap(V2EnvelopeKind.USER_DISCLOSURE, GoClairveilCompat.asymEncrypt(plain, point)).toByteArray()
                }
                else -> throw IllegalArgumentException("A disclosed payload requires public or encrypted mode")
            }
            return PreparedDisclosure(V2DisclosureCodec.digest(payload, kind), target?.toByteArray() ?: ByteArray(0), encoded)
        } finally { plain.fill(0) }
    }

    public fun prepareSelfView(payload: V2DisclosurePlaintext, target: Bytes32, kind: AuditKind = AuditKind.TRANSFER): PreparedDisclosure {
        require(payload.plane == V2DisclosurePlane.FULL) { "Full self-view plaintext required" }
        val point = GoClairveilCompat.decodePoint(target.toByteArray())
        val plain = V2DisclosureCodec.encode(payload)
        try {
            val envelope = V2EncryptedEnvelope.wrap(V2EnvelopeKind.SELF_VIEW_DISCLOSURE, GoClairveilCompat.asymEncrypt(plain, point))
            return PreparedDisclosure(V2DisclosureCodec.digest(payload, kind), target.toByteArray(), envelope.toByteArray())
        } finally { plain.fill(0) }
    }

    public fun decodeUser(
        payload: ByteArray,
        mode: UserDisclosureMode,
        expectedDigest: Bytes32,
        expectedCommitment: Bytes32,
        outputIndex: Long,
        privateKey: SecretBytes32? = null,
        kind: AuditKind = AuditKind.TRANSFER
    ): V2DisclosurePlaintext = decode(
        payload,
        if (mode == UserDisclosureMode.PUBLIC) null else V2EnvelopeKind.USER_DISCLOSURE,
        expectedDigest,
        expectedCommitment,
        outputIndex,
        privateKey,
        V2DisclosurePlane.USER,
        kind
    ).also {
        require(mode == UserDisclosureMode.PUBLIC || mode == UserDisclosureMode.RECIPIENT_ENCRYPTED)
    }

    public fun decodeSelfView(
        payload: ByteArray,
        expectedDigest: Bytes32,
        expectedCommitment: Bytes32,
        outputIndex: Long,
        privateKey: SecretBytes32,
        kind: AuditKind = AuditKind.TRANSFER
    ): V2DisclosurePlaintext = decode(
        payload,
        V2EnvelopeKind.SELF_VIEW_DISCLOSURE,
        expectedDigest,
        expectedCommitment,
        outputIndex,
        privateKey,
        V2DisclosurePlane.FULL,
        kind
    )

    private fun decode(
        payload: ByteArray,
        kind: V2EnvelopeKind?,
        expectedDigest: Bytes32,
        expectedCommitment: Bytes32,
        outputIndex: Long,
        privateKey: SecretBytes32?,
        plane: V2DisclosurePlane,
        transactionKind: AuditKind
    ): V2DisclosurePlaintext {
        var plain: ByteArray? = null
        try {
            plain = if (kind == null) {
                payload.copyOf()
            } else {
                val scalar = requireNotNull(privateKey).useBytes { BigInteger(1, it) }
                require(scalar.signum() > 0 && scalar < GoClairveilCompat.curveOrder)
                GoClairveilCompat.asymDecrypt(V2EncryptedEnvelope.decode(payload, kind).ciphertext(), scalar)
            }
            return V2DisclosureCodec.decode(plain).also {
                require(it.plane == plane && it.commitment == expectedCommitment && it.outputIndex == outputIndex)
                require(V2DisclosureCodec.digest(it, transactionKind) == expectedDigest) { "Disclosure digest mismatch" }
            }
        } catch (_: Exception) {
            throw ClairveilException(ClairveilErrorCode.INVALID_DISCLOSURE, "V2 disclosure verification failed")
        } finally { plain?.fill(0) }
    }
}
