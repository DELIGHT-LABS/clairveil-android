package io.clairveil.cosmos.transaction

import io.clairveil.cosmos.signing.CosmosSignRequest
import io.clairveil.cosmos.signing.CosmosSignedTx
import io.clairveil.cosmos.transaction.v2.CosmosV2MessageCodec
import io.clairveil.cosmos.transaction.CosmosProto as Proto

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

    private fun encodeClairveilMsg(message: CosmosClairveilMsg): ByteArray = when (message) {
        is CosmosClairveilMsg.AuditV2 -> CosmosV2MessageCodec.encode(message)
    }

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

    private companion object {
        const val COSMOS_SECP256K1_PUBKEY_TYPE_URL = "/cosmos.crypto.secp256k1.PubKey"
        const val SIGN_MODE_DIRECT = 1
    }
}
