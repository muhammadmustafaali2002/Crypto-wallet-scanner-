package com.example.mnemonicbrute

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class ScannerUiState(
    val running: Boolean = false,
    val tried: Long = 0L,
    val perSecond: Double = 0.0,
    val currentPhrase: String = "",
    val currentAddress: String = "",
    val statusLine: String = "Idle",
    val rpcUrl: String = Config.DEFAULT_RPC_URL,
    val delayMs: Long = Config.DEFAULT_DELAY_MS,
    val addressesPerMnemonic: Int = Config.DEFAULT_ADDRESSES_PER_MNEMONIC,
    val concurrency: Int = Config.DEFAULT_CONCURRENCY,
    val strategy: PhraseStrategy = PhraseStrategy.FULL_RANDOM,
    val tokenDetectionEnabled: Boolean = Config.DEFAULT_TOKEN_DETECTION_ENABLED,
    val isBackgroundServiceActive: Boolean = false
)

object ScannerEngine {

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val rpc = Rpc(Config.DEFAULT_RPC_URL)

    private val _uiState = MutableStateFlow(ScannerUiState())
    val uiState: StateFlow<ScannerUiState> = _uiState.asStateFlow()

    private val _hits = MutableStateFlow<List<Hit>>(emptyList())
    val hits: StateFlow<List<Hit>> = _hits.asStateFlow()

    private val _hitEvents = MutableSharedFlow<Hit>(extraBufferCapacity = 16)
    val hitEvents: SharedFlow<Hit> = _hitEvents.asSharedFlow()

    private val hitsLock = Any()
    private val initialized = java.util.concurrent.atomic.AtomicBoolean(false)

    private var scanJob: Job? = null
    private val triedCounter = AtomicLong(0L)
    private val sessionTestedCounter = AtomicLong(0L)
    private val backoffUntilMs = AtomicLong(0L)
    private val latestPhraseRef = AtomicReference("")
    private val latestAddressRef = AtomicReference("")
    private val latestStatusRef = AtomicReference("Idle")

    @Volatile
    private var activeDelayMs: Long = Config.DEFAULT_DELAY_MS

    @Volatile
    private var activeAddressesCount: Int = Config.DEFAULT_ADDRESSES_PER_MNEMONIC

    @Volatile
    private var activeConcurrency: Int = Config.DEFAULT_CONCURRENCY

    @Volatile
    private var activeStrategy: PhraseStrategy = PhraseStrategy.FULL_RANDOM

    @Volatile
    private var activeTokenDetection: Boolean = Config.DEFAULT_TOKEN_DETECTION_ENABLED

    fun ensureInitialized(context: Context) {
        if (initialized.compareAndSet(false, true)) {
            val appCtx = context.applicationContext
            val prefs = Store.loadPrefs(appCtx)
            val loadedHits = Store.load(appCtx)
            synchronized(hitsLock) {
                _hits.value = loadedHits
            }
            rpc.url = prefs.rpcUrl
            activeDelayMs = prefs.delayMs
            activeAddressesCount = prefs.addressesPerMnemonic
            activeConcurrency = prefs.concurrency
            activeStrategy = prefs.strategy
            activeTokenDetection = prefs.tokenDetectionEnabled
            triedCounter.set(prefs.totalTested)
            _uiState.update {
                it.copy(
                    tried = prefs.totalTested,
                    rpcUrl = prefs.rpcUrl,
                    delayMs = prefs.delayMs,
                    addressesPerMnemonic = prefs.addressesPerMnemonic,
                    concurrency = prefs.concurrency,
                    strategy = prefs.strategy,
                    tokenDetectionEnabled = prefs.tokenDetectionEnabled,
                    statusLine = if (prefs.shouldRun) "Resuming background scan..." else "Idle"
                )
            }
        }
    }

    fun start(context: Context, resetCounter: Boolean = false) {
        val appCtx = context.applicationContext
        ensureInitialized(appCtx)

        if (scanJob?.isActive == true) {
            _uiState.update { it.copy(running = true, isBackgroundServiceActive = true) }
            return
        }

        if (resetCounter) {
            triedCounter.set(0L)
            Store.saveTotalTested(appCtx, 0L)
        }

        Store.setShouldRun(appCtx, true)
        sessionTestedCounter.set(0L)
        backoffUntilMs.set(0L)
        latestStatusRef.set("Starting background scan engine...")

        _uiState.update {
            it.copy(
                running = true,
                tried = triedCounter.get(),
                perSecond = 0.0,
                statusLine = "Starting background scan engine...",
                isBackgroundServiceActive = true
            )
        }

        launchWorkers(appCtx)
    }

    private fun launchWorkers(appCtx: Context) {
        scanJob?.cancel()
        val workerCount = activeConcurrency.coerceIn(1, 8)
        val sessionStartMs = System.currentTimeMillis()

        scanJob = engineScope.launch {
            // Launch parallel worker coroutines overlapping CPU BIP-39/32 derivation & batched RPC I/O
            repeat(workerCount) {
                launch {
                    while (isActive) {
                        val now = System.currentTimeMillis()
                        val waitUntil = backoffUntilMs.get()
                        if (waitUntil > now) {
                            delay(waitUntil - now)
                        }

                        val currentStrategy = activeStrategy
                        val phrase = runCatching { Mnemonic.generate(currentStrategy) }.getOrNull() ?: continue
                        val addrCount = activeAddressesCount.coerceIn(1, 10)
                        val addresses = runCatching { Mnemonic.addresses(phrase, addrCount) }.getOrNull()
                            ?: continue

                        latestPhraseRef.set(phrase)
                        latestAddressRef.set(addresses.firstOrNull().orEmpty())

                        var attempt = 0
                        var completed = false

                        while (isActive && attempt < Config.MAX_RPC_RETRIES) {
                            if (attempt > 0) {
                                delay(400L * attempt)
                            }
                            val tokensToCheck = if (activeTokenDetection) Config.DEFAULT_TOKENS else emptyList()
                            when (val result = rpc.checkAddressesBatch(addresses, tokensToCheck)) {
                                is BatchRpcResult.Success -> {
                                    var hitFound = false
                                    for ((address, state) in result.states) {
                                        latestAddressRef.set(address)
                                        val hasTokens = state.tokenBalances.any { it.rawBalance.signum() > 0 }
                                        if (state.balanceWei.signum() > 0 || state.nonce > 0L || hasTokens) {
                                            val holdings = state.tokenBalances
                                                .filter { it.rawBalance.signum() > 0 }
                                                .map {
                                                    TokenHolding(
                                                        symbol = it.spec.symbol,
                                                        contractAddress = it.spec.contractAddress,
                                                        rawBalance = it.rawBalance.toString(),
                                                        decimals = it.spec.decimals
                                                    )
                                                }
                                            val hit = Hit(
                                                mnemonic = phrase,
                                                address = address,
                                                balanceWei = state.balanceWei.toString(),
                                                nonce = state.nonce,
                                                timestamp = System.currentTimeMillis(),
                                                tokenHoldings = holdings,
                                                strategyLabel = currentStrategy.shortLabel
                                            )
                                            recordHit(appCtx, hit)
                                            latestStatusRef.set(
                                                if (holdings.isNotEmpty() && state.balanceWei.signum() == 0) {
                                                    "TOKEN HIT (${holdings.first().symbol}) on ${address.take(8)}...!"
                                                } else {
                                                    "HIT on ${address.take(8)}...!"
                                                }
                                            )
                                            hitFound = true
                                        }
                                    }
                                    if (!hitFound) {
                                        val tokenTag = if (tokensToCheck.isNotEmpty()) "+ERC20" else ""
                                        latestStatusRef.set("Scanning ${currentStrategy.shortLabel}$tokenTag (${workerCount}x)")
                                    }
                                    triedCounter.incrementAndGet()
                                    sessionTestedCounter.incrementAndGet()
                                    completed = true
                                    break
                                }

                                is BatchRpcResult.RateLimited -> {
                                    val until = System.currentTimeMillis() + result.retryAfterMs
                                    backoffUntilMs.updateAndGet { prev -> maxOf(prev, until) }
                                    latestStatusRef.set("RPC throttled — backing off")
                                    delay(result.retryAfterMs)
                                }

                                is BatchRpcResult.Error -> {
                                    attempt++
                                    if (attempt >= Config.MAX_RPC_RETRIES) {
                                        latestStatusRef.set("RPC retry (${result.message})")
                                        delay(1500L)
                                    }
                                }
                            }
                        }

                        if (!completed) {
                            val currentBackoff = backoffUntilMs.get() - System.currentTimeMillis()
                            if (currentBackoff > 0) {
                                delay(currentBackoff)
                            }
                        }

                        val pauseMs = activeDelayMs
                        if (pauseMs > 0L) {
                            delay(pauseMs)
                        }
                    }
                }
            }

            // Single lightweight publisher coroutine — zero Main-thread hopping in worker hot loops.
            var lastPersistMs = System.currentTimeMillis()
            while (isActive) {
                delay(Config.UI_PUBLISH_INTERVAL_MS)
                val now = System.currentTimeMillis()
                val elapsedSeconds = (now - sessionStartMs) / 1000.0
                val sessionTested = sessionTestedCounter.get()
                val rate = if (elapsedSeconds > 0.4) sessionTested / elapsedSeconds else 0.0
                val totalTried = triedCounter.get()

                _uiState.update {
                    it.copy(
                        running = true,
                        tried = totalTried,
                        perSecond = rate,
                        currentPhrase = latestPhraseRef.get(),
                        currentAddress = latestAddressRef.get(),
                        statusLine = latestStatusRef.get(),
                        isBackgroundServiceActive = true
                    )
                }

                if (now - lastPersistMs >= Config.STATS_PERSIST_INTERVAL_MS) {
                    lastPersistMs = now
                    Store.saveTotalTested(appCtx, totalTried)
                }
            }
        }
    }

    private fun recordHit(context: Context, hit: Hit) {
        val updatedList = synchronized(hitsLock) {
            val current = _hits.value
            if (current.any { it.address == hit.address && it.mnemonic == hit.mnemonic }) {
                return@synchronized current
            }
            val next = listOf(hit) + current
            _hits.value = next
            Store.save(context, next)
            next
        }
        if (updatedList.firstOrNull() == hit) {
            _hitEvents.tryEmit(hit)
        }
    }

    fun stopFromDashboard(context: Context) {
        val appCtx = context.applicationContext
        Store.setShouldRun(appCtx, false)
        scanJob?.cancel()
        scanJob = null
        val total = triedCounter.get()
        Store.saveTotalTested(appCtx, total)
        latestStatusRef.set("Stopped")
        _uiState.update {
            it.copy(
                running = false,
                tried = total,
                perSecond = 0.0,
                statusLine = "Stopped",
                isBackgroundServiceActive = false
            )
        }
    }

    /**
     * Called only when Android stops/destroys the Service without the user tapping Stop in the dashboard
     * (e.g., OS low-memory kill or API 35 dataSync timeout). Preserves `shouldRun = true` so it can resume.
     */
    fun pauseForOsLifecycle(context: Context) {
        val appCtx = context.applicationContext
        scanJob?.cancel()
        scanJob = null
        Store.saveTotalTested(appCtx, triedCounter.get())
        _uiState.update {
            it.copy(
                running = false,
                perSecond = 0.0,
                isBackgroundServiceActive = false
            )
        }
    }

    fun setStrategy(context: Context, strategy: PhraseStrategy) {
        val appCtx = context.applicationContext
        ensureInitialized(appCtx)
        activeStrategy = strategy

        val existing = Store.loadPrefs(appCtx)
        Store.savePrefs(
            appCtx,
            existing.copy(
                strategy = strategy,
                totalTested = triedCounter.get()
            )
        )
        _uiState.update { it.copy(strategy = strategy) }
    }

    fun setTokenDetection(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        ensureInitialized(appCtx)
        activeTokenDetection = enabled

        val existing = Store.loadPrefs(appCtx)
        Store.savePrefs(
            appCtx,
            existing.copy(
                tokenDetectionEnabled = enabled,
                totalTested = triedCounter.get()
            )
        )
        _uiState.update { it.copy(tokenDetectionEnabled = enabled) }
    }

    fun updateSettings(
        context: Context,
        rpcUrl: String,
        delayMs: Long,
        addressesPerMnemonic: Int,
        concurrency: Int,
        tokenDetectionEnabled: Boolean = activeTokenDetection
    ) {
        val appCtx = context.applicationContext
        ensureInitialized(appCtx)
        val cleanUrl = rpcUrl.trim().ifEmpty { Config.DEFAULT_RPC_URL }
        val clampedAddr = addressesPerMnemonic.coerceIn(1, 10)
        val clampedConcurrency = concurrency.coerceIn(1, 8)
        val concurrencyChanged = activeConcurrency != clampedConcurrency

        rpc.url = cleanUrl
        activeDelayMs = delayMs
        activeAddressesCount = clampedAddr
        activeConcurrency = clampedConcurrency
        activeTokenDetection = tokenDetectionEnabled

        val existing = Store.loadPrefs(appCtx)
        Store.savePrefs(
            appCtx,
            existing.copy(
                rpcUrl = cleanUrl,
                delayMs = delayMs,
                addressesPerMnemonic = clampedAddr,
                concurrency = clampedConcurrency,
                tokenDetectionEnabled = tokenDetectionEnabled,
                totalTested = triedCounter.get()
            )
        )

        _uiState.update {
            it.copy(
                rpcUrl = cleanUrl,
                delayMs = delayMs,
                addressesPerMnemonic = clampedAddr,
                concurrency = clampedConcurrency,
                tokenDetectionEnabled = tokenDetectionEnabled
            )
        }

        if (concurrencyChanged && scanJob?.isActive == true) {
            sessionTestedCounter.set(0L)
            launchWorkers(appCtx)
        }
    }

    fun clearHits(context: Context) {
        val appCtx = context.applicationContext
        synchronized(hitsLock) {
            _hits.value = emptyList()
            Store.save(appCtx, emptyList())
        }
    }

    suspend fun performSingleTest(): SingleTestResult {
        val strategy = activeStrategy
        val phrase = runCatching { Mnemonic.generate(strategy) }.getOrNull()
            ?: return SingleTestResult.Failure("Error generating mnemonic.")
        val addr = runCatching { Mnemonic.addresses(phrase, 1).firstOrNull() }.getOrNull()
            ?: return SingleTestResult.Failure("Error deriving address for phrase.")

        latestPhraseRef.set(phrase)
        latestAddressRef.set(addr)
        latestStatusRef.set("Testing single phrase (${strategy.shortLabel})...")
        _uiState.update {
            it.copy(
                currentPhrase = phrase,
                currentAddress = addr,
                statusLine = "Testing single phrase (${strategy.shortLabel})..."
            )
        }

        val tokensToCheck = if (activeTokenDetection) Config.DEFAULT_TOKENS else emptyList()
        return when (val result = rpc.checkAddressesBatch(listOf(addr), tokensToCheck)) {
            is BatchRpcResult.Success -> {
                val state = result.states[addr]
                    ?: return SingleTestResult.Failure("Empty RPC state for $addr")
                latestStatusRef.set("Single test complete")
                _uiState.update { it.copy(statusLine = "Single test complete") }
                val holdings = state.tokenBalances.map {
                    TokenHolding(
                        symbol = it.spec.symbol,
                        contractAddress = it.spec.contractAddress,
                        rawBalance = it.rawBalance.toString(),
                        decimals = it.spec.decimals
                    )
                }
                SingleTestResult.Success(
                    phrase = phrase,
                    address = addr,
                    balanceWei = state.balanceWei.toString(),
                    nonce = state.nonce,
                    tokenHoldings = holdings,
                    strategyLabel = strategy.label
                )
            }
            is BatchRpcResult.RateLimited -> {
                _uiState.update { it.copy(statusLine = "RPC throttled") }
                SingleTestResult.Failure("RPC rate-limited for address $addr. Try again shortly.")
            }
            is BatchRpcResult.Error -> {
                _uiState.update { it.copy(statusLine = "RPC query error") }
                SingleTestResult.Failure("Failed to query RPC for address: $addr (${result.message}).")
            }
        }
    }

    suspend fun testRpc(url: String): Pair<Boolean, String> {
        return Rpc(url.trim()).testConnection()
    }
}

sealed class SingleTestResult {
    data class Success(
        val phrase: String,
        val address: String,
        val balanceWei: String,
        val nonce: Long,
        val tokenHoldings: List<TokenHolding> = emptyList(),
        val strategyLabel: String = ""
    ) : SingleTestResult()

    data class Failure(val message: String) : SingleTestResult()
}
