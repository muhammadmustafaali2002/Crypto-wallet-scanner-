package com.example.mnemonicbrute

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class TokenHolding(
    val symbol: String,
    val contractAddress: String,
    val rawBalance: String,
    val decimals: Int
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("symbol", symbol)
        put("contractAddress", contractAddress)
        put("rawBalance", rawBalance)
        put("decimals", decimals)
    }

    companion object {
        fun fromJson(o: JSONObject) = TokenHolding(
            symbol = o.getString("symbol"),
            contractAddress = o.optString("contractAddress", ""),
            rawBalance = o.optString("rawBalance", "0"),
            decimals = o.optInt("decimals", 18)
        )
    }
}

data class Hit(
    val mnemonic: String,
    val address: String,
    val balanceWei: String,
    val nonce: Long,
    val timestamp: Long,
    val tokenHoldings: List<TokenHolding> = emptyList(),
    val strategyLabel: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("mnemonic", mnemonic)
        put("address", address)
        put("balanceWei", balanceWei)
        put("nonce", nonce)
        put("timestamp", timestamp)
        if (tokenHoldings.isNotEmpty()) {
            val arr = JSONArray()
            tokenHoldings.forEach { arr.put(it.toJson()) }
            put("tokenHoldings", arr)
        }
        if (strategyLabel.isNotEmpty()) {
            put("strategyLabel", strategyLabel)
        }
    }

    companion object {
        fun fromJson(o: JSONObject): Hit {
            val tokensArr = o.optJSONArray("tokenHoldings")
            val tokens = if (tokensArr != null) {
                (0 until tokensArr.length()).mapNotNull { idx ->
                    tokensArr.optJSONObject(idx)?.let { TokenHolding.fromJson(it) }
                }
            } else {
                emptyList()
            }
            return Hit(
                mnemonic = o.getString("mnemonic"),
                address = o.getString("address"),
                balanceWei = o.optString("balanceWei", "0"),
                nonce = o.optLong("nonce"),
                timestamp = o.optLong("timestamp"),
                tokenHoldings = tokens,
                strategyLabel = o.optString("strategyLabel", "")
            )
        }
    }
}

data class ScannerPrefs(
    val shouldRun: Boolean = false,
    val rpcUrl: String = Config.DEFAULT_RPC_URL,
    val delayMs: Long = Config.DEFAULT_DELAY_MS,
    val addressesPerMnemonic: Int = Config.DEFAULT_ADDRESSES_PER_MNEMONIC,
    val concurrency: Int = Config.DEFAULT_CONCURRENCY,
    val totalTested: Long = 0L,
    val strategy: PhraseStrategy = PhraseStrategy.FULL_RANDOM,
    val tokenDetectionEnabled: Boolean = Config.DEFAULT_TOKEN_DETECTION_ENABLED
)

object Store {
    private const val FILE_NAME = "found.json"
    private const val PREFS_NAME = "scanner_prefs"

    private const val KEY_SHOULD_RUN = "should_run"
    private const val KEY_RPC_URL = "rpc_url"
    private const val KEY_DELAY_MS = "delay_ms"
    private const val KEY_ADDR_COUNT = "addresses_per_mnemonic"
    private const val KEY_CONCURRENCY = "concurrency"
    private const val KEY_TOTAL_TESTED = "total_tested"
    private const val KEY_STRATEGY = "phrase_strategy"
    private const val KEY_TOKEN_DETECTION = "token_detection_enabled"

    private val fileLock = Any()

    fun load(context: Context): List<Hit> = synchronized(fileLock) {
        runCatching {
            val file = File(context.filesDir, FILE_NAME)
            if (!file.exists()) return emptyList()
            val array = JSONArray(file.readText())
            (0 until array.length()).map { Hit.fromJson(array.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, hits: List<Hit>) {
        synchronized(fileLock) {
            runCatching {
                val array = JSONArray()
                hits.forEach { array.put(it.toJson()) }
                val target = File(context.filesDir, FILE_NAME)
                val temp = File(context.filesDir, "$FILE_NAME.tmp")
                temp.writeText(array.toString())
                if (!temp.renameTo(target)) {
                    target.writeText(array.toString())
                    temp.delete()
                }
            }
        }
    }

    fun loadPrefs(context: Context): ScannerPrefs {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ScannerPrefs(
            shouldRun = prefs.getBoolean(KEY_SHOULD_RUN, false),
            rpcUrl = prefs.getString(KEY_RPC_URL, Config.DEFAULT_RPC_URL) ?: Config.DEFAULT_RPC_URL,
            delayMs = prefs.getLong(KEY_DELAY_MS, Config.DEFAULT_DELAY_MS),
            addressesPerMnemonic = prefs.getInt(KEY_ADDR_COUNT, Config.DEFAULT_ADDRESSES_PER_MNEMONIC)
                .coerceIn(1, 10),
            concurrency = prefs.getInt(KEY_CONCURRENCY, Config.DEFAULT_CONCURRENCY)
                .coerceIn(1, 8),
            totalTested = prefs.getLong(KEY_TOTAL_TESTED, 0L).coerceAtLeast(0L),
            strategy = PhraseStrategy.fromId(prefs.getString(KEY_STRATEGY, PhraseStrategy.FULL_RANDOM.id)),
            tokenDetectionEnabled = prefs.getBoolean(KEY_TOKEN_DETECTION, Config.DEFAULT_TOKEN_DETECTION_ENABLED)
        )
    }

    fun savePrefs(context: Context, state: ScannerPrefs) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SHOULD_RUN, state.shouldRun)
            .putString(KEY_RPC_URL, state.rpcUrl)
            .putLong(KEY_DELAY_MS, state.delayMs)
            .putInt(KEY_ADDR_COUNT, state.addressesPerMnemonic)
            .putInt(KEY_CONCURRENCY, state.concurrency)
            .putLong(KEY_TOTAL_TESTED, state.totalTested)
            .putString(KEY_STRATEGY, state.strategy.id)
            .putBoolean(KEY_TOKEN_DETECTION, state.tokenDetectionEnabled)
            .apply()
    }

    fun setShouldRun(context: Context, shouldRun: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SHOULD_RUN, shouldRun)
            .apply()
    }

    fun saveTotalTested(context: Context, totalTested: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_TOTAL_TESTED, totalTested)
            .apply()
    }

    fun exportFormattedText(hits: List<Hit>): String {
        if (hits.isEmpty()) return "No hits saved."
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.append("=== BIP-39 Scanner Discovered Wallets (${hits.size}) ===\n\n")
        hits.forEachIndexed { index, hit ->
            sb.append("#${index + 1}\n")
            sb.append("Mnemonic: ${hit.mnemonic}\n")
            sb.append("Address:  ${hit.address}\n")
            sb.append("Balance:  ${hit.balanceWei} Wei (${Rpc.formatWeiToEth(hit.balanceWei)})\n")
            if (hit.tokenHoldings.isNotEmpty()) {
                val tokensSummary = hit.tokenHoldings.joinToString(", ") {
                    Rpc.formatTokenAmount(it.rawBalance, it.decimals, it.symbol)
                }
                sb.append("Tokens:   $tokensSummary\n")
            }
            sb.append("Nonce:    ${hit.nonce}\n")
            if (hit.strategyLabel.isNotEmpty()) {
                sb.append("Strategy: ${hit.strategyLabel}\n")
            }
            sb.append("Date:     ${dateFormat.format(Date(hit.timestamp))}\n")
            sb.append("--------------------------------------------------\n")
        }
        return sb.toString()
    }
}
