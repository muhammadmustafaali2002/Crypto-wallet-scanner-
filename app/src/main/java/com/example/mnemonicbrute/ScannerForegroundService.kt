package com.example.mnemonicbrute

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

class ScannerForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var notificationJob: Job? = null
    private var hitObserverJob: Job? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var hitNotifCounter = 0

    override fun onCreate() {
        super.onCreate()
        ScannerEngine.ensureInitialized(this)
        createNotificationChannels()
        initLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                ScannerEngine.stopFromDashboard(this)
                releaseLocks()
                stopJobs()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val resetCounter = intent.getBooleanExtra(EXTRA_RESET_COUNTER, false)
                promoteToForeground()
                acquireLocks()
                ScannerEngine.start(this, resetCounter = resetCounter)
                startObservers()
                return START_STICKY
            }

            null -> {
                // System restarted the sticky service after process kill
                val prefs = Store.loadPrefs(this)
                if (prefs.shouldRun) {
                    promoteToForeground()
                    acquireLocks()
                    ScannerEngine.start(this, resetCounter = false)
                    startObservers()
                    return START_STICKY
                } else {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }

            else -> {
                val prefs = Store.loadPrefs(this)
                if (prefs.shouldRun) {
                    promoteToForeground()
                    acquireLocks()
                    ScannerEngine.start(this, resetCounter = false)
                    startObservers()
                    return START_STICKY
                }
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Deliberately do NOT stop scanning when swiped from Recents —
        // scanning only stops when explicitly stopped in the app dashboard.
        super.onTaskRemoved(rootIntent)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // API 34+/35 dataSync runtime limit reached while backgrounded: save progress cleanly without crashing.
        ScannerEngine.pauseForOsLifecycle(this)
        releaseLocks()
        stopJobs()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        stopSelf(startId)
    }

    override fun onDestroy() {
        stopJobs()
        releaseLocks()
        if (Store.loadPrefs(this).shouldRun) {
            ScannerEngine.pauseForOsLifecycle(this)
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground() {
        val state = ScannerEngine.uiState.value
        val hitsCount = ScannerEngine.hits.value.size
        val notification = buildOngoingNotification(state, hitsCount)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                Config.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(Config.NOTIFICATION_ID, notification)
        }
    }

    private fun startObservers() {
        if (notificationJob?.isActive != true) {
            notificationJob = serviceScope.launch {
                val manager = getSystemService(NotificationManager::class.java)
                while (isActive) {
                    delay(Config.NOTIFICATION_UPDATE_INTERVAL_MS)
                    val state = ScannerEngine.uiState.value
                    if (!state.running && !Store.loadPrefs(this@ScannerForegroundService).shouldRun) {
                        break
                    }
                    val hitsCount = ScannerEngine.hits.value.size
                    val notification = buildOngoingNotification(state, hitsCount)
                    runCatching { manager.notify(Config.NOTIFICATION_ID, notification) }
                }
            }
        }

        if (hitObserverJob?.isActive != true) {
            hitObserverJob = serviceScope.launch {
                ScannerEngine.hitEvents.collect { hit ->
                    postHitNotification(hit)
                }
            }
        }
    }

    private fun stopJobs() {
        notificationJob?.cancel()
        notificationJob = null
        hitObserverJob?.cancel()
        hitObserverJob = null
    }

    private fun initLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bip39scanner:bg_scan")
                .apply { setReferenceCounted(false) }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "bip39scanner:wifi_scan")
                .apply { setReferenceCounted(false) }
        }
    }

    private fun acquireLocks() {
        runCatching {
            if (wakeLock?.isHeld == false) wakeLock?.acquire()
        }
        runCatching {
            if (wifiLock?.isHeld == false) wifiLock?.acquire()
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val scannerChannel = NotificationChannel(
                Config.NOTIFICATION_CHANNEL_ID,
                getString(R.string.notif_channel_scanner_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_scanner_desc)
                setShowBadge(false)
            }

            val hitsChannel = NotificationChannel(
                Config.HIT_NOTIFICATION_CHANNEL_ID,
                getString(R.string.notif_channel_hits_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notif_channel_hits_desc)
                enableVibration(true)
            }

            manager.createNotificationChannel(scannerChannel)
            manager.createNotificationChannel(hitsChannel)
        }
    }

    private fun dashboardPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildOngoingNotification(state: ScannerUiState, hitsCount: Int): Notification {
        val testedFormatted = String.format(Locale.US, "%,d", state.tried)
        val speedFormatted = String.format(Locale.US, "%.1f/s", state.perSecond)
        val tokenLabel = if (state.tokenDetectionEnabled) "+ERC20" else ""
        val contentText = "$testedFormatted tested ($speedFormatted) • ${state.strategy.shortLabel}$tokenLabel • $hitsCount hits"
        val bigText = buildString {
            append(contentText)
            if (state.currentAddress.isNotEmpty()) {
                append("\nLatest: ${state.currentAddress.take(14)}...${state.currentAddress.takeLast(6)}")
            }
            append("\nTap to open dashboard to manage or stop scan.")
        }

        return NotificationCompat.Builder(this, Config.NOTIFICATION_CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_scanning_title))
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(dashboardPendingIntent())
            .build()
    }

    private fun postHitNotification(hit: Hit) {
        val manager = getSystemService(NotificationManager::class.java)
        val ethFormatted = Rpc.formatWeiToEth(hit.balanceWei)
        val tokenSummary = if (hit.tokenHoldings.isNotEmpty()) {
            " + " + hit.tokenHoldings.joinToString(", ") {
                Rpc.formatTokenAmount(it.rawBalance, it.decimals, it.symbol)
            }
        } else {
            ""
        }
        val notification = NotificationCompat.Builder(this, Config.HIT_NOTIFICATION_CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_hit_title))
            .setContentText("${hit.address.take(12)}... • $ethFormatted$tokenSummary (Nonce ${hit.nonce})")
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(dashboardPendingIntent())
            .build()
        hitNotifCounter++
        runCatching {
            manager.notify(Config.HIT_NOTIFICATION_BASE_ID + (hitNotifCounter % 50), notification)
        }
    }

    companion object {
        const val ACTION_START = "com.example.mnemonicbrute.action.START"
        const val ACTION_STOP = "com.example.mnemonicbrute.action.STOP"
        const val EXTRA_RESET_COUNTER = "extra_reset_counter"

        fun start(context: Context, resetCounter: Boolean = true) {
            val intent = Intent(context, ScannerForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESET_COUNTER, resetCounter)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            ScannerEngine.stopFromDashboard(context)
            val intent = Intent(context, ScannerForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            // Use startService when stopping so it won't hit foreground-start restrictions if already stopping
            runCatching { context.startService(intent) }
        }
    }
}
