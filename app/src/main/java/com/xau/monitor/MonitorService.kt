package com.xau.monitor

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.*
import androidx.core.app.NotificationCompat
import okhttp3.OkHttpClient
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class MonitorService : Service() {
    companion object {
        const val ACTION_START = "ACTION_START"
        const val ACTION_EXIT = "ACTION_EXIT"
        const val ACTION_RELOAD_RULES = "ACTION_RELOAD_RULES"
        const val ACTION_STOP_SOUND = "ACTION_STOP_SOUND"
        const val CH_BG = "kurumi_bg_v91"; const val CH_ALERT = "kurumi_alert_v91"; const val CH_ERR = "kurumi_err_v91"

        val evaluator = RuleEvaluator()
        val feedLastUpdateMs = ConcurrentHashMap<FeedKey, Long>()
        val feedStatusText = ConcurrentHashMap<FeedKey, String>()
        @Volatile var isRunning = false
        @Volatile var statusHeader = "Belum dinyalakan (tekan OFF di kanan atas)"
    }

    private lateinit var prefs: PrefsManager
    private val handler = Handler(Looper.getMainLooper())
    private val activeFeeds = ConcurrentHashMap<FeedKey, BaseFeedClient>()
    private val watchdogAlerted = ConcurrentHashMap<FeedKey, Boolean>()
    private var rulesCache: List<AlertRule> = emptyList()

    private val sharedHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val sharedWsHttp = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var cpuLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val watchdogTicker = object : Runnable {
        override fun run() {
            if (!isRunning) return
            val nowMs = System.currentTimeMillis()
            val weekend = prefs.autoPauseWeekend && isWeekendNow()

            val activeCount = rulesCache.count { it.enabled }
            val feedCount = activeFeeds.size
            var staleFeeds = 0

            activeFeeds.keys.forEach { key ->
                if (weekend && !isCryptoSymbol(key.symbol)) {
                    feedStatusText[key] = "Jeda Akhir Pekan"
                    return@forEach
                }
                val lastMs = feedLastUpdateMs[key] ?: 0L
                if (lastMs > 0L && (nowMs - lastMs) > prefs.watchdogSeconds * 1000L) {
                    staleFeeds++
                    feedStatusText[key] = "Macet >${prefs.watchdogSeconds}d!"
                    if (watchdogAlerted[key] != true) {
                        watchdogAlerted[key] = true
                        notifyWatchdog("Feed Macet: ${key.symbol}", "Tidak ada data baru >${prefs.watchdogSeconds} detik.")
                    }
                }
            }

            statusHeader = when {
                activeCount == 0 -> "Aktif (0 alert menyala)"
                staleFeeds > 0 -> "PERINGATAN: $staleFeeds feed macet!"
                weekend -> "Mode Akhir Pekan ($activeCount alert | $feedCount feed)"
                else -> "Memantau $activeCount alert ($feedCount feed aktif)"
            }
            updateBgNotif(statusHeader)
            handler.postDelayed(this, 5000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_EXIT -> {
                stopAllFeeds()
                SoundManager.stop()
                releaseLocks()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP_SOUND -> { SoundManager.stop(); return START_STICKY }
            ACTION_RELOAD_RULES -> {
                if (isRunning) syncFeedsWithRules()
                return START_STICKY
            }
        }
        if (!isRunning) {
            isRunning = true
            acquireLocks()
            val n = buildBgNotif("Memulai Kurumi Alert v9.1...")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(1001, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(1001, n)
            syncFeedsWithRules()
            handler.post(watchdogTicker)
        }
        return START_STICKY
    }

    private fun syncFeedsWithRules() {
        rulesCache = prefs.getRules()
        val weekend = prefs.autoPauseWeekend && isWeekendNow()
        val neededKeys = rulesCache
            .filter { it.enabled }
            .filter { !(weekend && !isCryptoSymbol(it.symbol)) }
            .map { it.feedKey() }
            .toSet()

        activeFeeds.keys.toList().forEach { k ->
            if (k !in neededKeys) {
                activeFeeds.remove(k)?.stop()
                feedLastUpdateMs.remove(k)
                feedStatusText.remove(k)
                watchdogAlerted.remove(k)
            }
        }

        neededKeys.forEach { key ->
            if (!activeFeeds.containsKey(key)) {
                val client: BaseFeedClient = if (key.source == 0) {
                    SetraFeedClient(key, sharedHttp, { c, init -> onFeedCandles(key, c, init) }, { st -> feedStatusText[key] = st })
                } else {
                    TvWebSocketClient(key, sharedWsHttp, { c, init -> onFeedCandles(key, c, init) }, { st -> feedStatusText[key] = st })
                }
                activeFeeds[key] = client
                feedLastUpdateMs[key] = System.currentTimeMillis()
                client.start()
            }
        }
    }

    private fun onFeedCandles(key: FeedKey, candles: List<Candle>, isInit: Boolean) {
        val nowMs = System.currentTimeMillis()
        if (candles.isEmpty()) return
        feedLastUpdateMs[key] = nowMs
        feedStatusText[key] = "Live (${candles.size}c)"
        watchdogAlerted[key] = false

        val matchingRules = rulesCache.filter { it.enabled && it.feedKey() == key }
        var rulesModified = false
        matchingRules.forEach { rule ->
            val trig = evaluator.evaluate(rule, candles, isInit, nowMs)
            if (trig != null) {
                fireAlert(trig)
                if (rule.antiSpamMode == 2) {
                    rule.enabled = false
                    rulesModified = true
                }
            }
        }
        if (rulesModified) {
            prefs.saveRules(rulesCache)
            handler.post { syncFeedsWithRules() }
        }
    }

    private fun fireAlert(trig: TriggeredAlert) {
        val timeStr = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date())
        prefs.addHistory(AlertHistoryItem(timeStr, trig.title, trig.message))

        val isQuiet = prefs.quietHoursOn && isQuietHourNow()
        if (!isQuiet) {
            val uri = trig.rule.customSoundUri.ifBlank { prefs.defaultSoundUri }
            SoundManager.play(this, uri, prefs.useAlarmStream, prefs.vibrateOnly, trig.rule.repeatCount)
        }

        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val openAppPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopPi = PendingIntent.getService(this, 20, Intent(this, MonitorService::class.java).apply { action = ACTION_STOP_SOUND }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val builder = NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(trig.title)
            .setContentText(trig.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(trig.message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openAppPi)
            .addAction(android.R.drawable.ic_media_pause, "Matikan Suara", stopPi)

        if (prefs.shortcutUrl.startsWith("http")) {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(prefs.shortcutUrl))
            val webPi = PendingIntent.getActivity(this, 21, webIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(android.R.drawable.ic_menu_view, "Buka Chart", webPi)
        }

        nm.notify((System.currentTimeMillis() % 100000).toInt() + 2000, builder.build())
        sendTg("${trig.title}\n${trig.message}")
    }

    private fun notifyWatchdog(title: String, msg: String) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val n = NotificationCompat.Builder(this, CH_ERR)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Watchdog: $title")
            .setContentText(msg)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true).build()
        nm.notify(3001, n)
    }

    private fun isWeekendNow(): Boolean {
        val dow = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        return dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
    }

    private fun isCryptoSymbol(sym: String): Boolean {
        val u = sym.uppercase()
        return u.contains("BTC") || u.contains("ETH") || u.contains("SOL") || u.contains("XRP") || u.contains("DOGE") || u.contains("USDT") || u.contains("BINANCE")
    }

    private fun isQuietHourNow(): Boolean {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val s = prefs.quietStartHour
        val e = prefs.quietEndHour
        return if (s <= e) (h in s until e) else (h >= s || h < e)
    }

    private fun stopAllFeeds() {
        activeFeeds.values.forEach { it.stop() }
        activeFeeds.clear()
        feedLastUpdateMs.clear()
        feedStatusText.clear()
        watchdogAlerted.clear()
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        if (cpuLock == null) cpuLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KurumiV91::Cpu")
        if (cpuLock?.isHeld == false) cpuLock?.acquire()
        if (wifiLock == null) wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "KurumiV91::Wifi")
        if (wifiLock?.isHeld == false) wifiLock?.acquire()
    }

    private fun releaseLocks() {
        if (cpuLock?.isHeld == true) cpuLock?.release()
        if (wifiLock?.isHeld == true) wifiLock?.release()
    }

    private fun sendTg(text: String) {
        if (prefs.tgToken.isBlank() || prefs.tgChatId.isBlank()) return
        Thread {
            runCatching {
                (URL("https://api.telegram.org/bot${prefs.tgToken}/sendMessage?chat_id=${prefs.tgChatId}&text=${URLEncoder.encode(text, "UTF-8")}").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000; responseCode; disconnect()
                }
            }
        }.start()
    }

    private fun updateBgNotif(txt: String) = (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(1001, buildBgNotif(txt))

    private fun buildBgNotif(txt: String): Notification {
        val openPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopPi = PendingIntent.getService(this, 10, Intent(this, MonitorService::class.java).apply { action = ACTION_STOP_SOUND }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val exPi = PendingIntent.getService(this, 11, Intent(this, MonitorService::class.java).apply { action = ACTION_EXIT }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CH_BG)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Kurumi Alert v9.1 (Full Native)")
            .setContentText(txt).setOngoing(true).setContentIntent(openPi)
            .addAction(android.R.drawable.ic_media_pause, "Stop Suara", stopPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Matikan", exPi).build()
    }

    private fun createChannels() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH_BG, "Sesi Background", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Sinyal Alert", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null); enableVibration(true) })
        nm.createNotificationChannel(NotificationChannel(CH_ERR, "Watchdog Koneksi", NotificationManager.IMPORTANCE_HIGH))
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacks(watchdogTicker)
        stopAllFeeds()
        releaseLocks()
        SoundManager.stop()
        super.onDestroy()
    }
    override fun onBind(i: Intent?): IBinder? = null
}
