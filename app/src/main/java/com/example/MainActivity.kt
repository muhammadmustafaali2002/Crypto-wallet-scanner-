package com.example

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Token
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.mnemonicbrute.Config
import com.example.mnemonicbrute.Hit
import com.example.mnemonicbrute.PhraseStrategy
import com.example.mnemonicbrute.Rpc
import com.example.mnemonicbrute.ScannerUiState
import com.example.mnemonicbrute.Store
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CrimsonDanger
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.MyApplicationTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: ScannerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            MyApplicationTheme {
                MainAppScreen()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.syncServiceIfNeeded()
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, text)
        clipboard.setPrimaryClip(clip)
        Toast.makeText(this, "Copied $label to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun openEtherscan(address: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://etherscan.io/address/$address"))
        runCatching { startActivity(intent) }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun MainAppScreen() {
        val context = LocalContext.current
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val hits by viewModel.hits.collectAsStateWithLifecycle()

        var showSettingsDialog by remember { mutableStateOf(false) }
        var showClearConfirm by remember { mutableStateOf(false) }
        var singleTestModalText by remember { mutableStateOf<String?>(null) }

        var notificationDenied by remember {
            mutableStateOf(
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
            )
        }
        var promptedNotificationThisSession by remember { mutableStateOf(false) }

        val notificationPermissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission()
        ) { granted ->
            notificationDenied = !granted
            viewModel.startScan(resetCounter = true)
        }

        val handleStartScan: () -> Unit = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED &&
                !promptedNotificationThisSession
            ) {
                promptedNotificationThisSession = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.startScan(resetCounter = true)
            }
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.VpnKey,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.app_name),
                                fontWeight = FontWeight.Bold,
                                fontSize = 19.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    actions = {
                        StatusPill(running = uiState.running, status = uiState.statusLine)
                        Spacer(Modifier.width(4.dp))
                        IconButton(
                            onClick = { showSettingsDialog = true },
                            modifier = Modifier.testTag("settings_button")
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = "Settings")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            containerColor = MaterialTheme.colorScheme.background
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .padding(innerPadding)
                    .fillMaxSize(),
                contentAlignment = Alignment.TopCenter
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 720.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item(key = "metrics") {
                        MetricsRow(uiState = uiState, hitsCount = hits.size)
                    }

                    if (uiState.running) {
                        item(key = "bg_banner") {
                            BackgroundServiceBanner(
                                uiState = uiState,
                                notificationsDisabled = notificationDenied
                            )
                        }
                    }

                    item(key = "strategy_selector") {
                        StrategySelectorCard(
                            selectedStrategy = uiState.strategy,
                            tokenDetectionEnabled = uiState.tokenDetectionEnabled,
                            onSelectStrategy = { viewModel.setStrategy(it) },
                            onToggleTokenDetection = { viewModel.setTokenDetection(!uiState.tokenDetectionEnabled) }
                        )
                    }

                    item(key = "live_phrase") {
                        CurrentPhraseBox(
                            phrase = uiState.currentPhrase,
                            address = uiState.currentAddress,
                            running = uiState.running,
                            status = uiState.statusLine,
                            strategy = uiState.strategy,
                            tokenDetectionEnabled = uiState.tokenDetectionEnabled,
                            onCopy = { copyToClipboard("Seed Phrase", uiState.currentPhrase) }
                        )
                    }

                    item(key = "controls") {
                        ControlButtons(
                            running = uiState.running,
                            onToggleScan = {
                                if (uiState.running) viewModel.stopScan() else handleStartScan()
                            },
                            onSingleTest = {
                                viewModel.performSingleTest { result ->
                                    singleTestModalText = result
                                }
                            },
                            onClear = {
                                if (hits.isNotEmpty()) {
                                    showClearConfirm = true
                                }
                            }
                        )
                    }

                    item(key = "hits_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Discovered Wallets (${hits.size})",
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                color = MaterialTheme.colorScheme.onBackground
                            )

                            if (hits.isNotEmpty()) {
                                TextButton(
                                    onClick = {
                                        val exportText = Store.exportFormattedText(hits)
                                        copyToClipboard("All Discovered Wallets", exportText)
                                    },
                                    modifier = Modifier.testTag("export_hits_button")
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Export", fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    if (hits.isEmpty()) {
                        item(key = "empty_hits") {
                            EmptyHitsCard(tokenDetectionEnabled = uiState.tokenDetectionEnabled)
                        }
                    } else {
                        items(hits, key = { it.timestamp.toString() + it.address }) { hit ->
                            HitCard(
                                hit = hit,
                                onCopyMnemonic = { copyToClipboard("Mnemonic", hit.mnemonic) },
                                onCopyAddress = { copyToClipboard("Address", hit.address) },
                                onOpenEtherscan = { openEtherscan(hit.address) }
                            )
                        }
                    }
                }
            }
        }

        if (showSettingsDialog) {
            SettingsDialog(
                currentRpc = uiState.rpcUrl,
                currentDelay = uiState.delayMs,
                currentAddressesCount = uiState.addressesPerMnemonic,
                currentConcurrency = uiState.concurrency,
                currentTokenDetection = uiState.tokenDetectionEnabled,
                onDismiss = { showSettingsDialog = false },
                onSave = { newRpc, newDelay, newAddresses, newConcurrency, newTokenDetection ->
                    viewModel.updateSettings(newRpc, newDelay, newAddresses, newConcurrency, newTokenDetection)
                    showSettingsDialog = false
                    Toast.makeText(context, "Settings updated", Toast.LENGTH_SHORT).show()
                },
                onTestRpc = { testUrl, callback ->
                    viewModel.testRpc(testUrl, callback)
                }
            )
        }

        if (showClearConfirm) {
            AlertDialog(
                onDismissRequest = { showClearConfirm = false },
                title = { Text("Clear Discovered Wallets?") },
                text = { Text("This will permanently remove all ${hits.size} saved wallet discoveries from device storage.") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.clearHits()
                            showClearConfirm = false
                            Toast.makeText(context, "History cleared", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.testTag("confirm_clear_button")
                    ) {
                        Text("Clear All", color = CrimsonDanger)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showClearConfirm = false }) {
                        Text("Cancel")
                    }
                }
            )
        }

        singleTestModalText?.let { text ->
            AlertDialog(
                onDismissRequest = { singleTestModalText = null },
                icon = { Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EmeraldSuccess) },
                title = { Text("Single Phrase Test") },
                text = {
                    Text(
                        text = text,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                },
                confirmButton = {
                    TextButton(onClick = { singleTestModalText = null }) {
                        Text("Close")
                    }
                }
            )
        }
    }

    @Composable
    private fun StrategySelectorCard(
        selectedStrategy: PhraseStrategy,
        tokenDetectionEnabled: Boolean,
        onSelectStrategy: (PhraseStrategy) -> Unit,
        onToggleTokenDetection: () -> Unit
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("strategy_selector_card"),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "PHRASE STRATEGY",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    val tokenColor = if (tokenDetectionEnabled) EmeraldSuccess else MaterialTheme.colorScheme.outline
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(onClick = onToggleTokenDetection)
                            .testTag("token_toggle_pill"),
                        color = tokenColor.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, tokenColor.copy(alpha = 0.45f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Token,
                                contentDescription = "Toggle ERC-20 token detection",
                                tint = tokenColor,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (tokenDetectionEnabled) "ERC-20 ON (${Config.DEFAULT_TOKENS.size})" else "ERC-20 OFF",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = tokenColor
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(PhraseStrategy.entries, key = { it.id }) { strategy ->
                        val isSelected = strategy == selectedStrategy
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSelectStrategy(strategy) },
                            modifier = Modifier.testTag("strategy_chip_${strategy.id}"),
                            label = {
                                Text(
                                    text = strategy.shortLabel,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                                selectedLabelColor = MaterialTheme.colorScheme.primary
                            )
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))

                Text(
                    text = "${selectedStrategy.label}: ${selectedStrategy.description}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 14.sp,
                    modifier = Modifier.testTag("strategy_description")
                )
            }
        }
    }

    @Composable
    private fun BackgroundServiceBanner(
        uiState: ScannerUiState,
        notificationsDisabled: Boolean
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("bg_service_banner"),
            color = EmeraldSuccess.copy(alpha = 0.10f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, EmeraldSuccess.copy(alpha = 0.35f))
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Bolt,
                            contentDescription = null,
                            tint = EmeraldSuccess,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        val modeTag = if (uiState.tokenDetectionEnabled) "+ERC20" else "ETH"
                        Text(
                            text = "${stringResource(R.string.bg_service_active)} (${uiState.concurrency}x • $modeTag)",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = EmeraldSuccess
                        )
                    }
                    Text(
                        text = "Runs until stopped here",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (notificationsDisabled) {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.NotificationsOff,
                            contentDescription = null,
                            tint = AmberWarning,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.bg_notification_hint),
                            fontSize = 10.sp,
                            color = AmberWarning,
                            lineHeight = 13.sp
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun StatusPill(running: Boolean, status: String) {
        val isThrottled = status.contains("throttled", ignoreCase = true)
        val pillColor = when {
            isThrottled -> AmberWarning
            running -> EmeraldSuccess
            else -> MaterialTheme.colorScheme.outline
        }

        val infiniteTransition = rememberInfiniteTransition(label = "pulse")
        val alpha by infiniteTransition.animateFloat(
            initialValue = 0.4f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(800),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pulse_alpha"
        )

        Row(
            modifier = Modifier
                .background(pillColor.copy(alpha = 0.15f), RoundedCornerShape(16.dp))
                .border(1.dp, pillColor.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .testTag("status_pill"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(pillColor)
                    .alpha(if (running) alpha else 0.8f)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = when {
                    isThrottled -> "THROTTLED"
                    running -> "SCANNING"
                    else -> "IDLE"
                },
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = pillColor
            )
        }
    }

    @Composable
    private fun MetricsRow(
        uiState: ScannerUiState,
        hitsCount: Int
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MetricCard(
                modifier = Modifier.weight(1f),
                label = "TESTED",
                value = String.format(Locale.US, "%,d", uiState.tried),
                color = MaterialTheme.colorScheme.primary
            )
            MetricCard(
                modifier = Modifier.weight(1f),
                label = "SPEED",
                value = String.format(Locale.US, "%.1f/s", uiState.perSecond),
                color = MaterialTheme.colorScheme.primary
            )
            MetricCard(
                modifier = Modifier.weight(1f),
                label = "HITS",
                value = hitsCount.toString(),
                color = if (hitsCount > 0) EmeraldSuccess else MaterialTheme.colorScheme.onSurfaceVariant
            )
            MetricCard(
                modifier = Modifier.weight(1f),
                label = "WORKERS",
                value = "${uiState.concurrency}x",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    @Composable
    private fun MetricCard(
        modifier: Modifier = Modifier,
        label: String,
        value: String,
        color: Color
    ) {
        Card(
            modifier = modifier,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = label,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = value,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    @Composable
    private fun CurrentPhraseBox(
        phrase: String,
        address: String,
        running: Boolean,
        status: String,
        strategy: PhraseStrategy,
        tokenDetectionEnabled: Boolean,
        onCopy: () -> Unit
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(
                width = 1.dp,
                color = if (running) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
            )
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "LIVE SEED PHRASE",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = if (tokenDetectionEnabled) "${strategy.shortLabel} + ERC20" else strategy.shortLabel,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (phrase.isNotEmpty()) {
                        IconButton(
                            onClick = onCopy,
                            modifier = Modifier
                                .size(32.dp)
                                .testTag("copy_current_phrase_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy phrase",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))

                if (phrase.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                RoundedCornerShape(8.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Tap 'Start Scan' to begin continuous background scanning",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                } else {
                    val words = phrase.split(" ")
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(8.dp)
                            )
                            .padding(8.dp)
                    ) {
                        val chunked = words.chunked(4)
                        chunked.forEachIndexed { rowIndex, rowWords ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                rowWords.forEachIndexed { colIndex, word ->
                                    val index = rowIndex * 4 + colIndex + 1
                                    WordChip(index = index, word = word, modifier = Modifier.weight(1f))
                                }
                            }
                            if (rowIndex < chunked.size - 1) {
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                if (address.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "ETH: ",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = address,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))

                Text(
                    text = "Status: $status",
                    fontSize = 11.sp,
                    color = when {
                        status.contains("HIT", ignoreCase = true) -> EmeraldSuccess
                        status.contains("throttled", ignoreCase = true) -> AmberWarning
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }

    @Composable
    private fun WordChip(index: Int, word: String, modifier: Modifier = Modifier) {
        Surface(
            modifier = modifier,
            color = MaterialTheme.colorScheme.background.copy(alpha = 0.6f),
            shape = RoundedCornerShape(4.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$index.",
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.width(2.dp))
                Text(
                    text = word,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    @Composable
    private fun ControlButtons(
        running: Boolean,
        onToggleScan: () -> Unit,
        onSingleTest: () -> Unit,
        onClear: () -> Unit
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onToggleScan,
                modifier = Modifier
                    .weight(1.8f)
                    .height(48.dp)
                    .testTag("toggle_scan_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (running) CrimsonDanger else EmeraldSuccess,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(
                    imageVector = if (running) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (running) "Stop Scan" else "Start Scan",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }

            OutlinedButton(
                onClick = onSingleTest,
                modifier = Modifier
                    .weight(1.2f)
                    .height(48.dp)
                    .testTag("single_test_button"),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("Test 1", fontSize = 13.sp)
            }

            OutlinedButton(
                onClick = onClear,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("clear_history_button"),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Clear",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    @Composable
    private fun EmptyHitsCard(tokenDetectionEnabled: Boolean) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
            ),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Default.VpnKey,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.size(36.dp)
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "No Funded Wallets Found Yet",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                val tokenText = if (tokenDetectionEnabled) {
                    "or ERC-20 token balance > 0 (USDT, USDC, WBTC, WETH, DAI, LINK)"
                } else {
                    "(enable ERC-20 detection to also scan token balances)"
                }
                Text(
                    text = "Switch between 128-Bit Random and Low-Entropy strategies above. Any address with ETH balance > 0, tx nonce > 0, $tokenText registers here automatically.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    lineHeight = 16.sp
                )
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun HitCard(
        hit: Hit,
        onCopyMnemonic: () -> Unit,
        onCopyAddress: () -> Unit,
        onOpenEtherscan: () -> Unit
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("hit_card_${hit.address}"),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, EmeraldSuccess.copy(alpha = 0.5f))
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(EmeraldSuccess)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (hit.tokenHoldings.isNotEmpty() && hit.balanceWei == "0") {
                                "TOKEN WALLET HIT"
                            } else {
                                "DISCOVERED WALLET"
                            },
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = EmeraldSuccess
                        )
                        if (hit.strategyLabel.isNotEmpty()) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = hit.strategyLabel,
                                    fontSize = 9.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }

                    Text(
                        text = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(hit.timestamp)),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(6.dp)
                        )
                        .padding(8.dp)
                ) {
                    Text(
                        text = hit.mnemonic,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Spacer(Modifier.height(8.dp))

                Text(
                    text = hit.address,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "ETH: ${Rpc.formatWeiToEth(hit.balanceWei)} (${hit.balanceWei} wei)",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Tx Nonce: ${hit.nonce}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (hit.tokenHoldings.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        hit.tokenHoldings.forEach { token ->
                            Surface(
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                                )
                            ) {
                                Text(
                                    text = Rpc.formatTokenAmount(
                                        token.rawBalance,
                                        token.decimals,
                                        token.symbol
                                    ),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onCopyMnemonic,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy Phrase", fontSize = 11.sp)
                    }

                    Spacer(Modifier.width(6.dp))

                    OutlinedButton(
                        onClick = onCopyAddress,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Address", fontSize = 11.sp)
                    }

                    Spacer(Modifier.width(6.dp))

                    IconButton(
                        onClick = onOpenEtherscan,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.OpenInBrowser,
                            contentDescription = "View on Etherscan",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SettingsDialog(
        currentRpc: String,
        currentDelay: Long,
        currentAddressesCount: Int,
        currentConcurrency: Int,
        currentTokenDetection: Boolean,
        onDismiss: () -> Unit,
        onSave: (String, Long, Int, Int, Boolean) -> Unit,
        onTestRpc: (String, (Boolean, String) -> Unit) -> Unit
    ) {
        var selectedRpc by remember { mutableStateOf(currentRpc) }
        var customRpcText by remember { mutableStateOf(currentRpc) }
        var selectedDelay by remember { mutableStateOf(currentDelay) }
        var selectedAddresses by remember { mutableStateOf(currentAddressesCount) }
        var selectedConcurrency by remember { mutableStateOf(currentConcurrency) }
        var tokenDetection by remember { mutableStateOf(currentTokenDetection) }

        var testMessage by remember { mutableStateOf<String?>(null) }
        var isTesting by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Settings, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Scanner Settings")
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 4.dp)
                ) {
                    Text(
                        text = "Ethereum JSON-RPC Endpoint",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(6.dp))

                    Config.PRESET_RPCS.forEach { (name, url) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedRpc = url
                                    customRpcText = url
                                    testMessage = null
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = (selectedRpc == url),
                                onClick = {
                                    selectedRpc = url
                                    customRpcText = url
                                    testMessage = null
                                }
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(text = name, fontSize = 13.sp)
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    OutlinedTextField(
                        value = customRpcText,
                        onValueChange = {
                            customRpcText = it
                            selectedRpc = it
                            testMessage = null
                        },
                        label = { Text("RPC URL") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rpc_url_input"),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                        singleLine = true
                    )

                    Spacer(Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                isTesting = true
                                testMessage = "Testing RPC connection..."
                                onTestRpc(customRpcText) { _, msg ->
                                    isTesting = false
                                    testMessage = msg
                                }
                            },
                            enabled = !isTesting && customRpcText.isNotBlank(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier
                                .height(36.dp)
                                .testTag("test_rpc_button")
                        ) {
                            Text(if (isTesting) "Testing..." else "Test RPC Connection", fontSize = 12.sp)
                        }
                    }

                    testMessage?.let { msg ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = msg,
                            fontSize = 11.sp,
                            color = if (msg.contains("Connected", ignoreCase = true)) EmeraldSuccess else AmberWarning
                        )
                    }

                    HorizontalDivider(Modifier.padding(vertical = 12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Detect ERC-20 Token Balances",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            )
                            Text(
                                text = Config.DEFAULT_TOKENS.joinToString(", ") { it.symbol },
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = tokenDetection,
                            onCheckedChange = { tokenDetection = it },
                            modifier = Modifier.testTag("token_detection_switch")
                        )
                    }

                    HorizontalDivider(Modifier.padding(vertical = 12.dp))

                    Text(
                        text = "Parallel Background Workers",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(6.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Config.CONCURRENCY_OPTIONS.forEach { workers ->
                            FilterChip(
                                selected = selectedConcurrency == workers,
                                onClick = { selectedConcurrency = workers },
                                label = { Text("${workers}x", fontSize = 11.sp) }
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    Text(
                        text = "Throttle Delay Per Worker",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(6.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0L to "0ms", 100L to "100ms", 250L to "250ms", 500L to "500ms").forEach { (d, label) ->
                            FilterChip(
                                selected = selectedDelay == d,
                                onClick = { selectedDelay = d },
                                label = { Text(label, fontSize = 11.sp) }
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    Text(
                        text = "Addresses Probed Per Mnemonic (Batched)",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(6.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3, 5).forEach { count ->
                            FilterChip(
                                selected = selectedAddresses == count,
                                onClick = { selectedAddresses = count },
                                label = { Text("$count", fontSize = 11.sp) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSave(customRpcText.trim(), selectedDelay, selectedAddresses, selectedConcurrency, tokenDetection)
                    },
                    modifier = Modifier.testTag("save_settings_button")
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        )
    }
}
