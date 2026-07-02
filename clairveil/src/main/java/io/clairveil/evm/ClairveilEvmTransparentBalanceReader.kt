package io.clairveil.evm

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import org.json.JSONObject
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val BANK_BALANCE_TIMEOUT_MS = 10_000

public data class ClairveilEvmTransparentBalance(
    public val amount: BigInteger?,
    public val source: String,
    public val error: String? = null
)

public object ClairveilEvmTransparentBalanceSource {
    public const val EVM_RPC: String = "evm_rpc"
    public const val COSMOS_BANK: String = "cosmos_bank"
    public const val UNAVAILABLE: String = "unavailable"
}

public interface ClairveilEvmTransparentBalanceReader {
    public suspend fun read(account: ClairveilEvmAccount): ClairveilEvmTransparentBalance
    public suspend fun readEvmSpendable(account: ClairveilEvmAccount): ClairveilEvmTransparentBalance = read(account)
}

public class DefaultClairveilEvmTransparentBalanceReader(
    private val config: ClairveilEvmConfig,
    private val rpc: EvmRpcClient
) : ClairveilEvmTransparentBalanceReader {
    override suspend fun read(account: ClairveilEvmAccount): ClairveilEvmTransparentBalance {
        val evm = readEvmSpendable(account)
        evm.amount?.let {
            return evm
        }
        val bank = runCatching { readBankBalance(account.accountAddress) }
        bank.getOrNull()?.let { amount ->
            return ClairveilEvmTransparentBalance(amount = amount, source = ClairveilEvmTransparentBalanceSource.COSMOS_BANK)
        }
        return ClairveilEvmTransparentBalance(
            amount = null,
            source = ClairveilEvmTransparentBalanceSource.UNAVAILABLE,
            error = listOfNotNull(
                evm.error?.let { "evm=$it" },
                bank.exceptionOrNull()?.message?.let { "bank=$it" }
            ).joinToString("; ").ifBlank { null }
        )
    }

    override suspend fun readEvmSpendable(account: ClairveilEvmAccount): ClairveilEvmTransparentBalance =
        runCatching { rpc.getBalanceWei(account.transparentAddress) }
            .fold(
                onSuccess = { amount ->
                    ClairveilEvmTransparentBalance(amount = amount, source = ClairveilEvmTransparentBalanceSource.EVM_RPC)
                },
                onFailure = { error ->
                    ClairveilEvmTransparentBalance(
                        amount = null,
                        source = ClairveilEvmTransparentBalanceSource.UNAVAILABLE,
                        error = error.message ?: error::class.java.simpleName
                    )
                }
            )

    private fun readBankBalance(address: String): BigInteger {
        val url = buildString {
            append(config.restEndpoint.trimEnd('/'))
            append("/cosmos/bank/v1beta1/balances/")
            append(urlEncode(address))
            append("/by_denom?denom=")
            append(urlEncode(config.denom))
        }
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = BANK_BALANCE_TIMEOUT_MS
            readTimeout = BANK_BALANCE_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = connection.responseCode
            val text = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            if (code !in 200..299) {
                throw ClairveilException(
                    ClairveilErrorCode.NETWORK_ERROR,
                    "Bank balance request failed with HTTP $code: ${text.take(240)}"
                )
            }
            val json = JSONObject(text)
            val balance = json.optJSONObject("balance") ?: json
            val denom = balance.optString("denom", config.denom)
            if (denom != config.denom) {
                throw ClairveilException(
                    ClairveilErrorCode.MALFORMED_RESPONSE,
                    "Bank balance denom mismatch: expected ${config.denom}, got $denom"
                )
            }
            BigInteger(balance.optString("amount", "0").ifBlank { "0" })
        } catch (error: ClairveilException) {
            throw error
        } catch (error: Exception) {
            throw ClairveilException(
                ClairveilErrorCode.NETWORK_ERROR,
                "Bank balance request failed: ${error.message ?: error::class.java.simpleName}",
                error
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
