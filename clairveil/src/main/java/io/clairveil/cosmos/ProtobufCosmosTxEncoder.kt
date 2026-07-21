package io.clairveil.cosmos

import java.io.ByteArrayOutputStream

public class ProtobufCosmosTxEncoder : CosmosTxEncoder {
    override fun buildSignRequest(
        unsignedTx: CosmosUnsignedTx,
        publicKey: ByteArray,
        chainId: String
    ): CosmosSignRequest {
        val bodyBytes = encodeTxBody(unsignedTx.messages, unsignedTx.memo)
        val authInfoBytes =
            encodeAuthInfo(
                publicKey = publicKey,
                sequence = unsignedTx.accountInfo.sequence,
                feeAmount = unsignedTx.feeAmount,
                gasLimit = unsignedTx.gasLimit
            )
        val signDocBytes =
            Proto.message(
                Proto.bytes(1, bodyBytes),
                Proto.bytes(2, authInfoBytes),
                Proto.string(3, chainId),
                Proto.uint64(4, unsignedTx.accountInfo.accountNumber)
            )
        return CosmosSignRequest(
            signDocBytes = signDocBytes,
            unsignedTx = unsignedTx,
            bodyBytes = bodyBytes,
            authInfoBytes = authInfoBytes
        )
    }

    override fun buildSignedTx(signRequest: CosmosSignRequest, signature: ByteArray): CosmosSignedTx {
        val txRaw =
            Proto.message(
                Proto.bytes(1, signRequest.bodyBytes),
                Proto.bytes(2, signRequest.authInfoBytes),
                Proto.bytes(3, signature)
            )
        return CosmosSignedTx(txRawBytes = txRaw)
    }

    private fun encodeTxBody(
        messages: List<CosmosClairveilMsg>,
        memo: String
    ): ByteArray =
        Proto.message(
            messages.map { Proto.bytes(1, encodeAny(it.typeUrl, encodeClairveilMsg(it))) } +
                listOf(Proto.string(2, memo).takeIf { memo.isNotEmpty() })
        )

    private fun encodeClairveilMsg(message: CosmosClairveilMsg): ByteArray =
        when (message) {
            is CosmosClairveilMsg.Deposit ->
                Proto.message(
                    listOfNotNull(
                        Proto.string(1, message.creator),
                        Proto.string(2, message.amount),
                        Proto.bytes(3, message.noteCommitment.toByteArray()),
                        Proto.bytes(4, message.encryptedNote.toByteArray()),
                        Proto.bytesOrNull(5, message.proofBytes)
                    )
                )

            is CosmosClairveilMsg.Transfer ->
                Proto.message(
                    listOfNotNull(
                        Proto.string(1, message.creator),
                        Proto.bytes(2, message.proofBytes),
                        Proto.bytes(3, message.payload.root.toByteArray())
                    ) +
                        message.payload.inputs.map { Proto.bytes(4, it.nullifier.toByteArray()) } +
                        message.payload.outputs.map { Proto.bytes(5, it.commitment.toByteArray()) } +
                        message.payload.outputs.map { Proto.bytes(6, it.encryptedNote.toByteArray()) } +
                        listOfNotNull(
                            Proto.uint32(7, message.payload.userPrivacyPolicy),
                            message.payload.preparedUserDisclosure.digest?.let { Proto.bytes(8, it.toByteArray()) },
                            Proto.uint32(9, message.payload.userDisclosureMode),
                            Proto.bytesOrNull(10, message.payload.preparedUserDisclosure.targetPubKey),
                            Proto.bytesOrNull(11, message.payload.preparedUserDisclosure.payload),
                            message.payload.preparedAuditDisclosure.digest?.let { Proto.bytes(12, it.toByteArray()) },
                            Proto.bytesOrNull(13, message.payload.preparedAuditDisclosure.targetPubKey),
                            Proto.bytesOrNull(14, message.payload.preparedAuditDisclosure.payload),
                            message.payload.preparedSelfViewDisclosure.digest?.let { Proto.bytes(15, it.toByteArray()) },
                            Proto.bytesOrNull(16, message.payload.preparedSelfViewDisclosure.payload)
                        ) +
                        message.payload.viewTags.map { Proto.bytes(17, it) } +
                        listOfNotNull(Proto.int64(18, message.payload.expiresAtUnix))
                )

            is CosmosClairveilMsg.BatchTransfer ->
                Proto.message(
                    listOfNotNull(
                        Proto.string(1, message.creator),
                        Proto.bytes(2, message.proof.proofBytes),
                        Proto.bytes(3, message.payload.root.toByteArray())
                    ) +
                        message.payload.inputs.map { Proto.bytes(4, it.nullifier.toByteArray()) } +
                        message.payload.messageOutputs.map { Proto.bytes(5, encodeBatchTransferOutput(it)) } +
                        listOfNotNull(
                            Proto.string(6, message.payload.auditKeyId),
                            Proto.uint64(7, message.payload.auditKeyEpoch),
                            Proto.bytes(8, message.payload.auditDisclosureTargetPubKey),
                            Proto.int64(9, message.payload.expiresAtUnix)
                        )
                )

            is CosmosClairveilMsg.Withdraw ->
                Proto.message(
                    Proto.string(1, message.creator),
                    Proto.bytes(2, message.proofBytes),
                    Proto.bytes(3, message.payload.root.toByteArray()),
                    Proto.bytes(4, message.nullifier.toByteArray()),
                    Proto.string(7, message.amount),
                    Proto.string(8, message.recipient),
                    Proto.string(9, message.chainId),
                    Proto.int64(10, message.expiresAtUnix)
                )

            is CosmosClairveilMsg.PreparedWithdraw ->
                Proto.message(
                    Proto.string(1, message.creator),
                    Proto.bytes(2, message.payload.proofBytes()),
                    Proto.bytes(3, message.payload.root().toByteArray()),
                    Proto.bytes(4, message.payload.nullifier().toByteArray()),
                    Proto.string(7, message.payload.amount),
                    Proto.string(8, message.payload.recipient),
                    Proto.string(9, message.payload.chainId),
                    Proto.int64(10, message.payload.expiresAtUnix)
                )
        }

    private fun encodeBatchTransferOutput(output: io.clairveil.core.BatchTransferMessageOutput): ByteArray =
        Proto.message(
            listOfNotNull(
                Proto.bytes(1, output.commitment.toByteArray()),
                Proto.bytes(2, output.cipherText),
                Proto.bytes(3, output.viewTag),
                Proto.uint32(4, output.userPrivacyPolicy),
                Proto.uint32(5, output.userDisclosureMode),
                Proto.bytesOrNull(6, output.userDisclosureDigest),
                Proto.bytesOrNull(7, output.userDisclosureTargetPubKey),
                Proto.bytesOrNull(8, output.userDisclosurePayload),
                Proto.bytes(9, output.fullDisclosureDigest),
                Proto.bytes(10, output.auditDisclosurePayload),
                Proto.bytesOrNull(11, output.selfViewDisclosurePayload)
            )
        )

    private fun encodeAuthInfo(
        publicKey: ByteArray,
        sequence: Long,
        feeAmount: String,
        gasLimit: Long
    ): ByteArray =
        Proto.message(
            Proto.bytes(1, encodeSignerInfo(publicKey, sequence)),
            Proto.bytes(2, encodeFee(feeAmount, gasLimit))
        )

    private fun encodeSignerInfo(
        publicKey: ByteArray,
        sequence: Long
    ): ByteArray =
        Proto.message(
            Proto.bytes(1, encodeAny(COSMOS_SECP256K1_PUBKEY_TYPE_URL, encodeSecp256k1PubKey(publicKey))),
            Proto.bytes(2, encodeModeInfoDirect()),
            Proto.uint64(3, sequence)
        )

    private fun encodeSecp256k1PubKey(publicKey: ByteArray): ByteArray =
        Proto.message(Proto.bytes(1, publicKey))

    private fun encodeModeInfoDirect(): ByteArray =
        Proto.message(
            Proto.bytes(
                1,
                Proto.message(Proto.uint32(1, SIGN_MODE_DIRECT))
            )
        )

    private fun encodeFee(
        feeAmount: String,
        gasLimit: Long
    ): ByteArray {
        val feeCoin = parseCosmosCoin(feeAmount)
        return Proto.message(
            listOfNotNull(
                feeCoin?.let { Proto.bytes(1, encodeCoin(it)) },
                Proto.uint64(2, gasLimit)
            )
        )
    }

    private fun encodeCoin(coin: CosmosCoin): ByteArray =
        Proto.message(
            Proto.string(1, coin.denom),
            Proto.string(2, coin.amount)
        )

    private fun encodeAny(typeUrl: String, value: ByteArray): ByteArray =
        Proto.message(
            Proto.string(1, typeUrl),
            Proto.bytes(2, value)
        )

    private fun parseCosmosCoin(value: String): CosmosCoin? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        val split = trimmed.indexOfFirst { !it.isDigit() }
        require(split > 0 && split < trimmed.length) { "Invalid Cosmos coin amount: $value" }
        val amount = trimmed.substring(0, split)
        val denom = trimmed.substring(split)
        if (amount == "0") return null
        return CosmosCoin(amount = amount, denom = denom)
    }

    private data class CosmosCoin(
        val amount: String,
        val denom: String
    )

    private object Proto {
        fun message(vararg fields: ByteArray?): ByteArray = message(fields.asList())

        fun message(fields: List<ByteArray?>): ByteArray {
            val out = ByteArrayOutputStream()
            fields.filterNotNull().forEach(out::writeBytes)
            return out.toByteArray()
        }

        fun string(fieldNumber: Int, value: String): ByteArray? =
            if (value.isEmpty()) null else bytes(fieldNumber, value.encodeToByteArray())

        fun bytes(fieldNumber: Int, value: ByteArray): ByteArray =
            ByteArrayOutputStream().apply {
                writeVarint(tag(fieldNumber, WIRE_LENGTH_DELIMITED))
                writeVarint(value.size.toLong())
                writeBytes(value)
            }.toByteArray()

        fun bytesOrNull(fieldNumber: Int, value: ByteArray): ByteArray? =
            if (value.isEmpty()) null else bytes(fieldNumber, value)

        fun uint32(fieldNumber: Int, value: Int): ByteArray? =
            if (value == 0) null else uint64(fieldNumber, value.toLong())

        fun uint64(fieldNumber: Int, value: Long): ByteArray? =
            if (value == 0L) {
                null
            } else {
                ByteArrayOutputStream().apply {
                    writeVarint(tag(fieldNumber, WIRE_VARINT))
                    writeVarint(value)
                }.toByteArray()
            }

        fun int64(fieldNumber: Int, value: Long): ByteArray? = uint64(fieldNumber, value)

        private fun tag(
            fieldNumber: Int,
            wireType: Int
        ): Long = ((fieldNumber shl 3) or wireType).toLong()

        private fun ByteArrayOutputStream.writeVarint(value: Long) {
            var current = value
            while (true) {
                if ((current and 0x7f.inv().toLong()) == 0L) {
                    write(current.toInt())
                    return
                }
                write(((current and 0x7f) or 0x80).toInt())
                current = current ushr 7
            }
        }

        private const val WIRE_VARINT = 0
        private const val WIRE_LENGTH_DELIMITED = 2
    }

    private companion object {
        const val COSMOS_SECP256K1_PUBKEY_TYPE_URL = "/cosmos.crypto.secp256k1.PubKey"
        const val SIGN_MODE_DIRECT = 1
    }
}
