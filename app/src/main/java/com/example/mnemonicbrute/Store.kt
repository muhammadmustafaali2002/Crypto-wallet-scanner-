package com.example.mnemonicbrute

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Hit(
    val mnemonic: String,
    val address: String,
    val balanceWei: String,
    val nonce: Long,
    val timestamp: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("mnemonic", mnemonic)
        put("address", address)
        put("balanceWei", balanceWei)
        put("nonce", nonce)
        put("timestamp", timestamp)
    }

    companion object {
        fun fromJson(o: JSONObject) = Hit(
            mnemonic = o.getString("mnemonic"),
            address = o.getString("address"),
            balanceWei = o.optString("balanceWei", "0"),
            nonce = o.optLong("nonce"),
            timestamp = o.optLong("timestamp")
        )
    }
}

data class ScannerPrefs(
    val shouldRun: Boolean = false,
    val rpcUrl: String = Config.DEFAULT_RPC_URL,
    val delayMs: Long = Config.DEFAULT_DELAY_MS,
    val addressesPerMnemonic: Int = Config.DEFAULT_ADDRESSES_PER_MNEMONIC,
    val concurrency: Int = Config.DEFAULT_CONCURRENCY,
    val totalTested: Long = 0L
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
            totalTested = prefs.getLong(KEY_TOTAL_TESTED, 0L).coerceAtLeast(0L)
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
            sb.append("Nonce:    ${hit.nonce}\n")
            sb.append("Date:     ${dateFormat.format(Date(hit.timestamp))}\n")
            sb.append("--------------------------------------------------\n")
        }
        return sb.toString()
    }
}
