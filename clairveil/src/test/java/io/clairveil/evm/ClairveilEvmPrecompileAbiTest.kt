package io.clairveil.evm

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.BatchTransferPayment
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilNote
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.EncryptedNote
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.PreparedBatchTransferProof
import io.clairveil.core.PreparedDisclosure
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.RootSeed
import io.clairveil.core.ShieldedAddressCodec
import io.clairveil.core.SpendableNote
import io.clairveil.core.TransferDisclosurePolicy
import io.clairveil.core.TransferInput
import io.clairveil.core.TransferOutput
import io.clairveil.core.TransferPayload
import io.clairveil.core.UserDisclosureMode
import io.clairveil.core.WithdrawPayload
import io.clairveil.testing.canonicalDepositProofBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger

class ClairveilEvmPrecompileAbiTest {
    @Test
    fun marooTestnetAbiSelectorsMatchPublishedContract() {
        assertEquals("e6eb7771", ClairveilEvmPrecompileAbi.depositSelectorHex)
        assertEquals("43fd6967", ClairveilEvmPrecompileAbi.transferSelectorHex)
        assertEquals("8ad7ab1c", ClairveilEvmPrecompileAbi.transferWithAuthorizationSelectorHex)
        assertEquals("ce4f349c", ClairveilEvmPrecompileAbi.withdrawSelectorHex)
        assertEquals("b680b59a", ClairveilEvmPrecompileAbi.withdrawWithAuthorizationSelectorHex)
        assertEquals("9750e2e0", ClairveilEvmPrecompileAbi.batchTransferSelectorHex)
        assertEquals("1252f954", ClairveilEvmPrecompileAbi.batchTransferWithAuthorizationSelectorHex)
        assertEquals("3bbb329b", ClairveilEvmPrecompileAbi.singleProofBatchTransferSelectorHex)
        assertEquals("0272cf35", ClairveilEvmPrecompileAbi.singleProofBatchTransferWithAuthorizationSelectorHex)
    }

    @Test
    fun depositAdapterBindsAmountToEvmValueAndProofAbi() {
        val commitment = bytes32(0x11)
        val encryptedNote = encryptedNote(0x21)
        val proofBytes = byteArrayOf(0x01, 0x02, 0x03)

        val call = ClairveilEvmPrecompileAbiAdapter().encodeDeposit(
            DepositSubmitRequest(
                assetId = AssetId("utest"),
                amount = BaseUnits.of(7),
                commitment = commitment,
                encryptedNote = encryptedNote,
                proofBytes = proofBytes
            )
        )

        assertEquals(ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS, call.to)
        assertEquals("7", call.valueWei)
        assertArrayEquals(ClairveilEvmPrecompileAbi.depositSelector, call.data.copyOfRange(0, 4))

        val decoded = ClairveilEvmPrivacyCallDecoder.decode(call.data) as ClairveilEvmPrivacyCall.Deposit
        assertEquals("", decoded.amount)
        assertEquals(commitment, decoded.noteCommitment)
        assertArrayEquals(proofBytes, decoded.proofBytes)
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
                    "0x${Hex.encode(ByteArray(12) + Hex.decode("0x1000000000000000000000000000000000000101"))}",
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
                    EvmAbi.Value.BytesValue(byteArrayOf(0x01, 0x02)),
                    EvmAbi.Value.BytesValue(byteArrayOf(0x03)),
                    EvmAbi.Value.BytesValue(byteArrayOf(0x04, 0x05))
                )
            )
        )

        assertArrayEquals(ClairveilEvmPrecompileAbi.depositSelector, data.copyOfRange(0, 4))
        assertEquals(32, readWordInt(data, 4))

        val tupleBase = 4 + EvmAbi.WORD_SIZE
        assertEquals(96, readWordInt(data, tupleBase))
        assertEquals(160, readWordInt(data, tupleBase + EvmAbi.WORD_SIZE))
        assertEquals(224, readWordInt(data, tupleBase + EvmAbi.WORD_SIZE * 2))

        val commitmentBase = tupleBase + 96
        assertEquals(2, readWordInt(data, commitmentBase))
        assertArrayEquals(byteArrayOf(0x01, 0x02), data.copyOfRange(commitmentBase + EvmAbi.WORD_SIZE, commitmentBase + EvmAbi.WORD_SIZE + 2))
    }

    @Test
    fun depositAdapterEncodesProofForCurrentAbi() {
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
        assertArrayEquals(ClairveilEvmPrecompileAbi.depositSelector, call.data.copyOfRange(0, 4))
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

        val decoded = ClairveilEvmPrivacyCallDecoder.decode(call.data) as ClairveilEvmPrivacyCall.Transfer
        assertEquals(bytes32(0x21), decoded.root)
        assertEquals(listOf(nullifier, secondNullifier), decoded.nullifiers)
        assertEquals(listOf(commitment, secondCommitment), decoded.commitments)
        assertArrayEquals(byteArrayOf(0x13, 0x14), decoded.viewTags[0])
        assertArrayEquals(byteArrayOf(0x15, 0x16), decoded.viewTags[1])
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

    @Test
    fun transferAdapterEncodesSelfViewDisclosureForCurrentAbi() {
        val payload = transferPayload(
            preparedSelfViewDisclosure = PreparedDisclosure(
                digest = bytes32(0x77),
                payload = byteArrayOf(0x01, 0x02)
            )
        )

        val callData = ClairveilEvmPrecompileAbiAdapter().encodeTransfer(payload, byteArrayOf(0x01)).data
        val decoded = ClairveilEvmPrivacyCallDecoder.decode(callData) as ClairveilEvmPrivacyCall.Transfer

        assertEquals(bytes32(0x77), decoded.preparedSelfViewDisclosure.digest)
        assertArrayEquals(byteArrayOf(0x01, 0x02), decoded.preparedSelfViewDisclosure.payload)
    }

    @Test
    fun transferWithAuthorizationWrapsPayloadAndAuthorization() {
        val authorization = authorization()
        val payload = transferPayload()

        val call = ClairveilEvmPrecompileAbiAdapter()
            .encodeTransferWithAuthorization(payload, byteArrayOf(0x01), authorization)
        val decoded = ClairveilEvmPrivacyCallDecoder.decode(call.data) as ClairveilEvmPrivacyCall.Transfer

        assertArrayEquals(ClairveilEvmPrecompileAbi.transferWithAuthorizationSelector, call.data.copyOfRange(0, 4))
        assertEquals(bytes32(0x21), decoded.root)
        assertEquals(authorization.effectiveSender.lowercase(), decoded.authorization?.effectiveSender)
        assertEquals(authorization.executor.lowercase(), decoded.authorization?.executor)
        assertEquals(authorization.nonce, decoded.authorization?.nonce)
        assertEquals(authorization.deadline, decoded.authorization?.deadline)
        assertEquals(authorization.authorizationKind, decoded.authorization?.authorizationKind)
        assertArrayEquals(authorization.signature, decoded.authorization?.signature)
    }

    @Test
    fun directBatchTransferRoundTripsEveryTransferItem() {
        val batchId = bytes32(0x09)
        val request = EvmBatchTransferRequest(transferPayload(), byteArrayOf(0x01, 0x02))

        val call = ClairveilEvmPrecompileAbiAdapter().encodeDirectBatchTransfer(
            batchId = batchId,
            requests = listOf(request, request)
        )
        val decoded = ClairveilEvmPrivacyCallDecoder.decode(call.data) as ClairveilEvmPrivacyCall.BatchTransfer

        assertArrayEquals(ClairveilEvmPrecompileAbi.batchTransferSelector, call.data.copyOfRange(0, 4))
        assertEquals(batchId, decoded.batchId)
        assertEquals(2, decoded.transfers.size)
        assertEquals(request.payload.root, decoded.transfers[0].root)
        assertEquals(request.payload.inputs.map { it.nullifier }, decoded.transfers[1].nullifiers)
        assertEquals(request.payload.outputs.map { it.commitment }, decoded.transfers[1].commitments)
        assertNull(decoded.transfers[0].authorization)
    }

    @Test
    fun authorizedDirectBatchTransferRoundTripsAuthorizationPerItem() {
        val batchId = bytes32(0x0a)
        val authorization = authorization()
        val request = EvmAuthorizedBatchTransferRequest(
            request = EvmBatchTransferRequest(transferPayload(), byteArrayOf(0x03)),
            authorization = authorization
        )

        val call = ClairveilEvmPrecompileAbiAdapter().encodeDirectBatchTransferWithAuthorization(
            batchId = batchId,
            requests = listOf(request)
        )
        val decoded = ClairveilEvmPrivacyCallDecoder.decode(call.data) as ClairveilEvmPrivacyCall.BatchTransfer

        assertArrayEquals(
            ClairveilEvmPrecompileAbi.batchTransferWithAuthorizationSelector,
            call.data.copyOfRange(0, 4)
        )
        assertEquals(batchId, decoded.batchId)
        assertEquals(authorization.effectiveSender.lowercase(), decoded.transfers.single().authorization?.effectiveSender)
        assertEquals(authorization.executor.lowercase(), decoded.transfers.single().authorization?.executor)
        assertEquals(authorization.nonce, decoded.transfers.single().authorization?.nonce)
        assertArrayEquals(authorization.signature, decoded.transfers.single().authorization?.signature)
    }

    @Test
    fun singleProofBatchTransferWithAuthorizationRoundTripsCanonicalPayload() {
        val payload = batchTransferPayload()
        val proof = PreparedBatchTransferProof(
            requestPayloadHash = payload.payloadHash,
            proofBytes = canonicalDepositProofBytes(),
            circuitSetId = ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID,
            artifactChecksum = "sha256:test"
        )
        val authorization = authorization()

        val call = ClairveilEvmPrecompileAbiAdapter().encodeBatchTransferWithAuthorization(
            payload = payload,
            proof = proof,
            authorization = authorization
        )
        val decoded = ClairveilEvmPrivacyCallDecoder.decode(call.data) as ClairveilEvmPrivacyCall.SingleProofBatchTransfer

        assertArrayEquals(
            ClairveilEvmPrecompileAbi.singleProofBatchTransferWithAuthorizationSelector,
            call.data.copyOfRange(0, 4)
        )
        assertEquals(payload.root, decoded.root)
        assertEquals(payload.inputs.map { it.nullifier }, decoded.nullifiers)
        assertEquals(payload.messageOutputs.map { it.commitment }, decoded.outputs.map { it.commitment })
        assertEquals(payload.auditKeyId, decoded.auditKeyId)
        assertEquals(payload.auditKeyEpoch, decoded.auditKeyEpoch)
        assertEquals(authorization.nonce, decoded.authorization?.nonce)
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
            expiresAtUnix = 1234
        )

        val call = ClairveilEvmPrecompileAbiAdapter().encodeWithdraw(payload, byteArrayOf(0x01))
        assertEquals("0", call.valueWei)
        assertArrayEquals(ClairveilEvmPrecompileAbi.withdrawSelector, call.data.copyOfRange(0, 4))

        val tupleBase = 4 + EvmAbi.WORD_SIZE
        assertEquals(32, readWordInt(call.data, 4))
        assertEquals(224, readWordInt(call.data, tupleBase))
        assertEquals(1234, readWordInt(call.data, tupleBase + EvmAbi.WORD_SIZE * 6))

        val addressWord = call.data.copyOfRange(
            tupleBase + EvmAbi.WORD_SIZE * 4,
            tupleBase + EvmAbi.WORD_SIZE * 5
        )
        assertArrayEquals(ByteArray(12) + Hex.decode(recipient), addressWord)

        assertEquals("7utest", EvmAbi.stringComponent(call.data, tupleBase, 3))
        assertEquals("test-chain", EvmAbi.stringComponent(call.data, tupleBase, 5))
    }

    @Test
    fun withdrawAdapterUsesCurrentWithdrawAbiWithoutOutputPlaceholders() {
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
        val decoded = ClairveilEvmPrivacyCallDecoder.decode(call.data) as ClairveilEvmPrivacyCall.Withdraw

        assertArrayEquals(ClairveilEvmPrecompileAbi.withdrawSelector, call.data.copyOfRange(0, 4))
        assertEquals(bytes32(0x22), decoded.root)
        assertEquals(bytes32(0x32), decoded.nullifier)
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
        val amountBase = tupleBase + readWordInt(call.data, tupleBase + EvmAbi.WORD_SIZE * 3)
        val addressWord = call.data.copyOfRange(
            tupleBase + EvmAbi.WORD_SIZE * 4,
            tupleBase + EvmAbi.WORD_SIZE * 5
        )

        assertEquals(3, readWordInt(call.data, proofBase))
        assertArrayEquals(byteArrayOf(1, 2, 3), call.data.copyOfRange(proofBase + EvmAbi.WORD_SIZE, proofBase + EvmAbi.WORD_SIZE + 3))
        assertEquals(6, readWordInt(call.data, amountBase))
        assertEquals("7utest", call.data.copyOfRange(amountBase + EvmAbi.WORD_SIZE, amountBase + EvmAbi.WORD_SIZE + 6).decodeToString())
        assertArrayEquals(ByteArray(12) + Hex.decode("0x1000000000000000000000000000000000000102"), addressWord)
        assertEquals("test-chain", EvmAbi.stringComponent(call.data, tupleBase, 5))
        assertEquals(1234, readWordInt(call.data, tupleBase + EvmAbi.WORD_SIZE * 6))
    }

    @Test
    fun preparedWithdrawWithAuthorizationWrapsPayloadAndAuthorization() {
        val authorization = authorization()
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

        val call = ClairveilEvmPrecompileAbiAdapter()
            .encodePreparedWithdrawWithAuthorization(payload, authorization)
        val decoded = ClairveilEvmPrivacyCallDecoder.decode(call.data) as ClairveilEvmPrivacyCall.Withdraw

        assertArrayEquals(ClairveilEvmPrecompileAbi.withdrawWithAuthorizationSelector, call.data.copyOfRange(0, 4))
        assertEquals(Bytes32.from(ByteArray(Bytes32.SIZE) { 0x22 }), decoded.root)
        assertEquals(Bytes32.from(ByteArray(Bytes32.SIZE) { 0x32 }), decoded.nullifier)
        assertEquals(authorization.effectiveSender.lowercase(), decoded.authorization?.effectiveSender)
        assertEquals(authorization.executor.lowercase(), decoded.authorization?.executor)
        assertEquals(authorization.nonce, decoded.authorization?.nonce)
        assertEquals(authorization.deadline, decoded.authorization?.deadline)
        assertEquals(authorization.authorizationKind, decoded.authorization?.authorizationKind)
        assertArrayEquals(authorization.signature, decoded.authorization?.signature)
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
                    "0x${Hex.encode(ByteArray(12) + Hex.decode("0x1000000000000000000000000000000000000101"))}",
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
    fun receiptVerifierBindsSingleProofAndDirectBatchEvents() {
        val callerTopic = Hex.encode(ByteArray(12) + Hex.decode("0x1000000000000000000000000000000000000101"))
        val root = bytes32(0x22)
        val requestHash = bytes32(0x32)
        val batchId = bytes32(0x42)
        val singleData = word(EvmAbi.WORD_SIZE * 3) + word(1) + word(2) + dynamicBytes(root.toByteArray())
        val directData = word(0) + requestHash.toByteArray() + word(EvmAbi.WORD_SIZE * 3) +
            dynamicBytes(root.toByteArray())
        val receipt = """
            {
              "transactionHash": "0xabc",
              "status": "0x1",
              "logs": [
                {
                  "address": "${ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS}",
                  "topics": [
                    "0x${ClairveilEvmPrecompileAbi.singleProofBatchTransferEventTopicHex}",
                    "0x$callerTopic",
                    "0x$callerTopic",
                    "0x${requestHash.toHex()}"
                  ],
                  "data": "0x${Hex.encode(singleData)}",
                  "logIndex": "0x0"
                },
                {
                  "address": "${ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS}",
                  "topics": [
                    "0x${ClairveilEvmPrecompileAbi.batchTransferItemEventTopicHex}",
                    "0x$callerTopic",
                    "0x$callerTopic",
                    "0x${batchId.toHex()}"
                  ],
                  "data": "0x${Hex.encode(directData)}",
                  "logIndex": "0x1"
                }
              ]
            }
        """.trimIndent()
        val tx = io.clairveil.core.TxResult(txHash = "0xabc", rawResponse = receipt)

        ClairveilEvmReceiptVerifier.requireSingleProofBatchTransfer(
            tx = tx,
            precompileAddress = ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS,
            expectedRoot = root,
            expectedInputCount = 1,
            expectedOutputCount = 2
        )
        ClairveilEvmReceiptVerifier.requireDirectBatchTransfer(
            tx = tx,
            precompileAddress = ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS,
            expectedBatchId = batchId,
            expectedRoots = listOf(root)
        )
    }

    @Test
    fun eventDecoderHandlesPrivacyDeposit() {
        val caller = "0x1000000000000000000000000000000000000101"
        val decoded = ClairveilEvmPrivacyEventDecoder.decode(
            EvmLogEntry(
                topics = listOf(
                    ClairveilEvmPrecompileAbi.depositEventTopic,
                    ByteArray(12) + Hex.decode(caller),
                    ByteArray(12) + Hex.decode(caller)
                ),
                data = encodeStringAndBytes("7utest", byteArrayOf(0x01, 0x02, 0x03))
            )
        )

        val deposit = decoded as ClairveilEvmPrivacyEvent.Deposit
        assertEquals(caller, deposit.caller)
        assertEquals(caller, deposit.operator)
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

    private fun batchTransferPayload(): io.clairveil.core.PreparedBatchTransferPayload {
        val core = ClairveilCore()
        val material = core.derivePrivacyMaterial(
            RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { it.toByte() }),
            context = "test-chain"
        )
        val note = core.createNote(AssetId("utest"), BaseUnits.of(7), material.shieldedAddress)
        val spendable = SpendableNote(
            note = note,
            commitment = core.noteCommitment(note),
            merklePath = MerklePath(
                root = bytes32(0x21),
                siblings = List(32) { bytes32(0x30 + it) },
                leafIndex = 0,
                pathHelper = List(32) { 0 }
            ),
            nullifier = core.nullifier(note, material)
        )
        return core.buildBatchTransferPayload(
            plan = core.planBatchTransfer(
                spendableNotes = listOf(spendable),
                payments = listOf(
                    BatchTransferPayment(material.shieldedAddress, AssetId("utest"), BaseUnits.of(7))
                ),
                material = material
            ),
            material = material,
            creator = "test1qypqxpq9qcrsszg2pvxq6rs0zqg3yyc5ra3m8u",
            chainId = "test-chain",
            expiresAtUnix = 4_102_448_400L,
            auditKeyId = "audit-key.test",
            auditKeyEpoch = 1,
            auditDisclosureTargetPubKey = material.disclosurePublicKey!!.compressed.toByteArray()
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

    private fun authorization(): EvmPrivacyActionAuthorization =
        EvmPrivacyActionAuthorization(
            effectiveSender = "0x1000000000000000000000000000000000000101",
            executor = "0x1000000000000000000000000000000000000202",
            nonce = BigInteger.valueOf(9),
            deadline = 123456L,
            authorizationKind = 1,
            signature = ByteArray(65) { (it + 1).toByte() }
        )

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
