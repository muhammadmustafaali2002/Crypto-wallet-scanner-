package com.example

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.mnemonicbrute.Hit
import com.example.mnemonicbrute.PhraseStrategy
import com.example.mnemonicbrute.Rpc
import com.example.mnemonicbrute.ScannerEngine
import com.example.mnemonicbrute.ScannerForegroundService
import com.example.mnemonicbrute.ScannerUiState
import com.example.mnemonicbrute.SingleTestResult
import com.example.mnemonicbrute.Store
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class ScannerViewModel(application: Application) : AndroidViewModel(application) {

    init {
        ScannerEngine.ensureInitialized(application)
    }

    val uiState: StateFlow<ScannerUiState> = ScannerEngine.uiState
    val hits: StateFlow<List<Hit>> = ScannerEngine.hits

    fun syncServiceIfNeeded() {
        val ctx = getApplication<Application>()
        ScannerEngine.ensureInitialized(ctx)
        val prefs = Store.loadPrefs(ctx)
        if (prefs.shouldRun && !ScannerEngine.uiState.value.running) {
            ScannerForegroundService.start(ctx, resetCounter = false)
        }
    }

    fun startScan(resetCounter: Boolean = true) {
        ScannerForegroundService.start(getApplication(), resetCounter = resetCounter)
    }

    fun stopScan() {
        ScannerForegroundService.stop(getApplication())
    }

    fun clearHits() {
        stopScan()
        ScannerEngine.clearHits(getApplication())
    }

    fun setStrategy(strategy: PhraseStrategy) {
        ScannerEngine.setStrategy(getApplication(), strategy)
    }

    fun setTokenDetection(enabled: Boolean) {
        ScannerEngine.setTokenDetection(getApplication(), enabled)
    }

    fun updateSettings(
        rpcUrl: String,
        delayMs: Long,
        addressesPerMnemonic: Int,
        concurrency: Int,
        tokenDetectionEnabled: Boolean
    ) {
        ScannerEngine.updateSettings(
            context = getApplication(),
            rpcUrl = rpcUrl,
            delayMs = delayMs,
            addressesPerMnemonic = addressesPerMnemonic,
            concurrency = concurrency,
            tokenDetectionEnabled = tokenDetectionEnabled
        )
    }

    fun performSingleTest(onResult: (String) -> Unit) {
        viewModelScope.launch {
            when (val res = ScannerEngine.performSingleTest()) {
                is SingleTestResult.Success -> {
                    val tokensLine = if (res.tokenHoldings.isNotEmpty()) {
                        "\nTokens: " + res.tokenHoldings.joinToString(", ") {
                            Rpc.formatTokenAmount(it.rawBalance, it.decimals, it.symbol)
                        }
                    } else {
                        "\nTokens: 0 (checked ${com.example.mnemonicbrute.Config.DEFAULT_TOKENS.size} ERC-20s)"
                    }
                    val msg = "Strategy: ${res.strategyLabel}\n" +
                        "Address: ${res.address}\n" +
                        "Balance: ${res.balanceWei} Wei (${Rpc.formatWeiToEth(res.balanceWei)})\n" +
                        "Nonce (tx count): ${res.nonce}$tokensLine"
                    onResult(msg)
                }

                is SingleTestResult.Failure -> {
                    onResult(res.message)
                }
            }
        }
    }

    fun testRpc(url: String, callback: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val (success, msg) = ScannerEngine.testRpc(url)
            callback(success, msg)
        }
    }
}
