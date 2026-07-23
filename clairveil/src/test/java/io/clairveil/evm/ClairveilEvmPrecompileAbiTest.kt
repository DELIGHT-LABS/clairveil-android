package io.clairveil.evm

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilNote
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.EncryptedNote
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.PreparedDisclosure
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.ShieldedAddressCodec
import io.clairveil.core.TransferDisclosurePolicy
import io.clairveil.core.TransferInput
import io.clairveil.core.TransferOutput
import io.clairveil.core.TransferPayload
import io.clairveil.core.UserDisclosureMode
import io.clairveil.core.WithdrawPayload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger

class ClairveilEvmPrecompileAbiTest {
    @Test
    fun depositAdapterUsesZeroEvmValue() {
        val commitment = bytes32(0x11)
        val encryptedNote = encryptedNote(0x21)

        val call = ClairveilEvmPrecompileAbiAdapter().encodeDeposit(
            DepositSubmitRequest(
                assetId = AssetId("utest"),
                amount = BaseUnits.of(7),
                commitment = commitment,
                encryptedNote = encryptedNote
            )
        )

        assertEquals(ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS, call.to)
        assertEquals("0", call.valueWei)
        assertArrayEquals(ClairveilEvmPrecompileAbi.depositSelector, call.data.copyOfRange(0, 4))
    }

    @Test
    fun receiptVerifierRequiresDepositEvent() {
        val commitment = bytes32(0x11)
        val receipt = """
            {
              "transactionHash": "0xabc",
              "blockNumber": "0x7",
              "status": "0x1",
              "logs": [
                {
                  "address": "${ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS}",
                  "topics": [
                    "0x${ClairveilEvmPrecompileAbi.depositEventTopicHex}",
                    "0x${Hex.encode(ByteArray(12) + Hex.decode("0x1000000000000000000000000000000000000101"))}"
                  ],
                  "data": "0x${Hex.encode(encodeStringAndBytes("7utest", commitment.toByteArray()))}",
                  "transactionHash": "0xabc",
                  "blockNumber": "0x7",
                  "logIndex": "0x0"
                }
              ]
            }
        """.trimIndent()

        ClairveilEvmReceiptVerifier.requireDeposit(
            tx = io.clairveil.core.TxResult(txHash = "0xabc", heightOrBlock = 7, rawResponse = receipt),
            precompileAddress = ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS,
            expectedAmount = "7utest",
            expectedCommitment = commitment
        )
    }

    @Test
    fun depositTupleUsesDynamicOffsets() {
        val data = EvmAbi.functionCall(
            ClairveilEvmPrecompileAbi.DEPOSIT_SIGNATURE,
            EvmAbi.Value.Tuple(
                listOf(
                    EvmAbi.Value.StringValue("7utest"),
                    EvmAbi.Value.BytesValue(byteArrayOf(0x01, 0x02)),
                    EvmAbi.Value.BytesValue(byteArrayOf(0x03))
                )
            )
        )

        assertArrayEquals(ClairveilEvmPrecompileAbi.depositSelector, data.copyOfRange(0, 4))
        assertEquals(32, readWordInt(data, 4))

        val tupleBase = 4 + EvmAbi.WORD_SIZE
        assertEquals(96, readWordInt(data, tupleBase))
        assertEquals(160, readWordInt(data, tupleBase + EvmAbi.WORD_SIZE))
        assertEquals(224, readWordInt(data, tupleBase + EvmAbi.WORD_SIZE * 2))

        val amountBase = tupleBase + 96
        assertEquals(6, readWordInt(data, amountBase))
        assertEquals("7utest", data.copyOfRange(amountBase + EvmAbi.WORD_SIZE, amountBase + EvmAbi.WORD_SIZE + 6).decodeToString())
    }

    @Test
    fun depositAdapterEncodesProofWhenFutureAbiIsEnabled() {
        val call = ClairveilEvmPrecompileAbiAdapter(depositProofAbiEnabled = true).encodeDeposit(
            DepositSubmitRequest(
                assetId = AssetId("utest"),
                amount = BaseUnits.of(7),
                commitment = bytes32(0x11),
                encryptedNote = encryptedNote(0x21),
                proofBytes = byteArrayOf(0x01, 0x02, 0x03)
            )
        )

        val decoded = ClairveilEvmPrivacyCallDecoder.decode(call.data) as ClairveilEvmPrivacyCall.Deposit
        assertArrayEquals(ClairveilEvmPrecompileAbi.depositWithProofSelector, call.data.copyOfRange(0, 4))
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03), decoded.proofBytes)
    }

    @Test
    fun transferAdapterEncodesBytesArrays() {
        val nullifier = bytes32(0x31)
        val commitment = bytes32(0x41)
        val secondNullifier = bytes32(0x32)
        val secondCommitment = bytes32(0x42)
        val payload = TransferPayload(
            root = bytes32(0x21),
            assetId = AssetId("utest"),
            inputs = listOf(
                TransferInput(
                    assetId = AssetId("utest"),
                    amount = BaseUnits.of(7),
                    commitment = bytes32(0x11),
                    nullifier = nullifier,
                    merklePath = MerklePath(root = bytes32(0x21), siblings = emptyList(), leafIndex = 0)
                ),
                TransferInput(
                    assetId = AssetId("utest"),
                    amount = BaseUnits.of(3),
                    commitment = bytes32(0x12),
                    nullifier = secondNullifier,
                    merklePath = MerklePath(root = bytes32(0x21), siblings = emptyList(), leafIndex = 1)
                )
            ),
            outputs = listOf(
                TransferOutput(
                    note = note(7),
                    commitment = commitment,
                    encryptedNote = encryptedNote(0x51),
                    viewTag = byteArrayOf(0x13, 0x14)
                ),
                TransferOutput(
                    note = note(3),
                    commitment = secondCommitment,
                    encryptedNote = encryptedNote(0x52),
                    viewTag = byteArrayOf(0x15, 0x16)
                )
            )
        )

        val call = ClairveilEvmPrecompileAbiAdapter().encodeTransfer(payload, byteArrayOf(0x01))
        assertEquals(ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS, call.to)
        assertEquals("0", call.valueWei)
        assertArrayEquals(ClairveilEvmPrecompileAbi.transferSelector, call.data.copyOfRange(0, 4))

        val tupleBase = 4 + EvmAbi.WORD_SIZE
        assertEquals(32, readWordInt(call.data, 4))
        assertEquals(448, readWordInt(call.data, tupleBase))

        val nullifiersArrayBase = tupleBase + readWordInt(call.data, tupleBase + EvmAbi.WORD_SIZE * 2)
        assertEquals(2, readWordInt(call.data, nullifiersArrayBase))
        assertEquals(64, readWordInt(call.data, nullifiersArrayBase + EvmAbi.WORD_SIZE))

        val firstNullifierBase = nullifiersArrayBase + EvmAbi.WORD_SIZE + 64
        assertEquals(Bytes32.SIZE, readWordInt(call.data, firstNullifierBase))
        assertArrayEquals(
            nullifier.toByteArray(),
            call.data.copyOfRange(firstNullifierBase + EvmAbi.WORD_SIZE, firstNullifierBase + EvmAbi.WORD_SIZE + Bytes32.SIZE)
        )

        val viewTagsArrayBase = tupleBase + readWordInt(call.data, tupleBase + EvmAbi.WORD_SIZE * 5)
        assertEquals(2, readWordInt(call.data, viewTagsArrayBase))
        val firstViewTagBase = viewTagsArrayBase + EvmAbi.WORD_SIZE + readWordInt(
            call.data,
            viewTagsArrayBase + EvmAbi.WORD_SIZE
        )
        assertEquals(2, readWordInt(call.data, firstViewTagBase))
        assertArrayEquals(
            byteArrayOf(0x13, 0x14),
            call.data.copyOfRange(firstViewTagBase + EvmAbi.WORD_SIZE, firstViewTagBase + EvmAbi.WORD_SIZE + 2)
        )
    }

    @Test
    fun transferCallDecoderRestoresUserDisclosureFields() {
        val userDigest = bytes32(0x71)
        val targetPubKey = ByteArray(Bytes32.SIZE) { index -> (index + 1).toByte() }
        val payloadBytes = """{"version":"v4","plane":"user"}""".encodeToByteArray()
        val payload = transferPayload(
            userPrivacyPolicy = TransferDisclosurePolicy.AMOUNT_TO.wireValue,
            userDisclosureMode = UserDisclosureMode.RECIPIENT_ENCRYPTED.wireValue,
            preparedUserDisclosure = PreparedDisclosure(
                digest = userDigest,
                targetPubKey = targetPubKey,
                payload = payloadBytes
            )
        )

        val callData = ClairveilEvmPrecompileAbiAdapter().encodeTransfer(payload, byteArrayOf(0x01)).data
        val decoded = ClairveilEvmPrivacyCallDecoder.decode(callData) as ClairveilEvmPrivacyCall.Transfer

        assertEquals(TransferDisclosurePolicy.AMOUNT_TO.wireValue, decoded.userPrivacyPolicy)
        assertEquals(UserDisclosureMode.RECIPIENT_ENCRYPTED.wireValue, decoded.userDisclosureMode)
        assertEquals(userDigest, decoded.preparedUserDisclosure.digest)
        assertArrayEquals(targetPubKey, decoded.preparedUserDisclosure.targetPubKey)
        assertArrayEquals(payloadBytes, decoded.preparedUserDisclosure.payload)
        assertArrayEquals(byteArrayOf(0x13, 0x14), decoded.viewTags.first())
    }

    @Test(expected = io.clairveil.core.ClairveilException::class)
    fun transferAdapterRejectsSelfViewDisclosureForEvmTransport() {
        val payload = transferPayload(
            preparedSelfViewDisclosure = PreparedDisclosure(
                digest = bytes32(0x77),
                payload = byteArrayOf(0x01, 0x02)
            )
        )

        ClairveilEvmPrecompileAbiAdapter().encodeTransfer(payload, byteArrayOf(0x01))
    }

    @Test(expected = io.clairveil.core.ClairveilException::class)
    fun transferAdapterRejectsInvalidJoinSplitShape() {
        val payload = TransferPayload(
            root = bytes32(0x21),
            assetId = AssetId("utest"),
            inputs = listOf(
                TransferInput(
                    assetId = AssetId("utest"),
                    amount = BaseUnits.of(7),
                    commitment = bytes32(0x11),
                    nullifier = bytes32(0x31),
                    merklePath = MerklePath(root = bytes32(0x21), siblings = emptyList(), leafIndex = 0)
                )
            ),
            outputs = listOf(
                TransferOutput(
                    note = note(7),
                    commitment = bytes32(0x41),
                    encryptedNote = encryptedNote(0x51)
                )
            )
        )

        ClairveilEvmPrecompileAbiAdapter().encodeTransfer(payload, byteArrayOf(0x01))
    }

    @Test
    fun withdrawAdapterEncodesRecipientAsAddress() {
        val recipient = "0x1000000000000000000000000000000000000102"
        val newNoteCommitment = bytes32(0x04).toByteArray()
        val payload = WithdrawPayload(
            root = bytes32(0x22),
            input = TransferInput(
                assetId = AssetId("utest"),
                amount = BaseUnits.of(7),
                commitment = bytes32(0x12),
                nullifier = bytes32(0x32),
                merklePath = MerklePath(root = bytes32(0x22), siblings = emptyList(), leafIndex = 0)
            ),
            transparentRecipient = recipient,
            assetDenom = "utest",
            chainId = "test-chain",
            expiresAtUnix = 1234,
            newNoteCommitment = newNoteCommitment,
            encryptedNote = byteArrayOf(0x07, 0x08)
        )

        val call = ClairveilEvmPrecompileAbiAdapter().encodeWithdraw(payload, byteArrayOf(0x01))
        assertEquals("0", call.valueWei)
        assertArrayEquals(ClairveilEvmPrecompileAbi.withdrawSelector, call.data.copyOfRange(0, 4))

        val tupleBase = 4 + EvmAbi.WORD_SIZE
        assertEquals(32, readWordInt(call.data, 4))
        assertEquals(288, readWordInt(call.data, tupleBase))
        assertEquals(1234, readWordInt(call.data, tupleBase + EvmAbi.WORD_SIZE * 8))

        val addressWord = call.data.copyOfRange(
            tupleBase + EvmAbi.WORD_SIZE * 6,
            tupleBase + EvmAbi.WORD_SIZE * 7
        )
        assertArrayEquals(ByteArray(12) + Hex.decode(recipient), addressWord)

        val newNoteBase = tupleBase + readWordInt(call.data, tupleBase + EvmAbi.WORD_SIZE * 3)
        assertEquals(Bytes32.SIZE, readWordInt(call.data, newNoteBase))
        assertArrayEquals(
            newNoteCommitment,
            call.data.copyOfRange(newNoteBase + EvmAbi.WORD_SIZE, newNoteBase + EvmAbi.WORD_SIZE + Bytes32.SIZE)
        )
    }

    @Test
    fun withdrawAdapterFillsLegacyOutputFieldsWithProtocolPlaceholders() {
        val payload = WithdrawPayload(
            root = bytes32(0x22),
            input = TransferInput(
                assetId = AssetId("utest"),
                amount = BaseUnits.of(7),
                commitment = bytes32(0x12),
                nullifier = bytes32(0x32),
                merklePath = MerklePath(root = bytes32(0x22), siblings = emptyList(), leafIndex = 0)
            ),
            transparentRecipient = "0x1000000000000000000000000000000000000102",
            assetDenom = "utest",
            chainId = "test-chain",
            expiresAtUnix = 1234
        )

        val call = ClairveilEvmPrecompileAbiAdapter().encodeWithdraw(payload, byteArrayOf(0x01))
        val tupleBase = 4 + EvmAbi.WORD_SIZE
        val newNoteBase = tupleBase + readWordInt(call.data, tupleBase + EvmAbi.WORD_SIZE * 3)
        val encryptedNoteBase = tupleBase + readWordInt(call.data, tupleBase + EvmAbi.WORD_SIZE * 4)

        assertEquals(Bytes32.SIZE, readWordInt(call.data, newNoteBase))
        assertArrayEquals(
            ByteArray(Bytes32.SIZE),
            call.data.copyOfRange(newNoteBase + EvmAbi.WORD_SIZE, newNoteBase + EvmAbi.WORD_SIZE + Bytes32.SIZE)
        )
        assertEquals(Bytes32.SIZE, readWordInt(call.data, encryptedNoteBase))
        assertArrayEquals(
            ByteArray(Bytes32.SIZE),
            call.data.copyOfRange(
                encryptedNoteBase + EvmAbi.WORD_SIZE,
                encryptedNoteBase + EvmAbi.WORD_SIZE + Bytes32.SIZE
            )
        )
    }

    @Test
    fun preparedWithdrawAdapterEncodesRelayPayloadForConfiguredPrecompile() {
        val payload = PreparedWithdrawPayload(
            proofHex = "010203",
            rootHex = Hex.encode(ByteArray(Bytes32.SIZE) { 0x22 }),
            nullifierHex = Hex.encode(ByteArray(Bytes32.SIZE) { 0x32 }),
            amount = "7utest",
            recipient = ClairveilEvmAccounts.accountAddressFromEvmAddress(
                "0x1000000000000000000000000000000000000102",
                "test"
            ),
            chainId = "test-chain",
            expiresAtUnix = 1234L
        )

        val call = ClairveilEvmPrecompileAbiAdapter().encodePreparedWithdraw(payload)

        assertArrayEquals(ClairveilEvmPrecompileAbi.withdrawSelector, call.data.copyOfRange(0, 4))
        val tupleBase = 4 + EvmAbi.WORD_SIZE
        val proofBase = tupleBase + readWordInt(call.data, tupleBase)
        val amountBase = tupleBase + readWordInt(call.data, tupleBase + EvmAbi.WORD_SIZE * 5)
        val addressWord = call.data.copyOfRange(
            tupleBase + EvmAbi.WORD_SIZE * 6,
            tupleBase + EvmAbi.WORD_SIZE * 7
        )

        assertEquals(3, readWordInt(call.data, proofBase))
        assertArrayEquals(byteArrayOf(1, 2, 3), call.data.copyOfRange(proofBase + EvmAbi.WORD_SIZE, proofBase + EvmAbi.WORD_SIZE + 3))
        assertEquals(6, readWordInt(call.data, amountBase))
        assertEquals("7utest", call.data.copyOfRange(amountBase + EvmAbi.WORD_SIZE, amountBase + EvmAbi.WORD_SIZE + 6).decodeToString())
        assertArrayEquals(ByteArray(12) + Hex.decode("0x1000000000000000000000000000000000000102"), addressWord)
        assertEquals(1234, readWordInt(call.data, tupleBase + EvmAbi.WORD_SIZE * 8))
    }

    @Test
    fun receiptVerifierRequiresTransferEventRoot() {
        val root = bytes32(0x22)
        val receipt = """
            {
              "transactionHash": "0xabc",
              "blockNumber": "0x7",
              "status": "0x1",
              "logs": [
                {
                  "address": "${ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS}",
                  "topics": [
                    "0x${ClairveilEvmPrecompileAbi.transferEventTopicHex}",
                    "0x${Hex.encode(ByteArray(12) + Hex.decode("0x1000000000000000000000000000000000000101"))}"
                  ],
                  "data": "0x${Hex.encode(encodeSingleBytes(root.toByteArray()))}",
                  "transactionHash": "0xabc",
                  "blockNumber": "0x7",
                  "logIndex": "0x0"
                }
              ]
            }
        """.trimIndent()

        ClairveilEvmReceiptVerifier.requireTransfer(
            tx = io.clairveil.core.TxResult(txHash = "0xabc", heightOrBlock = 7, rawResponse = receipt),
            precompileAddress = ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS,
            expectedRoot = root
        )
    }

    @Test
    fun receiptVerifierRequiresWithdrawEventRecipientAndAmount() {
        val recipient = "0x1000000000000000000000000000000000000102"
        val receipt = """
            {
              "transactionHash": "0xabc",
              "blockNumber": "0x7",
              "status": "0x1",
              "logs": [
                {
                  "address": "${ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS}",
                  "topics": [
                    "0x${ClairveilEvmPrecompileAbi.withdrawEventTopicHex}",
                    "0x${Hex.encode(ByteArray(12) + Hex.decode("0x1000000000000000000000000000000000000101"))}",
                    "0x${Hex.encode(ByteArray(12) + Hex.decode(recipient))}"
                  ],
                  "data": "0x${Hex.encode(encodeSingleString("7utest"))}",
                  "transactionHash": "0xabc",
                  "blockNumber": "0x7",
                  "logIndex": "0x0"
                }
              ]
            }
        """.trimIndent()

        ClairveilEvmReceiptVerifier.requireWithdraw(
            tx = io.clairveil.core.TxResult(txHash = "0xabc", heightOrBlock = 7, rawResponse = receipt),
            precompileAddress = ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS,
            expectedAmount = "7utest",
            expectedRecipient = recipient
        )
    }

    @Test
    fun eventDecoderHandlesPrivacyDeposit() {
        val caller = "0x1000000000000000000000000000000000000101"
        val decoded = ClairveilEvmPrivacyEventDecoder.decode(
            EvmLogEntry(
                topics = listOf(
                    ClairveilEvmPrecompileAbi.depositEventTopic,
                    ByteArray(12) + Hex.decode(caller)
                ),
                data = encodeStringAndBytes("7utest", byteArrayOf(0x01, 0x02, 0x03))
            )
        )

        val deposit = decoded as ClairveilEvmPrivacyEvent.Deposit
        assertEquals(caller, deposit.caller)
        assertEquals("7utest", deposit.amount)
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03), deposit.noteCommitment)
    }

    @Test
    fun eventDecoderIgnoresUnknownTopic() {
        val decoded = ClairveilEvmPrivacyEventDecoder.decode(
            EvmLogEntry(
                topics = listOf(bytes32(0x7f).toByteArray()),
                data = ByteArray(0)
            )
        )

        assertNull(decoded)
    }

    private fun transferPayload(
        userPrivacyPolicy: Int = 0,
        userDisclosureMode: Int = 0,
        preparedUserDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
        preparedSelfViewDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null)
    ): TransferPayload {
        val nullifier = bytes32(0x31)
        val commitment = bytes32(0x41)
        val secondNullifier = bytes32(0x32)
        val secondCommitment = bytes32(0x42)
        return TransferPayload(
            root = bytes32(0x21),
            assetId = AssetId("utest"),
            inputs = listOf(
                TransferInput(
                    assetId = AssetId("utest"),
                    amount = BaseUnits.of(7),
                    commitment = bytes32(0x11),
                    nullifier = nullifier,
                    merklePath = MerklePath(root = bytes32(0x21), siblings = emptyList(), leafIndex = 0)
                ),
                TransferInput(
                    assetId = AssetId("utest"),
                    amount = BaseUnits.of(3),
                    commitment = bytes32(0x12),
                    nullifier = secondNullifier,
                    merklePath = MerklePath(root = bytes32(0x21), siblings = emptyList(), leafIndex = 1)
                )
            ),
            outputs = listOf(
                TransferOutput(
                    note = note(7),
                    commitment = commitment,
                    encryptedNote = encryptedNote(0x51),
                    viewTag = byteArrayOf(0x13, 0x14)
                ),
                TransferOutput(
                    note = note(3),
                    commitment = secondCommitment,
                    encryptedNote = encryptedNote(0x52),
                    viewTag = byteArrayOf(0x15, 0x16)
                )
            ),
            userPrivacyPolicy = userPrivacyPolicy,
            userDisclosureMode = userDisclosureMode,
            preparedUserDisclosure = preparedUserDisclosure,
            preparedSelfViewDisclosure = preparedSelfViewDisclosure
        )
    }

    private fun readWordInt(bytes: ByteArray, offset: Int): Int =
        BigInteger(1, bytes.copyOfRange(offset, offset + EvmAbi.WORD_SIZE)).toInt()

    private fun encodeStringAndBytes(value: String, bytes: ByteArray): ByteArray {
        val stringBytes = value.encodeToByteArray()
        val first = dynamicBytes(stringBytes)
        val second = dynamicBytes(bytes)
        return word(EvmAbi.WORD_SIZE * 2) + word(EvmAbi.WORD_SIZE * 2 + first.size) + first + second
    }

    private fun encodeSingleString(value: String): ByteArray = encodeSingleBytes(value.encodeToByteArray())

    private fun encodeSingleBytes(bytes: ByteArray): ByteArray = word(EvmAbi.WORD_SIZE) + dynamicBytes(bytes)

    private fun dynamicBytes(bytes: ByteArray): ByteArray = word(bytes.size) + rightPad(bytes)

    private fun word(value: Int): ByteArray {
        val raw = BigInteger.valueOf(value.toLong()).toByteArray().dropLeadingSignByte()
        return ByteArray(EvmAbi.WORD_SIZE - raw.size) + raw
    }

    private fun rightPad(bytes: ByteArray): ByteArray {
        val padding = ((bytes.size + EvmAbi.WORD_SIZE - 1) / EvmAbi.WORD_SIZE) * EvmAbi.WORD_SIZE - bytes.size
        return bytes + ByteArray(padding)
    }

    private fun ByteArray.dropLeadingSignByte(): ByteArray =
        if (size > 1 && first() == 0.toByte()) copyOfRange(1, size) else this

    private fun bytes32(seed: Int): Bytes32 = Bytes32.from(ByteArray(Bytes32.SIZE) { (seed + it).toByte() })

    private fun note(amount: Long): ClairveilNote = ClairveilNote(
        assetId = AssetId("utest"),
        amount = BaseUnits.of(amount),
        recipient = ShieldedAddressCodec.encode(
            prefix = "clairs",
            encryptionPublicKey = bytes32(0x61),
            spendTag = ByteArray(16) { (0x71 + it).toByte() },
            viewTag = ByteArray(16) { (0x81 + it).toByte() }
        ),
        rho = bytes32(0x91),
        blinding = bytes32(0xa1)
    )

    private fun encryptedNote(seed: Int): EncryptedNote = EncryptedNote(
        version = ClairveilProtocol.NOTE_VERSION,
        recipientKey = bytes32(seed),
        keySalt = bytes32(seed + 1),
        nonce = ByteArray(EncryptedNote.NONCE_SIZE) { (seed + 2 + it).toByte() },
        ciphertext = ByteArray(17) { (seed + 20 + it).toByte() }
    )
}
