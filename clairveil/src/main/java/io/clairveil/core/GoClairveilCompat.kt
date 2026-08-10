package io.clairveil.core

import org.bouncycastle.crypto.digests.KeccakDigest
import java.math.BigInteger

internal data class EdwardsPoint(
    val x: BigInteger,
    val y: BigInteger
)

internal data class GoPlainNote(
    val receiverSpendPubKeyX: BigInteger,
    val receiverSpendPubKeyY: BigInteger,
    val receiverViewPubKeyX: BigInteger,
    val receiverViewPubKeyY: BigInteger,
    val amount: BigInteger,
    val assetId: BigInteger,
    val randomness: BigInteger,
    val memo: String
)

internal data class GoEncryptedTransferNote(
    val ciphertext: ByteArray,
    val viewTag: ByteArray
)

internal object GoClairveilCompat {
    private const val ROOT_SIGNING_DOMAIN = "clairveil-root-v1"
    private const val SPEND_DOMAIN = "privacy-spend"
    private const val VIEW_DOMAIN = "privacy-view"
    private const val DISCLOSURE_DOMAIN = "privacy-disclosure"
    private const val FIELD_DOMAIN = "clairveil.field-domain.v1"
    private const val ASSET_ID_DOMAIN = "clairveil.asset-id.v1"
    private const val MIMC_ROUNDS = 110

    val fieldModulus: BigInteger =
        BigInteger("21888242871839275222246405745257275088548364400416034343698204186575808495617")
    val curveOrder: BigInteger =
        BigInteger("2736030358979909402780800718157159386076813972158567259200215660948447373041")

    private val curveD: BigInteger =
        BigInteger("12181644023421730124874158521699555681764249180949974110617291017600649128846")
    private val basePoint = EdwardsPoint(
        x = BigInteger("9671717474070082183213120605117400219616337014328744928644933853176787189663"),
        y = BigInteger("16950150798460657717958625567821834550301663161624707787222815936182638968203")
    )
    private val identityPoint = EdwardsPoint(BigInteger.ZERO, BigInteger.ONE)
    private val halfField = fieldModulus.subtract(BigInteger.ONE).divide(BigInteger.TWO)
    private val mimcConstants: List<BigInteger> by lazy { buildMimcConstants() }

    fun buildRootSigningMessage(address: String, transparentPubKey: ByteArray): ByteArray =
        "$ROOT_SIGNING_DOMAIN\naddress:$address\npubkey:${Hex.encode(transparentPubKey)}".encodeToByteArray()

    fun computeRootSeed(
        address: String,
        transparentPubKey: ByteArray,
        signature: ByteArray
    ): ByteArray =
        CryptoPrimitives.sha256(
            "$ROOT_SIGNING_DOMAIN/root\naddress:$address\npubkey:${Hex.encode(transparentPubKey)}\nsignature:${Hex.encode(signature)}"
                .encodeToByteArray()
        )

    fun deriveDomainSeed(rootSeed: ByteArray, domain: String): ByteArray =
        CryptoPrimitives.sha256(
            "$ROOT_SIGNING_DOMAIN/derive\ndomain:$domain\nroot:${Hex.encode(rootSeed)}".encodeToByteArray()
        )

    fun deriveSpendScalar(rootSeed: ByteArray): BigInteger =
        deriveScalarFromSeed(deriveDomainSeed(rootSeed, SPEND_DOMAIN))

    fun deriveViewScalar(rootSeed: ByteArray): BigInteger =
        deriveScalarFromSeed(deriveDomainSeed(rootSeed, VIEW_DOMAIN))

    fun deriveDisclosureScalar(rootSeed: ByteArray): BigInteger =
        deriveScalarFromSeed(deriveDomainSeed(rootSeed, DISCLOSURE_DOMAIN))

    fun derivePublicKey(scalar: BigInteger): EdwardsPoint = scalarMultiply(basePoint, scalar)

    fun encodePointHex(point: EdwardsPoint): String = Hex.encode(encodePoint(point))

    fun encodePoint(point: EdwardsPoint): ByteArray {
        val yBytes = canonicalBytes(point.y)
        if (isLexicographicallyLargest(point.x)) {
            yBytes[0] = (yBytes[0].toInt() or 0x80).toByte()
        }
        return yBytes.reversedArray()
    }

    fun decodePoint(bytes: ByteArray): EdwardsPoint {
        clairveilRequire(bytes.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_ADDRESS) {
            "Compressed shielded public key must be 32 bytes"
        }
        val bigEndian = bytes.reversedArray()
        val negative = (bigEndian[0].toInt() and 0x80) != 0
        bigEndian[0] = (bigEndian[0].toInt() and 0x7f).toByte()
        val y = BigInteger(1, bigEndian)
        clairveilRequire(y < fieldModulus, ClairveilErrorCode.INVALID_ADDRESS) {
            "Compressed shielded public key is not canonically encoded"
        }
        val y2 = mul(y, y)
        val numerator = sub(BigInteger.ONE, y2)
        val denominator = sub(fieldModulus.subtract(BigInteger.ONE), mul(curveD, y2))
        clairveilRequire(denominator.signum() != 0, ClairveilErrorCode.INVALID_ADDRESS) {
            "Invalid shielded public key point"
        }
        var x = modSqrt(mul(numerator, denominator.modInverse(fieldModulus)))
            ?: clairveilError(ClairveilErrorCode.INVALID_ADDRESS, "Invalid shielded public key point")
        if (isLexicographicallyLargest(x) != negative) {
            x = neg(x)
        }
        val point = EdwardsPoint(x, y)
        clairveilRequire(point != identityPoint, ClairveilErrorCode.INVALID_ADDRESS) {
            "Shielded public key identity point is not allowed"
        }
        clairveilRequire(encodePoint(point).contentEquals(bytes), ClairveilErrorCode.INVALID_ADDRESS) {
            "Compressed shielded public key is not canonical"
        }
        clairveilRequire(scalarMultiply(point, curveOrder) == identityPoint, ClairveilErrorCode.INVALID_ADDRESS) {
            "Shielded public key is outside the prime-order subgroup"
        }
        return point
    }

    fun hashString(value: String): BigInteger =
        fr(BigInteger(1, CryptoPrimitives.sha256(value.encodeToByteArray())))

    fun domainFieldV1(label: String): BigInteger =
        lengthPrefixedSha256Field(FIELD_DOMAIN, label)

    fun assetIdField(denom: String): BigInteger =
        lengthPrefixedSha256Field(ASSET_ID_DOMAIN, denom)

    private fun lengthPrefixedSha256Field(domain: String, value: String): BigInteger {
        val bytes = value.encodeToByteArray()
        val length = byteArrayOf(
            (bytes.size ushr 24).toByte(),
            (bytes.size ushr 16).toByte(),
            (bytes.size ushr 8).toByte(),
            bytes.size.toByte()
        )
        return fr(BigInteger(1, CryptoPrimitives.sha256(domain.encodeToByteArray() + length + bytes)))
    }

    fun mimcHash(vararg values: BigInteger?): BigInteger {
        var h = BigInteger.ZERO
        for (value in values) {
            val data = fr(value ?: BigInteger.ZERO)
            var m = data
            for (constant in mimcConstants) {
                val tmp = add(add(m, h), constant)
                val tmp2 = mul(tmp, tmp)
                val tmp4 = mul(tmp2, tmp2)
                m = mul(tmp4, tmp)
            }
            val encrypted = add(m, h)
            h = add(add(encrypted, h), data)
        }
        return h
    }

    fun signNoteHash(
        messageHash: BigInteger,
        spendScalar: BigInteger,
        spendPublicKey: EdwardsPoint = derivePublicKey(spendScalar)
    ): ByteArray {
        val scalar = spendScalar.mod(curveOrder)
        clairveilRequire(scalar.signum() > 0, ClairveilErrorCode.INVALID_BYTES) {
            "Spend scalar must be non-zero"
        }
        while (true) {
            val r = randomScalar()
            val rPublicKey = derivePublicKey(r)
            val challenge = mimcHash(rPublicKey.x, rPublicKey.y, spendPublicKey.x, spendPublicKey.y, messageHash)
            val s = r.add(challenge.multiply(scalar)).mod(curveOrder)
            if (s < fieldModulus) {
                return encodePoint(rPublicKey) + scalarBytes(s)
            }
        }
    }

    fun asymEncrypt(
        plaintext: ByteArray,
        receiverPublicKey: EdwardsPoint
    ): ByteArray = asymEncryptInternal(plaintext, receiverPublicKey).first

    fun asymEncryptWithViewTag(
        plaintext: ByteArray,
        receiverPublicKey: EdwardsPoint,
        outputCommitment: ByteArray,
        outputIndex: Int
    ): GoEncryptedTransferNote {
        val (ciphertext, sharedPoint) = asymEncryptInternal(plaintext, receiverPublicKey)
        return GoEncryptedTransferNote(
            ciphertext = ciphertext,
            viewTag = deriveViewTag(sharedPoint, outputCommitment, outputIndex)
        )
    }

    fun deriveViewTag(
        sharedPoint: EdwardsPoint,
        outputCommitment: ByteArray,
        outputIndex: Int
    ): ByteArray {
        clairveilRequire(outputCommitment.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_BYTES) {
            "Output commitment must be ${Bytes32.SIZE} bytes"
        }
        clairveilRequire(outputIndex >= 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Output index must be non-negative"
        }
        val viewTagFull = mimcHash(
            hashString("clairveil.view_tag.v1"),
            sharedPoint.x,
            sharedPoint.y,
            BigInteger(1, outputCommitment),
            BigInteger.valueOf(outputIndex.toLong())
        )
        return canonicalBytes(viewTagFull).copyOfRange(0, ClairveilProtocol.VIEW_TAG_LENGTH)
    }

    private fun asymEncryptInternal(
        plaintext: ByteArray,
        receiverPublicKey: EdwardsPoint
    ): Pair<ByteArray, EdwardsPoint> {
        val ephemeralPrivate = randomScalar()
        val ephemeralPublic = derivePublicKey(ephemeralPrivate)
        val sharedPoint = scalarMultiply(receiverPublicKey, ephemeralPrivate)
        val key = CryptoPrimitives.sha256(encodePoint(sharedPoint))
        val nonce = CryptoPrimitives.randomBytes(EncryptedNote.NONCE_SIZE)
        val ciphertext = CryptoPrimitives.aesGcmEncrypt(
            key = key,
            nonce = nonce,
            plaintext = plaintext,
            aad = ByteArray(0)
        )
        return (encodePoint(ephemeralPublic) + nonce + ciphertext) to sharedPoint
    }

    fun asymDecrypt(
        ciphertext: ByteArray,
        privateScalar: BigInteger
    ): ByteArray {
        clairveilRequire(ciphertext.size > Bytes32.SIZE + EncryptedNote.NONCE_SIZE + 16, ClairveilErrorCode.INVALID_NOTE) {
            "Invalid ECIES ciphertext length"
        }
        val ephemeralPublic = decodePoint(ciphertext.copyOfRange(0, Bytes32.SIZE))
        val nonce = ciphertext.copyOfRange(Bytes32.SIZE, Bytes32.SIZE + EncryptedNote.NONCE_SIZE)
        val encrypted = ciphertext.copyOfRange(Bytes32.SIZE + EncryptedNote.NONCE_SIZE, ciphertext.size)
        val sharedPoint = scalarMultiply(ephemeralPublic, privateScalar.mod(curveOrder))
        val key = CryptoPrimitives.sha256(encodePoint(sharedPoint))
        return CryptoPrimitives.aesGcmDecrypt(key, nonce, encrypted, ByteArray(0))
    }

    fun randomFieldElement(): BigInteger {
        while (true) {
            val candidate = BigInteger(1, CryptoPrimitives.randomBytes(Bytes32.SIZE))
            if (candidate < fieldModulus) return candidate
        }
    }

    fun randomScalar(): BigInteger {
        while (true) {
            val candidate = BigInteger(1, CryptoPrimitives.randomBytes(Bytes32.SIZE)).mod(curveOrder)
            if (candidate.signum() > 0) return candidate
        }
    }

    fun canonicalBytes(value: BigInteger): ByteArray = fr(value).toFixedBytes()

    fun canonicalHex(value: BigInteger): String = Hex.encode(canonicalBytes(value))

    fun scalarBytes(value: BigInteger): ByteArray = value.mod(curveOrder).toFixedBytes()

    fun noteToJson(note: GoPlainNote): ByteArray =
        buildString {
            append('{')
            append("\"rsx\":").append(note.receiverSpendPubKeyX)
            append(",\"rsy\":").append(note.receiverSpendPubKeyY)
            append(",\"rvx\":").append(note.receiverViewPubKeyX)
            append(",\"rvy\":").append(note.receiverViewPubKeyY)
            append(",\"am\":").append(note.amount)
            append(",\"as\":").append(note.assetId)
            append(",\"rn\":").append(note.randomness)
            append(",\"mm\":\"").append(escapeJson(note.memo)).append("\"")
            append('}')
        }.encodeToByteArray()

    fun noteFromJson(bytes: ByteArray): GoPlainNote {
        val json = bytes.decodeToString()
        return GoPlainNote(
            receiverSpendPubKeyX = readBigInt(json, "rsx"),
            receiverSpendPubKeyY = readBigInt(json, "rsy"),
            receiverViewPubKeyX = readBigInt(json, "rvx"),
            receiverViewPubKeyY = readBigInt(json, "rvy"),
            amount = readBigInt(json, "am"),
            assetId = readBigInt(json, "as"),
            randomness = readBigInt(json, "rn"),
            memo = readString(json, "mm")
        )
    }

    fun denomFromAssetField(assetField: BigInteger): String =
        when (assetField) {
            assetIdField("uclair") -> "uclair"
            else -> "field:${Hex.encode(canonicalBytes(assetField))}"
        }

    private fun deriveScalarFromSeed(seed: ByteArray): BigInteger {
        val scalar = BigInteger(1, seed).mod(curveOrder)
        return if (scalar.signum() == 0) BigInteger.ONE else scalar
    }

    private fun scalarMultiply(
        point: EdwardsPoint,
        scalar: BigInteger
    ): EdwardsPoint {
        var result = identityPoint
        var addend = point
        var k = scalar
        while (k.signum() > 0) {
            if (k.testBit(0)) result = addPoints(result, addend)
            addend = addPoints(addend, addend)
            k = k.shiftRight(1)
        }
        return result
    }

    private fun addPoints(
        p1: EdwardsPoint,
        p2: EdwardsPoint
    ): EdwardsPoint {
        val x1 = p1.x
        val y1 = p1.y
        val x2 = p2.x
        val y2 = p2.y
        val x1x2 = mul(x1, x2)
        val y1y2 = mul(y1, y2)
        val x1y2 = mul(x1, y2)
        val y1x2 = mul(y1, x2)
        val dxyuv = mul(curveD, mul(x1y2, y1x2))
        val x = mul(add(x1y2, y1x2), add(BigInteger.ONE, dxyuv).modInverse(fieldModulus))
        val y = mul(add(y1y2, x1x2), sub(BigInteger.ONE, dxyuv).modInverse(fieldModulus))
        return EdwardsPoint(x, y)
    }

    private fun buildMimcConstants(): List<BigInteger> {
        var rnd = keccak256("seed".encodeToByteArray())
        val constants = ArrayList<BigInteger>(MIMC_ROUNDS)
        repeat(MIMC_ROUNDS) {
            rnd = keccak256(rnd)
            constants += fr(BigInteger(1, rnd))
        }
        return constants
    }

    private fun keccak256(input: ByteArray): ByteArray {
        val digest = KeccakDigest(256)
        digest.update(input, 0, input.size)
        return ByteArray(32).also { digest.doFinal(it, 0) }
    }

    private fun modSqrt(value: BigInteger): BigInteger? {
        val a = fr(value)
        if (a.signum() == 0) return BigInteger.ZERO
        if (a.modPow(fieldModulus.subtract(BigInteger.ONE).divide(BigInteger.TWO), fieldModulus) != BigInteger.ONE) {
            return null
        }
        var q = fieldModulus.subtract(BigInteger.ONE)
        var s = 0
        while (!q.testBit(0)) {
            q = q.shiftRight(1)
            s += 1
        }
        var z = BigInteger.TWO
        while (z.modPow(fieldModulus.subtract(BigInteger.ONE).divide(BigInteger.TWO), fieldModulus) != fieldModulus.subtract(BigInteger.ONE)) {
            z = z.add(BigInteger.ONE)
        }
        var m = s
        var c = z.modPow(q, fieldModulus)
        var t = a.modPow(q, fieldModulus)
        var r = a.modPow(q.add(BigInteger.ONE).shiftRight(1), fieldModulus)
        while (t != BigInteger.ONE) {
            var i = 1
            var t2i = mul(t, t)
            while (t2i != BigInteger.ONE) {
                t2i = mul(t2i, t2i)
                i += 1
                if (i >= m) return null
            }
            val b = c.modPow(BigInteger.ONE.shiftLeft(m - i - 1), fieldModulus)
            r = mul(r, b)
            c = mul(b, b)
            t = mul(t, c)
            m = i
        }
        return r
    }

    private fun readBigInt(
        json: String,
        key: String
    ): BigInteger {
        val match = Regex(""""$key"\s*:\s*"?([0-9]+)"?""").find(json)
            ?: clairveilError(ClairveilErrorCode.INVALID_NOTE, "Missing note field $key")
        return BigInteger(match.groupValues[1])
    }

    private fun readString(
        json: String,
        key: String
    ): String {
        val match = Regex(""""$key"\s*:\s*"((?:\\.|[^"\\])*)"""").find(json)
            ?: clairveilError(ClairveilErrorCode.INVALID_NOTE, "Missing note field $key")
        return unescapeJson(match.groupValues[1])
    }

    private fun escapeJson(value: String): String =
        buildString {
            for (char in value) {
                when (char) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\b' -> append("\\b")
                    '\u000c' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> {
                        if (char.code < 0x20) {
                            append("\\u").append(char.code.toString(16).padStart(4, '0'))
                        } else {
                            append(char)
                        }
                    }
                }
            }
        }

    private fun unescapeJson(value: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < value.length) {
            val char = value[i++]
            if (char != '\\') {
                out.append(char)
                continue
            }
            clairveilRequire(i < value.length, ClairveilErrorCode.INVALID_NOTE) { "Invalid JSON escape" }
            when (val escaped = value[i++]) {
                '"', '\\', '/' -> out.append(escaped)
                'b' -> out.append('\b')
                'f' -> out.append('\u000c')
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                't' -> out.append('\t')
                'u' -> {
                    clairveilRequire(i + 4 <= value.length, ClairveilErrorCode.INVALID_NOTE) { "Invalid unicode escape" }
                    out.append(value.substring(i, i + 4).toInt(16).toChar())
                    i += 4
                }
                else -> clairveilError(ClairveilErrorCode.INVALID_NOTE, "Invalid JSON escape")
            }
        }
        return out.toString()
    }

    private fun isLexicographicallyLargest(value: BigInteger): Boolean = fr(value) > halfField

    private fun fr(value: BigInteger): BigInteger = value.mod(fieldModulus)

    private fun add(
        a: BigInteger,
        b: BigInteger
    ): BigInteger = a.add(b).mod(fieldModulus)

    private fun sub(
        a: BigInteger,
        b: BigInteger
    ): BigInteger = a.subtract(b).mod(fieldModulus)

    private fun mul(
        a: BigInteger,
        b: BigInteger
    ): BigInteger = a.multiply(b).mod(fieldModulus)

    private fun neg(value: BigInteger): BigInteger =
        if (value.signum() == 0) BigInteger.ZERO else fieldModulus.subtract(fr(value))

    private fun BigInteger.toFixedBytes(): ByteArray {
        val raw = toByteArray()
        val unsigned = if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
        clairveilRequire(unsigned.size <= Bytes32.SIZE, ClairveilErrorCode.INVALID_BYTES) {
            "Field element overflow"
        }
        return ByteArray(Bytes32.SIZE - unsigned.size) + unsigned
    }
}
