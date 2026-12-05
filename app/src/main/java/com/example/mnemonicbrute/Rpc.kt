package com.example.mnemonicbrute

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class AddressState(
    val balanceWei: BigInteger,
    val nonce: Long
)

sealed class BatchRpcResult {
    data class Success(val states: Map<String, AddressState>) : BatchRpcResult()
    data class RateLimited(val retryAfterMs: Long) : BatchRpcResult()
    data class Error(val message: String) : BatchRpcResult()
}

class Rpc(@Volatile var url: String = Config.DEFAULT_RPC_URL) {

    private val client = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 16
        })
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val mediaType = "application/json".toMediaType()

    // Remember per-RPC URL whether JSON-RPC 2.0 batch arrays are supported.
    private val batchSupportByUrl = ConcurrentHashMap<String, Boolean>()

    private suspend fun call(method: String, params: List<Any>): String? =
        withContext(Dispatchers.IO) {
            val currentUrl = url
            val payload = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", 1)
                put("method", method)
                put("params", JSONArray(params))
            }.toString().toRequestBody(mediaType)

            val request = Request.Builder().url(currentUrl).post(payload).build()

            runCatching {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    val body = response.body?.string() ?: return@withContext null
                    val json = JSONObject(body)
                    if (json.has("error") && !json.isNull("error")) return@withContext null
                    if (!json.has("result") || json.isNull("result")) return@withContext null
                    json.optString("result").takeIf {
                        it.isNotBlank() && it.trim().startsWith("0x", ignoreCase = true)
                    }
                }
            }.getOrNull()
        }

    /**
     * Checks balance & nonce for all `addresses` in a single JSON-RPC 2.0 batch HTTP POST
     * when supported by the endpoint, cutting round-trips by 50%–90%.
     * Automatically falls back to concurrent single calls if the RPC rejects batch arrays.
     */
    suspend fun checkAddressesBatch(addresses: List<String>): BatchRpcResult {
        if (addresses.isEmpty()) return BatchRpcResult.Success(emptyMap())
        val currentUrl = url
        val useBatch = batchSupportByUrl[currentUrl] ?: true

        if (useBatch) {
            val batchAttempt = executeBatchPost(currentUrl, addresses)
            if (batchAttempt != null) return batchAttempt
            // Fallback triggered only when endpoint explicitly rejects batch syntax
        }

        return executeParallelFallback(addresses)
    }

    private suspend fun executeBatchPost(
        targetUrl: String,
        addresses: List<String>
    ): BatchRpcResult? = withContext(Dispatchers.IO) {
        val batchArray = JSONArray()
        addresses.forEachIndexed { idx, address ->
            val baseId = idx * 2
            batchArray.put(JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", baseId)
                put("method", "eth_getBalance")
                put("params", JSONArray(listOf(address, "latest")))
            })
            batchArray.put(JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", baseId + 1)
                put("method", "eth_getTransactionCount")
                put("params", JSONArray(listOf(address, "latest")))
            })
        }

        val request = Request.Builder()
            .url(targetUrl)
            .post(batchArray.toString().toRequestBody(mediaType))
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (response.code == 429) {
                    val retryAfterSec = response.header("Retry-After")?.toLongOrNull() ?: 2L
                    return@withContext BatchRpcResult.RateLimited((retryAfterSec * 1000L).coerceIn(1000L, 15000L))
                }
                if (response.code == 400 || response.code == 405 || response.code == 415) {
                    // Some free/proxy nodes reject JSON-RPC batch arrays; fall back cleanly.
                    batchSupportByUrl[targetUrl] = false
                    return@withContext null
                }
                if (!response.isSuccessful) {
                    return@withContext BatchRpcResult.Error("HTTP ${response.code}")
                }

                val body = response.body?.string()?.trim()
                    ?: return@withContext BatchRpcResult.Error("Empty RPC response")

                if (!body.startsWith("[")) {
                    // Single JSON error object (e.g., batching disabled on this RPC)
                    val obj = runCatching { JSONObject(body) }.getOrNull()
                    val errMsg = obj?.optJSONObject("error")?.optString("message").orEmpty()
                    if (isRateLimitMessage(errMsg)) {
                        return@withContext BatchRpcResult.RateLimited(2500L)
                    }
                    batchSupportByUrl[targetUrl] = false
                    return@withContext null
                }

                val arr = JSONArray(body)
                if (arr.length() != addresses.size * 2) {
                    return@withContext BatchRpcResult.Error("Incomplete batch length (${arr.length()})")
                }
                val balances = HashMap<Int, BigInteger>(addresses.size)
                val nonces = HashMap<Int, Long>(addresses.size)

                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i)
                        ?: return@withContext BatchRpcResult.Error("Invalid batch item")
                    if (item.has("error") && !item.isNull("error")) {
                        val err = item.optJSONObject("error")
                        val code = err?.optInt("code") ?: 0
                        val msg = err?.optString("message").orEmpty()
                        if (code == -32005 || code == -32016 || isRateLimitMessage(msg)) {
                            return@withContext BatchRpcResult.RateLimited(2500L)
                        }
                        return@withContext BatchRpcResult.Error(msg.ifBlank { "RPC error $code" })
                    }
                    if (!item.has("id") || item.isNull("id")) {
                        return@withContext BatchRpcResult.Error("Missing RPC id")
                    }
                    val id = item.optInt("id", -1)
                    if (id !in 0 until (addresses.size * 2)) {
                        return@withContext BatchRpcResult.Error("Out-of-range RPC id: $id")
                    }
                    if (!item.has("result") || item.isNull("result")) {
                        return@withContext BatchRpcResult.Error("Missing RPC result")
                    }
                    val resultHex = item.optString("result", "").trim()
                    if (!resultHex.startsWith("0x", ignoreCase = true)) {
                        return@withContext BatchRpcResult.Error("Non-hex RPC result")
                    }
                    val parsed = hexToBigInt(resultHex)
                        ?: return@withContext BatchRpcResult.Error("Malformed hex result")
                    val addrIdx = id / 2
                    if (id % 2 == 0) {
                        balances[addrIdx] = parsed
                    } else {
                        nonces[addrIdx] = parsed.toLong()
                    }
                }

                val out = LinkedHashMap<String, AddressState>(addresses.size)
                addresses.forEachIndexed { idx, address ->
                    val bal = balances[idx]
                    val nonce = nonces[idx]
                    if (bal == null || nonce == null) {
                        return@withContext BatchRpcResult.Error("Incomplete batch response")
                    }
                    out[address] = AddressState(balanceWei = bal, nonce = nonce)
                }

                batchSupportByUrl[targetUrl] = true
                BatchRpcResult.Success(out)
            }
        } catch (e: Exception) {
            BatchRpcResult.Error(e.message ?: "Network error")
        }
    }

    private suspend fun executeParallelFallback(addresses: List<String>): BatchRpcResult =
        coroutineScope {
            val checks = addresses.map { address ->
                async {
                    val balanceDeferred = async { balanceWei(address) }
                    val nonceDeferred = async { nonce(address) }
                    val bal = balanceDeferred.await()
                    val nonce = nonceDeferred.await()
                    address to (if (bal != null && nonce != null) AddressState(bal, nonce) else null)
                }
            }.awaitAll()

            val out = LinkedHashMap<String, AddressState>(addresses.size)
            for ((address, state) in checks) {
                if (state == null) {
                    return@coroutineScope BatchRpcResult.Error("RPC query failed")
                }
                out[address] = state
            }
            BatchRpcResult.Success(out)
        }

    private fun isRateLimitMessage(msg: String): Boolean {
        return msg.contains("rate", ignoreCase = true) ||
            msg.contains("limit", ignoreCase = true) ||
            msg.contains("too many", ignoreCase = true) ||
            msg.contains("throttl", ignoreCase = true)
    }

    private fun hexToBigInt(hex: String): BigInteger? = runCatching {
        val trimmed = hex.trim()
        if (!trimmed.startsWith("0x", ignoreCase = true)) return null
        val digits = trimmed.substring(2)
        if (digits.isEmpty()) BigInteger.ZERO else BigInteger(digits, 16)
    }.getOrNull()

    suspend fun balanceWei(address: String): BigInteger? =
        call("eth_getBalance", listOf(address, "latest"))?.let(::hexToBigInt)

    suspend fun nonce(address: String): Long? =
        call("eth_getTransactionCount", listOf(address, "latest"))?.let(::hexToBigInt)?.toLong()

    suspend fun testConnection(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val result = call("eth_blockNumber", emptyList())
        val latency = System.currentTimeMillis() - start
        if (result != null) {
            val blockNumber = hexToBigInt(result) ?: BigInteger.ZERO
            Pair(true, "Connected! Block #$blockNumber (${latency}ms)")
        } else {
            Pair(false, "Connection failed or RPC error response")
        }
    }

    companion object {
        fun formatWeiToEth(weiStr: String): String {
            return try {
                val wei = BigDecimal(weiStr)
                val weiPerEth = BigDecimal("1000000000000000000")
                val eth = wei.divide(weiPerEth, 6, RoundingMode.HALF_UP)
                "${eth.stripTrailingZeros().toPlainString()} ETH"
            } catch (e: Exception) {
                "$weiStr wei"
            }
        }
    }
}
