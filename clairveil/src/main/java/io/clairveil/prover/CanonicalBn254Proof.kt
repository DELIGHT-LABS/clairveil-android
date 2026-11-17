package io.clairveil.prover

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import java.math.BigInteger

internal object CanonicalBn254Proof {
    const val WIRE_SIZE: Int = 164

    private const val G1_SIZE = 32
    private const val G2_SIZE = 64
    private const val COMPRESSED_SMALLEST = 0x80
    private const val COMPRESSED_LARGEST = 0xc0
    private const val COMPRESSED_INFINITY = 0x40
    private const val METADATA_MASK = 0xc0
    private const val COORDINATE_MASK = 0x3f

    private val baseFieldModulus = BigInteger(
        "21888242871839275222246405745257275088696311157297823662689037894645226208583"
    )
    private val scalarFieldModulus = BigInteger(
        "21888242871839275222246405745257275088548364400416034343698204186575808495617"
    )
    private val curveB = BigInteger.valueOf(3)
    private val twistB: Fp2 by lazy {
        Fp2(BigInteger.valueOf(9), BigInteger.ONE).inverse().times(Fp2(curveB, BigInteger.ZERO))
    }

    fun validate(bytes: ByteArray) {
        if (bytes.size != WIRE_SIZE) invalid("proof must be exactly $WIRE_SIZE bytes")
        decodeG1(bytes.copyOfRange(0, G1_SIZE), "Ar")
        decodeG2(bytes.copyOfRange(G1_SIZE, G1_SIZE + G2_SIZE), "Bs")
        decodeG1(bytes.copyOfRange(96, 128), "Krs")
        if (bytes.copyOfRange(128, 132).any { it != 0.toByte() }) {
            invalid("proof commitments are not supported")
        }
        decodeG1(bytes.copyOfRange(132, 164), "commitment proof")
    }

    private fun decodeG1(encoded: ByteArray, label: String) {
        val metadata = encoded[0].toInt() and METADATA_MASK
        if (metadata == COMPRESSED_INFINITY) {
            requireCanonicalInfinity(encoded, label)
            return
        }
        requireCompressed(metadata, label)
        val x = decodeCoordinate(encoded, 0, G1_SIZE, label)
        val rhs = mod(x.modPow(BigInteger.valueOf(3), baseFieldModulus) + curveB)
        var y = rhs.modSqrt(baseFieldModulus) ?: invalid("$label compressed coordinate has no square root")
        y = chooseRoot(y, metadata == COMPRESSED_LARGEST)
        if (mod(y * y) != rhs) invalid("$label is not on the BN254 curve")
    }

    private fun decodeG2(encoded: ByteArray, label: String) {
        val metadata = encoded[0].toInt() and METADATA_MASK
        if (metadata == COMPRESSED_INFINITY) {
            requireCanonicalInfinity(encoded, label)
            return
        }
        requireCompressed(metadata, label)
        val x = Fp2(
            a0 = decodeCoordinate(encoded, G1_SIZE, G2_SIZE, "$label.x.a0"),
            a1 = decodeCoordinate(encoded, 0, G1_SIZE, "$label.x.a1")
        )
        val rhs = x.square().times(x).plus(twistB)
        var y = rhs.sqrt() ?: invalid("$label compressed coordinate has no square root")
        if (y.isLexicographicallyLargest() != (metadata == COMPRESSED_LARGEST)) y = y.negate()
        if (y.square() != rhs) invalid("$label is not on the BN254 twist")
        if (!JacobianPoint.fromAffine(x, y).multiply(scalarFieldModulus).isInfinity()) {
            invalid("$label is outside the BN254 prime-order subgroup")
        }
    }

    private fun decodeCoordinate(encoded: ByteArray, start: Int, end: Int, label: String): BigInteger {
        val bytes = encoded.copyOfRange(start, end)
        if (start == 0) bytes[0] = (bytes[0].toInt() and COORDINATE_MASK).toByte()
        val value = BigInteger(1, bytes)
        if (value >= baseFieldModulus) invalid("$label coordinate is not canonically encoded")
        return value
    }

    private fun requireCanonicalInfinity(encoded: ByteArray, label: String) {
        if ((encoded[0].toInt() and COORDINATE_MASK) != 0 || encoded.drop(1).any { it != 0.toByte() }) {
            invalid("$label infinity encoding is not canonical")
        }
    }

    private fun requireCompressed(metadata: Int, label: String) {
        if (metadata != COMPRESSED_SMALLEST && metadata != COMPRESSED_LARGEST) {
            invalid("$label is not compressed")
        }
    }

    private fun chooseRoot(root: BigInteger, largest: Boolean): BigInteger {
        val negated = mod(root.negate())
        val selected = if ((root > negated) == largest) root else negated
        if ((selected > mod(selected.negate())) != largest) {
            invalid("compressed point root sign is not canonical")
        }
        return selected
    }

    private fun BigInteger.modSqrt(modulus: BigInteger): BigInteger? {
        if (signum() == 0) return BigInteger.ZERO
        val candidate = modPow(modulus.add(BigInteger.ONE).shiftRight(2), modulus)
        return candidate.takeIf { it.multiply(it).mod(modulus) == mod(modulus) }
    }

    private fun mod(value: BigInteger): BigInteger = value.mod(baseFieldModulus)

    private fun invalid(message: String): Nothing = throw ClairveilException(
        ClairveilErrorCode.INVALID_PROVER_RESPONSE,
        "Invalid canonical BN254 proof: $message"
    )

    private data class Fp2(val a0: BigInteger, val a1: BigInteger) {
        constructor(a0: Long, a1: Long) : this(BigInteger.valueOf(a0), BigInteger.valueOf(a1))

        private val c0: BigInteger = mod(a0)
        private val c1: BigInteger = mod(a1)

        fun plus(other: Fp2): Fp2 = Fp2(c0 + other.c0, c1 + other.c1)

        fun minus(other: Fp2): Fp2 = Fp2(c0 - other.c0, c1 - other.c1)

        fun times(other: Fp2): Fp2 = Fp2(
            c0 * other.c0 - c1 * other.c1,
            c0 * other.c1 + c1 * other.c0
        )

        fun square(): Fp2 = times(this)

        fun double(): Fp2 = Fp2(c0.shiftLeft(1), c1.shiftLeft(1))

        fun times(value: BigInteger): Fp2 = Fp2(c0 * value, c1 * value)

        fun negate(): Fp2 = Fp2(c0.negate(), c1.negate())

        fun inverse(): Fp2 {
            val denominator = mod(c0 * c0 + c1 * c1).modInverse(baseFieldModulus)
            return Fp2(c0 * denominator, c1.negate() * denominator)
        }

        fun pow(exponent: BigInteger): Fp2 {
            var result = ONE
            var base = this
            for (bit in exponent.bitLength() - 1 downTo 0) {
                result = result.square()
                if (exponent.testBit(bit)) result = result.times(base)
            }
            return result
        }

        fun sqrt(): Fp2? {
            if (isZero()) return ZERO
            val norm = mod(c0 * c0 + c1 * c1)
            if (norm.modPow(baseFieldModulus.subtract(BigInteger.ONE).shiftRight(1), baseFieldModulus) != BigInteger.ONE) {
                return null
            }
            val a1 = pow(baseFieldModulus.subtract(BigInteger.valueOf(3)).shiftRight(2))
            val alpha = a1.square().times(this)
            val x0 = times(a1)
            val root = if (alpha == MINUS_ONE) {
                Fp2(x0.c1.negate(), x0.c0)
            } else {
                x0.times(ONE.plus(alpha).pow(baseFieldModulus.subtract(BigInteger.ONE).shiftRight(1)))
            }
            return root.takeIf { it.square() == this }
        }

        fun isZero(): Boolean = c0.signum() == 0 && c1.signum() == 0

        fun isLexicographicallyLargest(): Boolean =
            if (c1.signum() == 0) c0 > mod(c0.negate()) else c1 > mod(c1.negate())

        override fun equals(other: Any?): Boolean = other is Fp2 && c0 == other.c0 && c1 == other.c1

        override fun hashCode(): Int = 31 * c0.hashCode() + c1.hashCode()

        companion object {
            val ZERO = Fp2(BigInteger.ZERO, BigInteger.ZERO)
            val ONE = Fp2(BigInteger.ONE, BigInteger.ZERO)
            val MINUS_ONE = Fp2(baseFieldModulus.subtract(BigInteger.ONE), BigInteger.ZERO)
        }
    }

    private data class JacobianPoint(val x: Fp2, val y: Fp2, val z: Fp2) {
        fun isInfinity(): Boolean = z.isZero()

        fun double(): JacobianPoint {
            if (isInfinity() || y.isZero()) return INFINITY
            val a = x.square()
            val b = y.square()
            val c = b.square()
            val d = x.plus(b).square().minus(a).minus(c).double()
            val e = a.times(BigInteger.valueOf(3))
            val f = e.square()
            val x3 = f.minus(d.double())
            val y3 = e.times(d.minus(x3)).minus(c.times(BigInteger.valueOf(8)))
            val z3 = y.times(z).double()
            return JacobianPoint(x3, y3, z3)
        }

        fun add(other: JacobianPoint): JacobianPoint {
            if (isInfinity()) return other
            if (other.isInfinity()) return this
            val z1z1 = z.square()
            val z2z2 = other.z.square()
            val u1 = x.times(z2z2)
            val u2 = other.x.times(z1z1)
            val s1 = y.times(other.z).times(z2z2)
            val s2 = other.y.times(z).times(z1z1)
            if (u1 == u2) return if (s1 == s2) double() else INFINITY
            val h = u2.minus(u1)
            val i = h.double().square()
            val j = h.times(i)
            val r = s2.minus(s1).double()
            val v = u1.times(i)
            val x3 = r.square().minus(j).minus(v.double())
            val y3 = r.times(v.minus(x3)).minus(s1.times(j).double())
            val z3 = z.plus(other.z).square().minus(z1z1).minus(z2z2).times(h)
            return JacobianPoint(x3, y3, z3)
        }

        fun multiply(scalar: BigInteger): JacobianPoint {
            var result = INFINITY
            for (bit in scalar.bitLength() - 1 downTo 0) {
                result = result.double()
                if (scalar.testBit(bit)) result = result.add(this)
            }
            return result
        }

        companion object {
            val INFINITY = JacobianPoint(Fp2.ZERO, Fp2.ONE, Fp2.ZERO)

            fun fromAffine(x: Fp2, y: Fp2): JacobianPoint = JacobianPoint(x, y, Fp2.ONE)
        }
    }
}
