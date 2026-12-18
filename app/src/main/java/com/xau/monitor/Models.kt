package com.xau.monitor

import org.json.JSONObject
import java.util.UUID

data class Candle(
    val openTimeMs: Long,
    var open: Double,
    var high: Double,
    var low: Double,
    var close: Double
) {
    val isBullish: Boolean get() = close > open
    val isBearish: Boolean get() = close < open
}

data class FeedKey(
    val source: Int, // 0 = Setra.id MT5, 1 = TradingView WebSocket
    val symbol: String,
    val tfMinutes: Int
)

/**
 * Aturan Alert Ringkas (v9.1)
 * source: 0 = Setra.id (MT5), 1 = TradingView (WebSocket)
 * alertType:
 *   0 = Persilangan Garis (BB Standar & MA 4)
 *   1 = Alert Candle (Hijau / Merah)
 * crossPreset (khusus alertType == 0):
 *   0 = MA 4 × Mid BB 20
 *   1 = MA 4 × Mid BB 60
 *   2 = MA 4 × Mid BB 240
 *   3 = Mid BB 20 × Mid BB 60
 *   4 = Mid BB 20 × Mid BB 240
 *   5 = Mid BB 60 × Mid BB 240
 * direction:
 *   0 = Keduanya
 *   1 = Naik / Candle Hijau (Bullish)
 *   2 = Turun / Candle Merah (Bearish)
 * triggerMode:
 *   Untuk Persilangan (0): 0 = Langsung Bunyi, 1 = Tunggu Candle Tutup
 *   Untuk Candle (1):      0 = Tepat Saat Tutup, 1 = Sebelum Tutup (X Detik)
 * antiSpamMode:
 *   0 = Sekali per Candle
 *   1 = Jeda Waktu (Istirahat)
 *   2 = Sekali Bunyi Lalu Mati
 * repeatCount: 0 = Terus-menerus, >0 = Putar X kali
 */
data class AlertRule(
    val id: String = UUID.randomUUID().toString(),
    var name: String = "MA 4 × Mid BB 20",
    var enabled: Boolean = true,
    var source: Int = 0,
    var symbol: String = "XAU/USD",
    var tfMinutes: Int = 5,
    var alertType: Int = 0,
    var crossPreset: Int = 0,
    var direction: Int = 0,
    var triggerMode: Int = 0,
    var preCloseSeconds: Int = 10,
    var antiSpamMode: Int = 0,
    var cooldownSeconds: Int = 60,
    var customSoundUri: String = "",
    var repeatCount: Int = 0
) {
    fun feedKey(): FeedKey = FeedKey(source, symbol.trim().uppercase(), tfMinutes.coerceAtLeast(1))
    fun sourceLabel(): String = if (source == 0) "Setra.id" else "TradingView"

    fun tfLabel(): String = when (tfMinutes) {
        60 -> "H1"
        240 -> "H4"
        1440 -> "D1"
        else -> "M$tfMinutes"
    }

    fun crossPeriods(): Pair<Int, Int> = when (crossPreset) {
        0 -> 4 to 20
        1 -> 4 to 60
        2 -> 4 to 240
        3 -> 20 to 60
        4 -> 20 to 240
        5 -> 60 to 240
        else -> 4 to 20
    }

    fun crossLabel(): String = when (crossPreset) {
        0 -> "MA 4 × Mid BB 20"
        1 -> "MA 4 × Mid BB 60"
        2 -> "MA 4 × Mid BB 240"
        3 -> "Mid BB 20 × Mid BB 60"
        4 -> "Mid BB 20 × Mid BB 240"
        5 -> "Mid BB 60 × Mid BB 240"
        else -> "MA 4 × Mid BB 20"
    }

    fun summaryText(): String {
        val rep = if (repeatCount <= 0) "Bunyi: Terus" else "Bunyi: ${repeatCount}x"
        return if (alertType == 0) {
            val dirStr = when (direction) { 1 -> "Naik Saja"; 2 -> "Turun Saja"; else -> "Naik & Turun" }
            val trigStr = if (triggerMode == 1) "Tunggu Tutup" else "Langsung Bunyi"
            "${sourceLabel()} • $symbol • ${tfLabel()}\n${crossLabel()} | $dirStr | $trigStr | $rep"
        } else {
            val dirStr = when (direction) { 1 -> "Candle Hijau (Bullish)"; 2 -> "Candle Merah (Bearish)"; else -> "Hijau & Merah" }
            val trigStr = if (triggerMode == 1) "Sebelum Tutup ${preCloseSeconds}d" else "Saat Candle Tutup"
            "${sourceLabel()} • $symbol • ${tfLabel()}\n$dirStr | $trigStr | $rep"
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("enabled", enabled)
        .put("source", source)
        .put("symbol", symbol)
        .put("tfMinutes", tfMinutes)
        .put("alertType", alertType)
        .put("crossPreset", crossPreset)
        .put("direction", direction)
        .put("triggerMode", triggerMode)
        .put("preCloseSeconds", preCloseSeconds)
        .put("antiSpamMode", antiSpamMode)
        .put("cooldownSeconds", cooldownSeconds)
        .put("customSoundUri", customSoundUri)
        .put("repeatCount", repeatCount)

    companion object {
        fun fromJson(o: JSONObject): AlertRule = AlertRule(
            id = o.optString("id", UUID.randomUUID().toString()),
            name = o.optString("name", "Alert"),
            enabled = o.optBoolean("enabled", true),
            source = o.optInt("source", 0),
            symbol = o.optString("symbol", "XAU/USD"),
            tfMinutes = o.optInt("tfMinutes", 5).coerceAtLeast(1),
            alertType = o.optInt("alertType", 0).coerceIn(0, 1),
            crossPreset = o.optInt("crossPreset", 0).coerceIn(0, 5),
            direction = o.optInt("direction", 0).coerceIn(0, 2),
            triggerMode = o.optInt("triggerMode", 0).coerceIn(0, 1),
            preCloseSeconds = o.optInt("preCloseSeconds", 10).coerceAtLeast(1),
            antiSpamMode = o.optInt("antiSpamMode", 0).coerceIn(0, 2),
            cooldownSeconds = o.optInt("cooldownSeconds", 60).coerceAtLeast(5),
            customSoundUri = o.optString("customSoundUri", ""),
            repeatCount = o.optInt("repeatCount", 0).coerceAtLeast(0)
        )
    }
}

data class AlertHistoryItem(
    val timeStr: String,
    val title: String,
    val detail: String
) {
    fun toJson(): JSONObject = JSONObject().put("t", timeStr).put("title", title).put("d", detail)
    companion object {
        fun fromJson(o: JSONObject) = AlertHistoryItem(o.optString("t", ""), o.optString("title", ""), o.optString("d", ""))
    }
}
