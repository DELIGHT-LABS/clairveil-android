package io.clairveil.cosmos

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.BatchTransferPayment
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilNote
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.EncryptedNote
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.PreparedBatchTransferProof
import io.clairveil.core.PreparedDisclosure
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.PrivacyMaterial
import io.clairveil.core.RootSeed
import io.clairveil.core.ShieldedAddressCodec
import io.clairveil.core.SpendableNote
import io.clairveil.core.TransferDisclosurePolicy
import io.clairveil.core.TransferInput
import io.clairveil.core.TransferOutput
import io.clairveil.core.TransferPayload
import io.clairveil.core.UserDisclosureMode
import io.clairveil.core.WithdrawPayload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ProtobufCosmosTxEncoderTest {
    @Test
    fun encodesMsgDepositFieldsOneThroughFive() {
        val proofBytes = byteArrayOf(0x01, 0x02, 0x03)
        val deposit = CosmosClairveilMsg.Deposit(
            creator = SIGNER_ADDRESS,
            amount = "7uclair",
            noteCommitment = bytes32(0x11),
            encryptedNote = encryptedNote(0x21),
            proofBytes = proofBytes
        )

        val encoded = encodeSingleMessage(deposit)

        assertEquals("/clairveil.privacy.v1.MsgDeposit", encoded.typeUrl)
        assertEquals(listOf(1, 2, 3, 4, 5), encoded.fields.map { it.number })
        assertEquals(SIGNER_ADDRESS, encoded.fields.stringField(1))
        assertEquals("7uclair", encoded.fields.stringField(2))
        assertArrayEquals(deposit.noteCommitment.toByteArray(), encoded.fields.bytesField(3))
        assertArrayEquals(deposit.encryptedNote.toByteArray(), encoded.fields.bytesField(4))
        assertArrayEquals(proofBytes, encoded.fields.bytesField(5))
    }

    @Test
    fun encodesMsgTransferFieldsOneThroughSeventeen() {
        val payload = transferPayload()
        val transfer = CosmosClairveilMsg.Transfer(
            creator = SIGNER_ADDRESS,
            payload = payload,
            payloadHash = bytes32(0xf1),
            proofBytes = byteArrayOf(0x55, 0x66, 0x77)
        )

        val encoded = encodeSingleMessage(transfer)

        assertEquals("/clairveil.privacy.v1.MsgTransfer", encoded.typeUrl)
        assertEquals(
            listOf(1, 2, 3, 4, 4, 5, 5, 6, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 17, 18),
            encoded.fields.map { it.number }
        )
        assertEquals(SIGNER_ADDRESS, encoded.fields.stringField(1))
        assertArrayEquals(transfer.proofBytes, encoded.fields.bytesField(2))
        assertArrayEquals(payload.root.toByteArray(), encoded.fields.bytesField(3))
        assertArrayEquals(payload.inputs[0].nullifier.toByteArray(), encoded.fields.bytesField(4, 0))
        assertArrayEquals(payload.inputs[1].nullifier.toByteArray(), encoded.fields.bytesField(4, 1))
        assertArrayEquals(payload.outputs[0].commitment.toByteArray(), encoded.fields.bytesField(5, 0))
        assertArrayEquals(payload.outputs[1].commitment.toByteArray(), encoded.fields.bytesField(5, 1))
        assertArrayEquals(payload.outputs[0].encryptedNote.toByteArray(), encoded.fields.bytesField(6, 0))
        assertArrayEquals(payload.outputs[1].encryptedNote.toByteArray(), encoded.fields.bytesField(6, 1))
        assertEquals(payload.userPrivacyPolicy.toLong(), encoded.fields.varintField(7))
        assertArrayEquals(payload.preparedUserDisclosure.digest!!.toByteArray(), encoded.fields.bytesField(8))
        assertEquals(payload.userDisclosureMode.toLong(), encoded.fields.varintField(9))
        assertArrayEquals(payload.preparedUserDisclosure.targetPubKey, encoded.fields.bytesField(10))
        assertArrayEquals(payload.preparedUserDisclosure.payload, encoded.fields.bytesField(11))
        assertArrayEquals(payload.preparedAuditDisclosure.digest!!.toByteArray(), encoded.fields.bytesField(12))
        assertArrayEquals(payload.preparedAuditDisclosure.targetPubKey, encoded.fields.bytesField(13))
        assertArrayEquals(payload.preparedAuditDisclosure.payload, encoded.fields.bytesField(14))
        assertArrayEquals(payload.preparedSelfViewDisclosure.digest!!.toByteArray(), encoded.fields.bytesField(15))
        assertArrayEquals(payload.preparedSelfViewDisclosure.payload, encoded.fields.bytesField(16))
        assertArrayEquals(payload.viewTags[0], encoded.fields.bytesField(17, 0))
        assertArrayEquals(payload.viewTags[1], encoded.fields.bytesField(17, 1))
        assertEquals(payload.expiresAtUnix, encoded.fields.varintField(18))
    }

    @Test
    fun encodesMsgWithdrawWithoutReservedFieldsFiveAndSix() {
        val payload = withdrawPayload()
        val withdraw = CosmosClairveilMsg.Withdraw(
            creator = SIGNER_ADDRESS,
            payload = payload,
            amount = "10uclair",
            recipient = payload.transparentRecipient,
            chainId = payload.chainId,
            expiresAtUnix = payload.expiresAtUnix,
            payloadHash = bytes32(0xf2),
            nullifier = payload.input.nullifier,
            proofBytes = byteArrayOf(0x01, 0x02, 0x03)
        )

        val encoded = encodeSingleMessage(withdraw)

        assertEquals("/clairveil.privacy.v1.MsgWithdraw", encoded.typeUrl)
        assertEquals(listOf(1, 2, 3, 4, 7, 8, 9, 10), encoded.fields.map { it.number })
        assertEquals(SIGNER_ADDRESS, encoded.fields.stringField(1))
        assertArrayEquals(withdraw.proofBytes, encoded.fields.bytesField(2))
        assertArrayEquals(payload.root.toByteArray(), encoded.fields.bytesField(3))
        assertArrayEquals(payload.input.nullifier.toByteArray(), encoded.fields.bytesField(4))
        assertEquals("10uclair", encoded.fields.stringField(7))
        assertEquals(payload.transparentRecipient, encoded.fields.stringField(8))
        assertEquals(payload.chainId, encoded.fields.stringField(9))
        assertEquals(payload.expiresAtUnix, encoded.fields.varintField(10))
        assertFalse(encoded.fields.any { it.number == 5 })
        assertFalse(encoded.fields.any { it.number == 6 })
        assertEquals(WITHDRAW_MSG_GOLDEN_HEX, Hex.encode(encoded.valueBytes))
    }

    @Test
    fun encodesMsgBatchTransferEffectFields() {
        val payload = batchTransferPayload()
        val proof = PreparedBatchTransferProof(
            requestPayloadHash = payload.payloadHash,
            proofBytes = ByteArray(164) { 0xa5.toByte() }
        )
        val batchTransfer = CosmosClairveilMsg.BatchTransfer(
            creator = RELAYER_ADDRESS,
            payload = payload,
            proof = proof
        )

        val encoded = encodeSingleMessage(batchTransfer)
        val outputFields = decodeProtoFields(encoded.fields.bytesField(5))

        assertEquals("/clairveil.privacy.v1.MsgBatchTransfer", encoded.typeUrl)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9), encoded.fields.map { it.number })
        assertEquals(RELAYER_ADDRESS, encoded.fields.stringField(1))
        assertArrayEquals(proof.proofBytes, encoded.fields.bytesField(2))
        assertArrayEquals(payload.root.toByteArray(), encoded.fields.bytesField(3))
        assertArrayEquals(payload.inputs.single().nullifier.toByteArray(), encoded.fields.bytesField(4))
        assertEquals(payload.auditKeyId, encoded.fields.stringField(6))
        assertEquals(payload.auditKeyEpoch, encoded.fields.varintField(7))
        assertArrayEquals(payload.auditDisclosureTargetPubKey, encoded.fields.bytesField(8))
        assertEquals(payload.expiresAtUnix, encoded.fields.varintField(9))

        assertEquals(listOf(1, 2, 3, 9, 10, 11), outputFields.map { it.number })
        assertArrayEquals(payload.messageOutputs.single().commitment.toByteArray(), outputFields.bytesField(1))
        assertArrayEquals(payload.messageOutputs.single().cipherText, outputFields.bytesField(2))
        assertArrayEquals(payload.messageOutputs.single().viewTag, outputFields.bytesField(3))
        assertArrayEquals(payload.messageOutputs.single().fullDisclosureDigest, outputFields.bytesField(9))
        assertArrayEquals(payload.messageOutputs.single().auditDisclosurePayload, outputFields.bytesField(10))
        assertArrayEquals(payload.messageOutputs.single().selfViewDisclosurePayload, outputFields.bytesField(11))
    }

    @Test
    fun preparedWithdrawKeepsCreatorSeparateFromPayloadRecipient() {
        val prepared = PreparedWithdrawPayload(
            proofHex = "010203",
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = "10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )
        val msg = CosmosClairveilMsg.PreparedWithdraw(
            creator = RELAYER_ADDRESS,
            payload = prepared
        )

        val encoded = encodeSingleMessage(msg)

        assertEquals("/clairveil.privacy.v1.MsgWithdraw", encoded.typeUrl)
        assertEquals(listOf(1, 2, 3, 4, 7, 8, 9, 10), encoded.fields.map { it.number })
        assertEquals(RELAYER_ADDRESS, encoded.fields.stringField(1))
        assertEquals(prepared.recipient, encoded.fields.stringField(8))
        assertNotEquals(encoded.fields.stringField(1), encoded.fields.stringField(8))
        assertFalse(encoded.fields.any { it.number == 5 })
        assertFalse(encoded.fields.any { it.number == 6 })
    }

    private fun encodeSingleMessage(message: CosmosClairveilMsg): EncodedMessage {
        val signRequest = ProtobufCosmosTxEncoder().buildSignRequest(
            unsignedTx = unsignedTx(message),
            publicKey = ByteArray(33) { 0x02 },
            chainId = "clairveil-local-1"
        )
        val txBodyFields = decodeProtoFields(signRequest.bodyBytes)
        val anyBytes = txBodyFields.single { it.number == 1 }.bytesValue
        val anyFields = decodeProtoFields(anyBytes)
        val typeUrl = anyFields.single { it.number == 1 }.bytesValue.decodeToString()
        val valueBytes = anyFields.single { it.number == 2 }.bytesValue
        return EncodedMessage(
            typeUrl = typeUrl,
            valueBytes = valueBytes,
            fields = decodeProtoFields(valueBytes)
        )
    }

    private fun unsignedTx(message: CosmosClairveilMsg): CosmosUnsignedTx = CosmosUnsignedTx(
        signerAddress = SIGNER_ADDRESS,
        accountInfo = CosmosAccountInfo(
            address = SIGNER_ADDRESS,
            accountNumber = 7,
            sequence = 3
        ),
        messages = listOf(message),
        feeAmount = "1uclair",
        gasLimit = 300_000
    )

    private fun transferPayload(): TransferPayload {
        val userDisclosurePayload = """{"version":"v4","plane":"user"}""".encodeToByteArray()
        val auditDisclosurePayload = """{"version":"v4","plane":"audit"}""".encodeToByteArray()
        val selfViewDisclosurePayload = """{"version":"v4","plane":"self-view"}""".encodeToByteArray()
        return TransferPayload(
            root = bytes32(0x21),
            assetId = AssetId("uclair"),
            inputs = listOf(
                TransferInput(
                    assetId = AssetId("uclair"),
                    amount = BaseUnits.of(7),
                    commitment = bytes32(0x11),
                    nullifier = bytes32(0x31),
                    merklePath = MerklePath(root = bytes32(0x21), siblings = emptyList(), leafIndex = 0)
                ),
                TransferInput(
                    assetId = AssetId("uclair"),
                    amount = BaseUnits.of(3),
                    commitment = bytes32(0x12),
                    nullifier = bytes32(0x32),
                    merklePath = MerklePath(root = bytes32(0x21), siblings = emptyList(), leafIndex = 1)
                )
            ),
            outputs = listOf(
                TransferOutput(
                    note = note(7),
                    commitment = bytes32(0x41),
                    encryptedNote = encryptedNote(0x51),
                    viewTag = byteArrayOf(0x01, 0x02)
                ),
                TransferOutput(
                    note = note(3),
                    commitment = bytes32(0x42),
                    encryptedNote = encryptedNote(0x52),
                    viewTag = byteArrayOf(0x03, 0x04)
                )
            ),
            userPrivacyPolicy = TransferDisclosurePolicy.AMOUNT_FROM_TO.wireValue,
            userDisclosureMode = UserDisclosureMode.RECIPIENT_ENCRYPTED.wireValue,
            preparedUserDisclosure = PreparedDisclosure(
                digest = bytes32(0x71),
                targetPubKey = ByteArray(Bytes32.SIZE) { index -> (0x21 + index).toByte() },
                payload = userDisclosurePayload
            ),
            preparedAuditDisclosure = PreparedDisclosure(
                digest = bytes32(0x81),
                targetPubKey = ByteArray(Bytes32.SIZE) { index -> (0x41 + index).toByte() },
                payload = auditDisclosurePayload
            ),
            preparedSelfViewDisclosure = PreparedDisclosure(
                digest = bytes32(0x91),
                payload = selfViewDisclosurePayload
            )
        )
    }

    private fun withdrawPayload(): WithdrawPayload {
        val input = TransferInput(
            assetId = AssetId("uclair"),
            amount = BaseUnits.of(10),
            commitment = bytes32(0x11),
            nullifier = bytes32(0x31),
            merklePath = MerklePath(
                root = bytes32(0x22),
                siblings = emptyList(),
                leafIndex = 0
            )
        )
        return WithdrawPayload(
            root = input.merklePath.root,
            input = input,
            transparentRecipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            assetDenom = "uclair",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )
    }

    private fun batchTransferPayload(): io.clairveil.core.PreparedBatchTransferPayload {
        val core = ClairveilCore()
        val material = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { it.toByte() }))
        return core.buildBatchTransferPayload(
            plan = core.planBatchTransfer(
                spendableNotes = listOf(batchSpendableNote(core, material, 7)),
                payments = listOf(
                    BatchTransferPayment(
                        recipient = material.shieldedAddress,
                        assetId = AssetId("uclair"),
                        amount = BaseUnits.of(7)
                    )
                ),
                material = material
            ),
            material = material,
            creator = RELAYER_ADDRESS,
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L,
            auditKeyId = "audit-key.production-1",
            auditKeyEpoch = 9,
            auditDisclosureTargetPubKey = material.disclosurePublicKey!!.compressed.toByteArray()
        )
    }

    private fun batchSpendableNote(
        core: ClairveilCore,
        material: PrivacyMaterial,
        amount: Long
    ): SpendableNote {
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(amount), material.shieldedAddress)
        return SpendableNote(
            note = note,
            commitment = core.noteCommitment(note),
            merklePath = MerklePath(
                root = bytes32(0x21),
                siblings = List(32) { bytes32(0x31 + it) },
                leafIndex = 0,
                pathHelper = List(32) { 0 }
            ),
            nullifier = core.nullifier(note, material)
        )
    }

    private fun decodeProtoFields(bytes: ByteArray): List<ProtoField> {
        val fields = mutableListOf<ProtoField>()
        var offset = 0
        while (offset < bytes.size) {
            val tag = readVarint(bytes, offset)
            offset = tag.nextOffset
            val fieldNumber = (tag.value ushr 3).toInt()
            val wireType = (tag.value and 0x07).toInt()
            when (wireType) {
                WIRE_VARINT -> {
                    val value = readVarint(bytes, offset)
                    fields += ProtoField(number = fieldNumber, wireType = wireType, varintValue = value.value)
                    offset = value.nextOffset
                }
                WIRE_LENGTH_DELIMITED -> {
                    val length = readVarint(bytes, offset)
                    offset = length.nextOffset
                    val end = offset + length.value.toInt()
                    fields += ProtoField(
                        number = fieldNumber,
                        wireType = wireType,
                        bytesValue = bytes.copyOfRange(offset, end)
                    )
                    offset = end
                }
                else -> error("Unsupported wire type $wireType")
            }
        }
        return fields
    }

    private fun readVarint(bytes: ByteArray, start: Int): Varint {
        var value = 0L
        var shift = 0
        var offset = start
        while (offset < bytes.size) {
            val current = bytes[offset].toInt() and 0xff
            value = value or ((current and 0x7f).toLong() shl shift)
            offset += 1
            if ((current and 0x80) == 0) {
                return Varint(value = value, nextOffset = offset)
            }
            shift += 7
        }
        error("Unexpected end of protobuf varint")
    }

    private fun List<ProtoField>.bytesField(fieldNumber: Int, occurrence: Int = 0): ByteArray =
        filter { it.number == fieldNumber }[occurrence].bytesValue

    private fun List<ProtoField>.stringField(fieldNumber: Int, occurrence: Int = 0): String =
        bytesField(fieldNumber, occurrence).decodeToString()

    private fun List<ProtoField>.varintField(fieldNumber: Int, occurrence: Int = 0): Long =
        filter { it.number == fieldNumber }[occurrence].varintValue

    private fun bytes32(seed: Int): Bytes32 = Bytes32.from(ByteArray(Bytes32.SIZE) { (seed + it).toByte() })

    private fun note(amount: Long): ClairveilNote = ClairveilNote(
        assetId = AssetId("uclair"),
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

    private data class EncodedMessage(
        val typeUrl: String,
        val valueBytes: ByteArray,
        val fields: List<ProtoField>
    )

    private data class ProtoField(
        val number: Int,
        val wireType: Int,
        val bytesValue: ByteArray = ByteArray(0),
        val varintValue: Long = 0L
    )

    private data class Varint(
        val value: Long,
        val nextOffset: Int
    )

    private companion object {
        private const val SIGNER_ADDRESS = "clair1pyysjzgfpyysjzgfpyysjzgfpyysjzgf0j5ga5"
        private const val RELAYER_ADDRESS = "clair1qypqxpq9qcrsszg2pvxq6rs0zqg3yyc5l7lrmx"
        private const val WIRE_VARINT = 0
        private const val WIRE_LENGTH_DELIMITED = 2
        private const val WITHDRAW_MSG_GOLDEN_HEX =
            "0a2c636c61697231707979736a7a6766707979736a7a6766707979736a7a6766707979736a7a6766306a35676135" +
                "12030102031a2022232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f4041" +
                "22203132333435363738393a3b3c3d3e3f404142434445464748494a4b4c4d4e4f50" +
                "3a08313075636c616972422c636c61697231716770717971737a716770717971737a716770717971737a716770717971737a333738753438" +
                "4a11636c6169727665696c2d6c6f63616c2d315090ca99a40f"
    }
}
