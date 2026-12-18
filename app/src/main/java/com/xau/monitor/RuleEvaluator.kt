package com.xau.monitor

import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap

data class TriggeredAlert(
    val rule: AlertRule,
    val title: String,
    val message: String,
    val price: Double
)

class RuleEvaluator {
    private val lastTriggerBucket = ConcurrentHashMap<String, Long>()
    private val lastTriggerTimeMs = ConcurrentHashMap<String, Long>()
    private val lastSeenBucket = ConcurrentHashMap<String, Long>()
    val liveSummaries = ConcurrentHashMap<String, String>()
    val ohlc3Summaries = ConcurrentHashMap<String, String>()

    fun evaluate(
        rule: AlertRule,
        candles: List<Candle>,
        isInitialSnapshot: Boolean,
        nowMs: Long
    ): TriggeredAlert? {
        if (!rule.enabled || candles.size < 2) return null

        val curC = candles.last()
        val prevBucket = lastSeenBucket[rule.id]
        val isNewCandle = prevBucket != null && curC.openTimeMs > prevBucket
        lastSeenBucket[rule.id] = curC.openTimeMs

        val lastIdx = candles.lastIndex
        val secLeft = secondsToClose(nowMs, rule.tfMinutes)

        // Update ringkasan live & OHLC 3 candle sebelumnya
        liveSummaries[rule.id] = buildLiveSummary(rule, candles, lastIdx, secLeft)
        ohlc3Summaries[rule.id] = buildOhlc3Summary(candles)

        if (isInitialSnapshot) return null

        // Tentukan indeks candle yang dievaluasi
        val evalIdx: Int = if (rule.alertType == 0) {
            // Persilangan: 0 = Langsung Bunyi, 1 = Tunggu Candle Tutup
            if (rule.triggerMode == 1) {
                if (!isNewCandle) return null
                lastIdx - 1
            } else {
                lastIdx
            }
        } else {
            // Alert Candle: 0 = Tepat Saat Tutup, 1 = Sebelum Tutup (X Detik)
            if (rule.triggerMode == 1) {
                if (secLeft !in 1..rule.preCloseSeconds) return null
                lastIdx
            } else {
                if (!isNewCandle) return null
                lastIdx - 1
            }
        }
        if (evalIdx < 1) return null

        val targetCandle = candles[evalIdx]
        val targetBucket = targetCandle.openTimeMs

        // Cek Anti-Spam
        if (rule.antiSpamMode == 0 && lastTriggerBucket[rule.id] == targetBucket) return null
        if (rule.antiSpamMode == 1) {
            val lastMs = lastTriggerTimeMs[rule.id] ?: 0L
            if (nowMs - lastMs < rule.cooldownSeconds * 1000L) return null
        }

        val hit: Pair<String, String>? = if (rule.alertType == 0) {
            checkCross(rule, candles, evalIdx)
        } else {
            checkCandle(rule, targetCandle)
        }

        if (hit != null) {
            lastTriggerBucket[rule.id] = targetBucket
            lastTriggerTimeMs[rule.id] = nowMs
            val timingLabel = if (rule.alertType == 0) {
                if (rule.triggerMode == 1) "Candle Tutup" else "Langsung"
            } else {
                if (rule.triggerMode == 1) "Sebelum Tutup ${secLeft}d" else "Candle Tutup"
            }
            return TriggeredAlert(
                rule = rule,
                title = "[${rule.symbol} ${rule.tfLabel()}] ${hit.first}",
                message = "${hit.second} | Harga: ${fmt(targetCandle.close)} ($timingLabel)",
                price = targetCandle.close
            )
        }
        return null
    }

    private fun calcSma(candles: List<Candle>, period: Int, endIdx: Int): Double? {
        if (endIdx + 1 < period || endIdx >= candles.size) return null
        var sum = 0.0
        for (i in (endIdx - period + 1)..endIdx) sum += candles[i].close
        return sum / period
    }

    private fun checkCross(rule: AlertRule, candles: List<Candle>, idx: Int): Pair<String, String>? {
        val (pA, pB) = rule.crossPeriods()
        val prevA = calcSma(candles, pA, idx - 1) ?: return null
        val curA = calcSma(candles, pA, idx) ?: return null
        val prevB = calcSma(candles, pB, idx - 1) ?: return null
        val curB = calcSma(candles, pB, idx) ?: return null

        val crossUp = prevA <= prevB && curA > curB
        val crossDown = prevA >= prevB && curA < curB
        if (crossUp && (rule.direction == 0 || rule.direction == 1)) {
            return "CROSS NAIK: ${rule.name}" to "${rule.crossLabel()} potong ke ATAS"
        }
        if (crossDown && (rule.direction == 0 || rule.direction == 2)) {
            return "CROSS TURUN: ${rule.name}" to "${rule.crossLabel()} potong ke BAWAH"
        }
        return null
    }

    private fun checkCandle(rule: AlertRule, c: Candle): Pair<String, String>? {
        if (c.isBullish && (rule.direction == 0 || rule.direction == 1)) {
            return "CANDLE HIJAU (BULLISH)" to "${rule.name} | O:${fmt(c.open)} → C:${fmt(c.close)}"
        }
        if (c.isBearish && (rule.direction == 0 || rule.direction == 2)) {
            return "CANDLE MERAH (BEARISH)" to "${rule.name} | O:${fmt(c.open)} → C:${fmt(c.close)}"
        }
        return null
    }

    private fun buildLiveSummary(rule: AlertRule, candles: List<Candle>, lastIdx: Int, sec: Int): String {
        val cur = candles[lastIdx]
        val curColor = if (cur.isBullish) "Hijau" else if (cur.isBearish) "Merah" else "Doji"
        val base = "Harga: ${fmt(cur.close)} ($curColor) | Sisa: ${sec}d"
        return if (rule.alertType == 0) {
            val (pA, pB) = rule.crossPeriods()
            val lblA = if (pA == 4) "MA4" else "BB$pA"
            val valA = calcSma(candles, pA, lastIdx)
            val valB = calcSma(candles, pB, lastIdx)
            "$base\n$lblA: ${fmt(valA)} | Mid BB$pB: ${fmt(valB)}"
        } else {
            "$base\nBerjalan: O:${fmt(cur.open)} H:${fmt(cur.high)} L:${fmt(cur.low)} C:${fmt(cur.close)}"
        }
    }

    private fun buildOhlc3Summary(candles: List<Candle>): String {
        if (candles.size < 2) return "Belum ada data candle sebelumnya."
        val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
        val sb = StringBuilder()
        val lastClosed = candles.size - 2
        val count = minOf(3, lastClosed + 1)
        for (k in 0 until count) {
            val c = candles[lastClosed - k]
            val tag = if (c.isBullish) "🟢" else if (c.isBearish) "🔴" else "⚪"
            val tStr = sdf.format(Date(c.openTimeMs))
            sb.append("C-${k + 1} ($tStr) $tag  O:${fmt(c.open)}  H:${fmt(c.high)}  L:${fmt(c.low)}  C:${fmt(c.close)}")
            if (k < count - 1) sb.append("\n")
        }
        return sb.toString()
    }

    fun secondsToClose(nowMs: Long, tfMinutes: Int): Int {
        val tfMs = tfMinutes * 60_000L
        return ((tfMs - (nowMs % tfMs)) / 1000L).toInt()
    }

    private fun fmt(v: Double?) = if (v == null) "-" else String.format("%.3f", v).trimEnd('0').trimEnd('.')
}
