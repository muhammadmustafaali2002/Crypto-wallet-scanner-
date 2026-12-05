package com.example

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.mnemonicbrute.Mnemonic
import com.example.mnemonicbrute.ScannerEngine
import com.example.mnemonicbrute.ScannerForegroundService
import com.example.mnemonicbrute.ScannerPrefs
import com.example.mnemonicbrute.Store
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class ScannerBackgroundTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ScannerEngine.stopFromDashboard(context)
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
    fun `store persists shouldRun and scanner settings`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Store.savePrefs(
            context,
            ScannerPrefs(
                shouldRun = true,
                rpcUrl = "https://ethereum.publicnode.com",
                delayMs = 100L,
                addressesPerMnemonic = 3,
                concurrency = 4,
                totalTested = 42L
            )
        )

        val loaded = Store.loadPrefs(context)
        assertTrue(loaded.shouldRun)
        assertEquals("https://ethereum.publicnode.com", loaded.rpcUrl)
        assertEquals(100L, loaded.delayMs)
        assertEquals(3, loaded.addressesPerMnemonic)
        assertEquals(4, loaded.concurrency)
        assertEquals(42L, loaded.totalTested)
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

        // Simulating OS lifecycle pause should NOT clear shouldRun
        ScannerEngine.pauseForOsLifecycle(context)
        assertTrue(Store.loadPrefs(context).shouldRun)

        // Explicit dashboard stop sets shouldRun = false and stops engine
        val stopIntent = Intent(context, ScannerForegroundService::class.java).apply {
            action = ScannerForegroundService.ACTION_STOP
        }
        service.onStartCommand(stopIntent, 0, 2)

        assertFalse(Store.loadPrefs(context).shouldRun)
        assertFalse(ScannerEngine.uiState.value.running)
    }

    @Test
    fun `dashboard shows controls and retains running state across activity recreation`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("toggle_scan_button").assertIsDisplayed()
        composeRule.onNodeWithText("Start Scan").assertIsDisplayed()

        // Start engine directly as dashboard would
        val context = ApplicationProvider.getApplicationContext<Context>()
        ScannerEngine.start(context, resetCounter = true)
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag("bg_service_banner").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithText("Stop Scan").assertIsDisplayed()
        composeRule.onNodeWithTag("bg_service_banner").assertIsDisplayed()

        // Recreate Activity (simulates rotation / background kill & reopen) — must NOT stop scanning!
        composeRule.activityRule.scenario.recreate()
        composeRule.waitForIdle()

        assertTrue(ScannerEngine.uiState.value.running)
        composeRule.onNodeWithText("Stop Scan").assertIsDisplayed()
        composeRule.onNodeWithTag("bg_service_banner").assertIsDisplayed()
    }

    @Test
    fun `batch rpc sends both balance and nonce requests and rejects missing result`() {
        var capturedRequestBody = ""
        var responseJson = ""

        val server = com.sun.net.httpserver.HttpServer.create(
            java.net.InetSocketAddress("127.0.0.1", 0),
            0
        )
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
            val rpc = com.example.mnemonicbrute.Rpc("http://127.0.0.1:$port/")
            val addr = "0x9858effd232b4033e47d90003d41ec34ecaeda94"

            kotlinx.coroutines.runBlocking {
                // 1. Valid empty wallet response ("0x0", "0x0")
                responseJson = """[{"jsonrpc":"2.0","id":0,"result":"0x0"},{"jsonrpc":"2.0","id":1,"result":"0x0"}]"""
                val emptyRes = rpc.checkAddressesBatch(listOf(addr))
                assertTrue(emptyRes is com.example.mnemonicbrute.BatchRpcResult.Success)
                val sentBatch = org.json.JSONArray(capturedRequestBody)
                assertEquals(2, sentBatch.length())
                assertEquals("eth_getBalance", sentBatch.getJSONObject(0).getString("method"))
                assertEquals("eth_getTransactionCount", sentBatch.getJSONObject(1).getString("method"))
                val state = (emptyRes as com.example.mnemonicbrute.BatchRpcResult.Success).states[addr]!!
                assertEquals(java.math.BigInteger.ZERO, state.balanceWei)
                assertEquals(0L, state.nonce)

                // 2. Non-zero hit detection
                responseJson = """[{"jsonrpc":"2.0","id":0,"result":"0xde0b6b3a7640000"},{"jsonrpc":"2.0","id":1,"result":"0x2"}]"""
                val hitRes = rpc.checkAddressesBatch(listOf(addr)) as com.example.mnemonicbrute.BatchRpcResult.Success
                assertEquals(java.math.BigInteger("1000000000000000000"), hitRes.states[addr]!!.balanceWei)
                assertEquals(2L, hitRes.states[addr]!!.nonce)

                // 3. Missing "result" field MUST fail and never count as empty
                responseJson = """[{"jsonrpc":"2.0","id":0},{"jsonrpc":"2.0","id":1,"result":"0x0"}]"""
                val missingRes = rpc.checkAddressesBatch(listOf(addr))
                assertTrue(missingRes is com.example.mnemonicbrute.BatchRpcResult.Error)

                // 4. Partial batch (only balance, no nonce) MUST fail
                responseJson = """[{"jsonrpc":"2.0","id":0,"result":"0x0"}]"""
                val partialRes = rpc.checkAddressesBatch(listOf(addr))
                assertTrue(partialRes is com.example.mnemonicbrute.BatchRpcResult.Error)
            }
        } finally {
            server.stop(0)
        }
    }
}
