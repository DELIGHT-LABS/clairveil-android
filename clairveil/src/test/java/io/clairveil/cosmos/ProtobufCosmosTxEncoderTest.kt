package io.clairveil.cosmos

import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.EncryptedNote
import io.clairveil.core.PreparedWithdrawPayload
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtobufCosmosTxEncoderTest {
    @Test
    fun encodesDepositProofAsFieldFiveWhenPresent() {
        val proofBytes = byteArrayOf(0x01, 0x02, 0x03)
        val unsigned = CosmosUnsignedTx(
            signerAddress = "clair1pyysjzgfpyysjzgfpyysjzgfpyysjzgf0j5ga5",
            accountInfo = CosmosAccountInfo(
                address = "clair1pyysjzgfpyysjzgfpyysjzgfpyysjzgf0j5ga5",
                accountNumber = 7,
                sequence = 3
            ),
            messages = listOf(
                CosmosClairveilMsg.Deposit(
                    creator = "clair1pyysjzgfpyysjzgfpyysjzgfpyysjzgf0j5ga5",
                    amount = "7uclair",
                    noteCommitment = Bytes32.from(ByteArray(Bytes32.SIZE) { 0x11 }),
                    encryptedNote = EncryptedNote(
                        version = ClairveilProtocol.NOTE_VERSION,
                        recipientKey = Bytes32.from(ByteArray(Bytes32.SIZE)),
                        keySalt = Bytes32.from(ByteArray(Bytes32.SIZE)),
                        nonce = ByteArray(12) { 0x21 },
                        ciphertext = byteArrayOf(0x31, 0x32, 0x33)
                    ),
                    proofBytes = proofBytes
                )
            ),
            feeAmount = "1uclair",
            gasLimit = 300_000
        )

        val signRequest = ProtobufCosmosTxEncoder().buildSignRequest(
            unsignedTx = unsigned,
            publicKey = ByteArray(33) { 2 },
            chainId = "clairveil-local-1"
        )

        assertTrue(signRequest.bodyBytes.containsAscii("/clairveil.privacy.v1.MsgDeposit"))
        assertTrue(signRequest.bodyBytes.containsAscii("7uclair"))
        assertTrue(signRequest.bodyBytes.containsBytes(byteArrayOf(0x2a, 0x03, 0x01, 0x02, 0x03)))
    }

    @Test
    fun encodesPreparedWithdrawAsMsgWithdraw() {
        val payload = PreparedWithdrawPayload(
            proofHex = "010203",
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = "10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )
        val unsigned = CosmosUnsignedTx(
            signerAddress = "clair1pyysjzgfpyysjzgfpyysjzgfpyysjzgf0j5ga5",
            accountInfo = CosmosAccountInfo(
                address = "clair1pyysjzgfpyysjzgfpyysjzgfpyysjzgf0j5ga5",
                accountNumber = 7,
                sequence = 3
            ),
            messages = listOf(
                CosmosClairveilMsg.PreparedWithdraw(
                    creator = "clair1pyysjzgfpyysjzgfpyysjzgfpyysjzgf0j5ga5",
                    payload = payload
                )
            ),
            feeAmount = "1uclair",
            gasLimit = 300_000
        )

        val signRequest = ProtobufCosmosTxEncoder().buildSignRequest(
            unsignedTx = unsigned,
            publicKey = ByteArray(33) { 2 },
            chainId = "clairveil-local-1"
        )

        assertTrue(signRequest.bodyBytes.containsAscii("/clairveil.privacy.v1.MsgWithdraw"))
        assertTrue(signRequest.bodyBytes.containsAscii("10uclair"))
        assertTrue(signRequest.bodyBytes.containsAscii("clairveil-local-1"))
        assertFalse(signRequest.bodyBytes.containsBytes(RESERVED_FIELD_5_ZERO_BYTES))
        assertFalse(signRequest.bodyBytes.containsBytes(RESERVED_FIELD_6_ZERO_BYTES))
    }

    private fun ByteArray.containsAscii(value: String): Boolean {
        val needle = value.encodeToByteArray()
        return containsBytes(needle)
    }

    private fun ByteArray.containsBytes(needle: ByteArray): Boolean {
        return indices.any { index ->
            index + needle.size <= size && copyOfRange(index, index + needle.size).contentEquals(needle)
        }
    }

    private companion object {
        private val RESERVED_FIELD_5_ZERO_BYTES = byteArrayOf(0x2a, 0x20) + ByteArray(32)
        private val RESERVED_FIELD_6_ZERO_BYTES = byteArrayOf(0x32, 0x20) + ByteArray(32)
    }
}
