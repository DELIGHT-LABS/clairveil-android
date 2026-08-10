package io.clairveil.evm

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import org.bouncycastle.crypto.digests.KeccakDigest
import java.math.BigInteger

internal object EvmAbi {
    const val WORD_SIZE: Int = 32

    sealed class Value {
        abstract val isDynamic: Boolean

        data class BytesValue(val bytes: ByteArray) : Value() {
            override val isDynamic: Boolean = true
        }

        data class Bytes32Value(val bytes: ByteArray) : Value() {
            init {
                require(bytes.size == WORD_SIZE) { "ABI bytes32 value must be $WORD_SIZE bytes" }
            }

            override val isDynamic: Boolean = false
        }

        data class BytesArray(val values: List<ByteArray>) : Value() {
            override val isDynamic: Boolean = true
        }

        data class StringValue(val value: String) : Value() {
            override val isDynamic: Boolean = true
        }

        data class UintValue(val value: BigInteger, val bits: Int) : Value() {
            constructor(value: Long, bits: Int) : this(BigInteger.valueOf(value), bits)

            override val isDynamic: Boolean = false
        }

        data class AddressValue(val bytes: ByteArray) : Value() {
            override val isDynamic: Boolean = false
        }

        data class Tuple(val components: List<Value>) : Value() {
            override val isDynamic: Boolean = components.any { it.isDynamic }
        }

        data class TupleArray(val values: List<Tuple>) : Value() {
            override val isDynamic: Boolean = true
        }
    }

    fun selector(signature: String): ByteArray = topic(signature).copyOfRange(0, 4)

    fun topic(signature: String): ByteArray {
        val digest = KeccakDigest(256)
        val input = signature.encodeToByteArray()
        digest.update(input, 0, input.size)
        val out = ByteArray(WORD_SIZE)
        digest.doFinal(out, 0)
        return out
    }

    fun functionCall(signature: String, singleTuple: Value.Tuple): ByteArray =
        selector(signature) + encodeArguments(listOf(singleTuple))

    fun functionCall(signature: String, values: List<Value>): ByteArray =
        selector(signature) + encodeArguments(values)

    fun matchesSelector(data: ByteArray, selector: ByteArray): Boolean =
        data.size >= 4 && data.copyOfRange(0, 4).contentEquals(selector)

    fun functionTupleBase(data: ByteArray, selector: ByteArray): Int =
        functionArgumentTupleBase(data, selector, argumentIndex = 0)

    fun functionArgumentTupleBase(data: ByteArray, selector: ByteArray, argumentIndex: Int): Int {
        if (!matchesSelector(data, selector)) {
            throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "ABI function selector mismatch")
        }
        if (argumentIndex < 0) {
            throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "ABI argument index must be non-negative")
        }
        return 4 + readOffset(data, 4 + argumentIndex * WORD_SIZE)
    }

    fun functionBytes32Argument(data: ByteArray, selector: ByteArray, argumentIndex: Int): ByteArray {
        requireFunctionArgument(data, selector, argumentIndex)
        return readWord(data, 4 + argumentIndex * WORD_SIZE)
    }

    fun functionTupleArrayElementBases(data: ByteArray, selector: ByteArray, argumentIndex: Int): List<Int> {
        requireFunctionArgument(data, selector, argumentIndex)
        val arrayBase = 4 + readOffset(data, 4 + argumentIndex * WORD_SIZE)
        return tupleArrayElementBasesAt(data, arrayBase)
    }

    fun stringComponent(data: ByteArray, tupleBase: Int, componentIndex: Int): String =
        bytesComponent(data, tupleBase, componentIndex).decodeToString()

    fun tupleComponentBase(data: ByteArray, tupleBase: Int, componentIndex: Int): Int =
        tupleBase + readOffset(data, tupleBase + componentIndex * WORD_SIZE)

    fun bytesComponent(data: ByteArray, tupleBase: Int, componentIndex: Int): ByteArray {
        val offset = readOffset(data, tupleBase + componentIndex * WORD_SIZE)
        return readDynamicBytes(data, tupleBase + offset)
    }

    fun bytesArrayComponent(data: ByteArray, tupleBase: Int, componentIndex: Int): List<ByteArray> {
        val offset = readOffset(data, tupleBase + componentIndex * WORD_SIZE)
        val arrayBase = tupleBase + offset
        val count = BigInteger(1, readWord(data, arrayBase))
        if (count > BigInteger.valueOf(Int.MAX_VALUE.toLong())) {
            throw ClairveilException(ClairveilErrorCode.INVALID_EVENT, "ABI bytes array is too large")
        }
        return (0 until count.toInt()).map { index ->
            val elementOffset = readOffset(data, arrayBase + WORD_SIZE + index * WORD_SIZE)
            readDynamicBytes(data, arrayBase + WORD_SIZE + elementOffset)
        }
    }

    fun tupleArrayElementBases(data: ByteArray, tupleBase: Int, componentIndex: Int): List<Int> {
        val offset = readOffset(data, tupleBase + componentIndex * WORD_SIZE)
        return tupleArrayElementBasesAt(data, tupleBase + offset)
    }

    private fun tupleArrayElementBasesAt(data: ByteArray, arrayBase: Int): List<Int> {
        val count = BigInteger(1, readWord(data, arrayBase))
        if (count > BigInteger.valueOf(Int.MAX_VALUE.toLong())) {
            throw ClairveilException(ClairveilErrorCode.INVALID_EVENT, "ABI tuple array is too large")
        }
        return (0 until count.toInt()).map { index ->
            val elementOffset = readOffset(data, arrayBase + WORD_SIZE + index * WORD_SIZE)
            arrayBase + WORD_SIZE + elementOffset
        }
    }

    fun uintComponent(data: ByteArray, tupleBase: Int, componentIndex: Int): BigInteger =
        BigInteger(1, readWord(data, tupleBase + componentIndex * WORD_SIZE))

    fun addressComponent(data: ByteArray, tupleBase: Int, componentIndex: Int): ByteArray =
        readWord(data, tupleBase + componentIndex * WORD_SIZE)
            .copyOfRange(WORD_SIZE - EVM_ADDRESS_SIZE, WORD_SIZE)

    fun bytesDataComponent(data: ByteArray, componentIndex: Int): ByteArray {
        val offset = readOffset(data, componentIndex * WORD_SIZE)
        return readDynamicBytes(data, offset)
    }

    fun uintDataComponent(data: ByteArray, componentIndex: Int): BigInteger =
        BigInteger(1, readWord(data, componentIndex * WORD_SIZE))

    fun bytes32DataComponent(data: ByteArray, componentIndex: Int): ByteArray =
        readWord(data, componentIndex * WORD_SIZE)

    fun decodeSingleString(data: ByteArray): String = decodeSingleBytes(data).decodeToString()

    fun decodeSingleBytes(data: ByteArray): ByteArray {
        val offset = readOffset(data, 0)
        return readDynamicBytes(data, offset)
    }

    fun decodeStringAndBytes(data: ByteArray): Pair<String, ByteArray> {
        val firstOffset = readOffset(data, 0)
        val secondOffset = readOffset(data, WORD_SIZE)
        return readDynamicBytes(data, firstOffset).decodeToString() to readDynamicBytes(data, secondOffset)
    }

    private fun encodeArguments(values: List<Value>): ByteArray {
        val heads = ArrayList<ByteArray>(values.size)
        val tails = ArrayList<ByteArray>()
        var dynamicOffset = values.size * WORD_SIZE
        for (value in values) {
            if (value.isDynamic) {
                val encoded = encodeValue(value)
                heads += encodeUint(BigInteger.valueOf(dynamicOffset.toLong()), 256)
                tails += encoded
                dynamicOffset += encoded.size
            } else {
                heads += encodeValue(value)
            }
        }
        return concat(heads + tails)
    }

    private fun encodeValue(value: Value): ByteArray = when (value) {
        is Value.BytesValue -> encodeDynamicBytes(value.bytes)
        is Value.Bytes32Value -> value.bytes.copyOf()
        is Value.BytesArray -> encodeDynamicBytesArray(value.values)
        is Value.StringValue -> encodeDynamicBytes(value.value.encodeToByteArray())
        is Value.UintValue -> encodeUint(value.value, value.bits)
        is Value.AddressValue -> encodeAddress(value.bytes)
        is Value.Tuple -> encodeArguments(value.components)
        is Value.TupleArray -> encodeTupleArray(value.values)
    }

    private fun encodeDynamicBytesArray(values: List<ByteArray>): ByteArray {
        val heads = ArrayList<ByteArray>(values.size + 1)
        val tails = ArrayList<ByteArray>(values.size)
        var dynamicOffset = values.size * WORD_SIZE
        heads += encodeUint(BigInteger.valueOf(values.size.toLong()), 256)
        for (value in values) {
            val encoded = encodeDynamicBytes(value)
            heads += encodeUint(BigInteger.valueOf(dynamicOffset.toLong()), 256)
            tails += encoded
            dynamicOffset += encoded.size
        }
        return concat(heads + tails)
    }

    private fun encodeTupleArray(values: List<Value.Tuple>): ByteArray {
        val heads = ArrayList<ByteArray>(values.size + 1)
        val tails = ArrayList<ByteArray>(values.size)
        var dynamicOffset = values.size * WORD_SIZE
        heads += encodeUint(BigInteger.valueOf(values.size.toLong()), 256)
        for (value in values) {
            val encoded = encodeValue(value)
            heads += encodeUint(BigInteger.valueOf(dynamicOffset.toLong()), 256)
            tails += encoded
            dynamicOffset += encoded.size
        }
        return concat(heads + tails)
    }

    private fun encodeDynamicBytes(bytes: ByteArray): ByteArray =
        encodeUint(BigInteger.valueOf(bytes.size.toLong()), 256) + rightPad(bytes)

    private fun encodeUint(value: BigInteger, bits: Int): ByteArray {
        if (bits <= 0 || bits > 256 || bits % 8 != 0) {
            throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "Invalid ABI uint width: $bits")
        }
        if (value.signum() < 0 || value.bitLength() > bits) {
            throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "ABI uint$bits value is out of range")
        }
        return leftPad(value.toByteArray().dropSignByte())
    }

    private fun encodeAddress(bytes: ByteArray): ByteArray {
        if (bytes.size != EVM_ADDRESS_SIZE) {
            throw ClairveilException(ClairveilErrorCode.INVALID_ADDRESS, "ABI address must be 20 bytes, got ${bytes.size}")
        }
        return ByteArray(WORD_SIZE - EVM_ADDRESS_SIZE) + bytes
    }

    private fun readOffset(data: ByteArray, offset: Int): Int {
        val raw = readWord(data, offset)
        val value = BigInteger(1, raw)
        if (value > BigInteger.valueOf(Int.MAX_VALUE.toLong())) {
            throw ClairveilException(ClairveilErrorCode.INVALID_EVENT, "ABI dynamic offset is too large")
        }
        return value.toInt()
    }

    private fun requireFunctionArgument(data: ByteArray, selector: ByteArray, argumentIndex: Int) {
        if (!matchesSelector(data, selector)) {
            throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "ABI function selector mismatch")
        }
        if (argumentIndex < 0) {
            throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "ABI argument index must be non-negative")
        }
    }

    private fun readDynamicBytes(data: ByteArray, offset: Int): ByteArray {
        val lengthWord = readWord(data, offset)
        val length = BigInteger(1, lengthWord)
        if (length > BigInteger.valueOf(Int.MAX_VALUE.toLong())) {
            throw ClairveilException(ClairveilErrorCode.INVALID_EVENT, "ABI bytes length is too large")
        }
        val start = offset + WORD_SIZE
        val end = start + length.toInt()
        if (offset < 0 || start < WORD_SIZE || end > data.size) {
            throw ClairveilException(ClairveilErrorCode.INVALID_EVENT, "ABI dynamic bytes exceed event data")
        }
        return data.copyOfRange(start, end)
    }

    private fun readWord(data: ByteArray, offset: Int): ByteArray {
        if (offset < 0 || offset + WORD_SIZE > data.size) {
            throw ClairveilException(ClairveilErrorCode.INVALID_EVENT, "ABI word offset is out of bounds")
        }
        return data.copyOfRange(offset, offset + WORD_SIZE)
    }

    private fun rightPad(bytes: ByteArray): ByteArray {
        val padding = paddedSize(bytes.size) - bytes.size
        return if (padding == 0) bytes.copyOf() else bytes + ByteArray(padding)
    }

    private fun leftPad(bytes: ByteArray): ByteArray {
        if (bytes.size > WORD_SIZE) {
            throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "ABI value is wider than 32 bytes")
        }
        return ByteArray(WORD_SIZE - bytes.size) + bytes
    }

    private fun ByteArray.dropSignByte(): ByteArray =
        if (size > 1 && first() == 0.toByte()) copyOfRange(1, size) else this

    private fun paddedSize(size: Int): Int = ((size + WORD_SIZE - 1) / WORD_SIZE) * WORD_SIZE

    private fun concat(chunks: List<ByteArray>): ByteArray {
        val out = ByteArray(chunks.sumOf { it.size })
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        return out
    }

    private const val EVM_ADDRESS_SIZE = 20
}
