package io.clairveil.evm

import io.clairveil.core.Bech32
import io.clairveil.core.Hex
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.WithdrawPayload

public object ClairveilEvmAddressCodec {
    public fun evmAddressBytes(address: String): ByteArray =
        Hex.decode(address).asEvmAddressBytes("EVM address")

    public fun withdrawRecipientBytes(payload: WithdrawPayload): ByteArray {
        payload.recipientBytes.takeIf { it.isNotEmpty() }?.let {
            return it.asEvmAddressBytes("recipientBytes")
        }
        return if (payload.transparentRecipient.startsWith("0x", ignoreCase = true)) {
            Hex.decode(payload.transparentRecipient).asEvmAddressBytes("transparentRecipient")
        } else {
            Bech32.decode(payload.transparentRecipient).second.asEvmAddressBytes("transparentRecipient")
        }
    }

    public fun withdrawRecipientHex(payload: WithdrawPayload): String =
        "0x" + Hex.encode(withdrawRecipientBytes(payload))

    public fun withdrawRecipientBytes(payload: PreparedWithdrawPayload): ByteArray =
        payload.recipientBytes().asEvmAddressBytes("preparedWithdraw.recipient")

    public fun withdrawRecipientHex(payload: PreparedWithdrawPayload): String =
        "0x" + Hex.encode(withdrawRecipientBytes(payload))
}
