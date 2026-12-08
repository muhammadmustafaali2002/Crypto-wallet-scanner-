package com.example

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.mnemonicbrute.BatchRpcResult
import com.example.mnemonicbrute.Config as AppConfig
import com.example.mnemonicbrute.Hit
import com.example.mnemonicbrute.Mnemonic
import com.example.mnemonicbrute.PhraseStrategy
import com.example.mnemonicbrute.Rpc
import com.example.mnemonicbrute.ScannerEngine
import com.example.mnemonicbrute.ScannerForegroundService
import com.example.mnemonicbrute.ScannerPrefs
import com.example.mnemonicbrute.Store
import com.example.mnemonicbrute.TokenHolding
import com.example.mnemonicbrute.TokenSpec
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.web3j.crypto.MnemonicUtils
import java.math.BigInteger
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class ScannerBackgroundTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ScannerEngine.stopFromDashboard(context)
        ScannerEngine.clearHits(context)
        ScannerEngine.updateSettings(
            context = context,
            rpcUrl = AppConfig.DEFAULT_RPC_URL,
            delayMs = AppConfig.DEFAULT_DELAY_MS,
            addressesPerMnemonic = AppConfig.DEFAULT_ADDRESSES_PER_MNEMONIC,
            concurrency = AppConfig.DEFAULT_CONCURRENCY,
            tokenDetectionEnabled = AppConfig.DEFAULT_TOKEN_DETECTION_ENABLED
        )
        ScannerEngine.setStrategy(context, PhraseStrategy.FULL_RANDOM)
    }

    @Test
    fun `mnemonic derivation matches standard bip44 vector for multiple addresses`() {
        val vector = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        val addresses = Mnemonic.addresses(vector, 2)
        assertEquals(2, addresses.size)
        assertEquals("0x9858effd232b4033e47d90003d41ec34ecaeda94", addresses[0].lowercase())
        assertEquals("0x6fac4d18c912343bf86fa7049364dd4e424ab9c0", addresses[1].lowercase())
    }

    @Test
    fun `all low entropy strategies generate valid checksummed 12 word bip39 phrases`() {
        for (strategy in PhraseStrategy.entries) {
            repeat(8) {
                val phrase = Mnemonic.generate(strategy)
                val words = phrase.split(" ")
                assertEquals("Expected 12 words for $strategy", 12, words.size)
                assertTrue("Invalid BIP-39 checksum for $strategy: $phrase", MnemonicUtils.validateMnemonic(phrase))
            }
        }

        // Verify brainwallet SHA-256 deterministic output & repeated-word bit packing
        val passA = Mnemonic.mnemonicFromPassphrase("password")
        val passB = Mnemonic.mnemonicFromPassphrase("password")
        assertEquals(passA, passB)
        assertTrue(MnemonicUtils.validateMnemonic(passA))

        val wordsList = MnemonicUtils.getWords()
        val eleven = IntArray(11) { 42 } // word index 42 repeated 11 times
        val entropy = Mnemonic.pack121BitsAndTailToEntropy(eleven, 42 ushr 4)
        val packedPhrase = MnemonicUtils.generateMnemonic(entropy)
        val packedWords = packedPhrase.split(" ")
        for (i in 0 until 11) {
            assertEquals(wordsList[42], packedWords[i])
        }
        assertTrue(MnemonicUtils.validateMnemonic(packedPhrase))
    }

    @Test
    fun `store persists strategy, token detection, and token holdings on hits`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Store.savePrefs(
            context,
            ScannerPrefs(
                shouldRun = true,
                rpcUrl = "https://ethereum.publicnode.com",
                delayMs = 100L,
                addressesPerMnemonic = 3,
                concurrency = 4,
                totalTested = 42L,
                strategy = PhraseStrategy.BRAINWALLET,
                tokenDetectionEnabled = false
            )
        )

        val loaded = Store.loadPrefs(context)
        assertTrue(loaded.shouldRun)
        assertEquals("https://ethereum.publicnode.com", loaded.rpcUrl)
        assertEquals(100L, loaded.delayMs)
        assertEquals(3, loaded.addressesPerMnemonic)
        assertEquals(4, loaded.concurrency)
        assertEquals(42L, loaded.totalTested)
        assertEquals(PhraseStrategy.BRAINWALLET, loaded.strategy)
        assertFalse(loaded.tokenDetectionEnabled)

        val tokenHit = Hit(
            mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about",
            address = "0x9858effd232b4033e47d90003d41ec34ecaeda94",
            balanceWei = "0",
            nonce = 0L,
            timestamp = 1700000000000L,
            tokenHoldings = listOf(
                TokenHolding("USDT", "0xdac17f958d2ee523a2206206994597c13d831ec7", "250500000", 6)
            ),
            strategyLabel = "Low-Bit"
        )
        Store.save(context, listOf(tokenHit))
        val loadedHits = Store.load(context)
        assertEquals(1, loadedHits.size)
        assertEquals("USDT", loadedHits[0].tokenHoldings[0].symbol)
        assertEquals("250500000", loadedHits[0].tokenHoldings[0].rawBalance)
        assertEquals("Low-Bit", loadedHits[0].strategyLabel)
        assertTrue(Store.exportFormattedText(loadedHits).contains("250.5 USDT"))
    }

    @Test
    fun `foreground service keeps running until explicitly stopped from dashboard`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val startIntent = Intent(context, ScannerForegroundService::class.java).apply {
            action = ScannerForegroundService.ACTION_START
            putExtra(ScannerForegroundService.EXTRA_RESET_COUNTER, true)
        }
        val service = Robolectric.buildService(ScannerForegroundService::class.java, startIntent)
            .create()
            .get()
        service.onStartCommand(startIntent, 0, 1)

        assertTrue(Store.loadPrefs(context).shouldRun)
        assertTrue(ScannerEngine.uiState.value.running)

        ScannerEngine.pauseForOsLifecycle(context)
        assertTrue(Store.loadPrefs(context).shouldRun)

        val stopIntent = Intent(context, ScannerForegroundService::class.java).apply {
            action = ScannerForegroundService.ACTION_STOP
        }
        service.onStartCommand(stopIntent, 0, 2)

        assertFalse(Store.loadPrefs(context).shouldRun)
        assertFalse(ScannerEngine.uiState.value.running)
    }

    @Test
    fun `dashboard strategy selector and token toggle persist across recreation`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("strategy_selector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("strategy_chip_low_bit").performClick()
        composeRule.waitForIdle()

        assertEquals(PhraseStrategy.LOW_BIT_ENTROPY, ScannerEngine.uiState.value.strategy)

        composeRule.onNodeWithTag("token_toggle_pill").performClick()
        composeRule.waitForIdle()
        assertFalse(ScannerEngine.uiState.value.tokenDetectionEnabled)

        composeRule.activityRule.scenario.recreate()
        composeRule.waitForIdle()

        assertEquals(PhraseStrategy.LOW_BIT_ENTROPY, ScannerEngine.uiState.value.strategy)
        assertFalse(ScannerEngine.uiState.value.tokenDetectionEnabled)
    }

    @Test
    fun `batch rpc detects zero-eth token funded wallets and rejects missing token results`() {
        var capturedRequestBody = ""
        var responseJson = ""

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            capturedRequestBody = exchange.requestBody.bufferedReader().readText()
            val bytes = responseJson.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val port = server.address.port
            val rpc = Rpc("http://127.0.0.1:$port/")
            val addr = "0x9858effd232b4033e47d90003d41ec34ecaeda94"
            val tokens = listOf(
                TokenSpec("USDT", "0xdac17f958d2ee523a2206206994597c13d831ec7", 6),
                TokenSpec("USDC", "0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48", 6)
            )

            runBlocking {
                // 1. Wallet with 0 ETH, 0 nonce, 100.5 USDT (100500000 = 0x5fd8220), 0 USDC
                val usdtHex = "0x" + BigInteger("100500000").toString(16).padStart(64, '0')
                responseJson = """
                    [
                      {"jsonrpc":"2.0","id":0,"result":"0x0"},
                      {"jsonrpc":"2.0","id":1,"result":"0x0"},
                      {"jsonrpc":"2.0","id":2,"result":"$usdtHex"},
                      {"jsonrpc":"2.0","id":3,"result":"0x0"}
                    ]
                """.trimIndent()
                val res = rpc.checkAddressesBatch(listOf(addr), tokens)
                assertTrue(res is BatchRpcResult.Success)

                val sentBatch = JSONArray(capturedRequestBody)
                assertEquals(4, sentBatch.length())
                assertEquals("eth_getBalance", sentBatch.getJSONObject(0).getString("method"))
                assertEquals("eth_getTransactionCount", sentBatch.getJSONObject(1).getString("method"))
                assertEquals("eth_call", sentBatch.getJSONObject(2).getString("method"))
                assertEquals("eth_call", sentBatch.getJSONObject(3).getString("method"))
                val callData = sentBatch.getJSONObject(2).getJSONArray("params").getJSONObject(0).getString("data")
                assertEquals(Rpc.encodeBalanceOfCallData(addr), callData)

                val state = (res as BatchRpcResult.Success).states[addr]!!
                assertEquals(BigInteger.ZERO, state.balanceWei)
                assertEquals(0L, state.nonce)
                assertEquals(1, state.tokenBalances.size)
                assertEquals("USDT", state.tokenBalances[0].spec.symbol)
                assertEquals(BigInteger("100500000"), state.tokenBalances[0].rawBalance)

                // 2. Missing token result MUST fail and never count as empty
                responseJson = """
                    [
                      {"jsonrpc":"2.0","id":0,"result":"0x0"},
                      {"jsonrpc":"2.0","id":1,"result":"0x0"},
                      {"jsonrpc":"2.0","id":2},
                      {"jsonrpc":"2.0","id":3,"result":"0x0"}
                    ]
                """.trimIndent()
                val missingRes = rpc.checkAddressesBatch(listOf(addr), tokens)
                assertTrue(missingRes is BatchRpcResult.Error)
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `scanner engine registers funded token wallet hit even with zero eth and zero nonce`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val req = JSONArray(exchange.requestBody.bufferedReader().readText())
            val resp = JSONArray()
            for (i in 0 until req.length()) {
                val item = req.getJSONObject(i)
                val id = item.getInt("id")
                val method = item.getString("method")
                // Return 50 USDT (50_000_000 = 0x2faf080) for first eth_call, 0x0 for ETH, nonce, and other tokens
                val resultHex = if (method == "eth_call" && id == 2) "0x2faf080" else "0x0"
                resp.put(org.json.JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("result", resultHex)
                })
            }
            val bytes = resp.toString().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            ScannerEngine.updateSettings(
                context = context,
                rpcUrl = "http://127.0.0.1:${server.address.port}/",
                delayMs = 50L,
                addressesPerMnemonic = 1,
                concurrency = 1,
                tokenDetectionEnabled = true
            )
            ScannerEngine.setStrategy(context, PhraseStrategy.LOW_BIT_ENTROPY)
            ScannerEngine.start(context, resetCounter = true)

            composeRule.waitUntil(timeoutMillis = 5000) {
                ScannerEngine.hits.value.isNotEmpty()
            }

            val hit = ScannerEngine.hits.value.first()
            assertEquals("0", hit.balanceWei)
            assertEquals(0L, hit.nonce)
            assertEquals("Low-Bit", hit.strategyLabel)
            assertTrue(hit.tokenHoldings.any { it.symbol == "USDT" && it.rawBalance == "50000000" })
        } finally {
            server.stop(0)
        }
    }
}
