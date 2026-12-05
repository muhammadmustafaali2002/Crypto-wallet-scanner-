package com.example

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.mnemonicbrute.Hit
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

    fun updateSettings(
        rpcUrl: String,
        delayMs: Long,
        addressesPerMnemonic: Int,
        concurrency: Int
    ) {
        ScannerEngine.updateSettings(
            context = getApplication(),
            rpcUrl = rpcUrl,
            delayMs = delayMs,
            addressesPerMnemonic = addressesPerMnemonic,
            concurrency = concurrency
        )
    }

    fun performSingleTest(onResult: (String) -> Unit) {
        viewModelScope.launch {
            when (val res = ScannerEngine.performSingleTest()) {
                is SingleTestResult.Success -> {
                    val msg = "Address: ${res.address}\n" +
                        "Balance: ${res.balanceWei} Wei (${Rpc.formatWeiToEth(res.balanceWei)})\n" +
                        "Nonce (tx count): ${res.nonce}"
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
