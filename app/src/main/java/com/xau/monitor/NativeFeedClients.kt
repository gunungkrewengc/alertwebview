package com.xau.monitor

import android.os.Handler
import android.os.Looper
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.TreeMap
import kotlin.random.Random

interface BaseFeedClient {
    fun start()
    fun stop()
}

// === 1. SETRA.ID MT5 NATIVE CLIENT (/api/md/candles) ===
class SetraFeedClient(
    private val key: FeedKey,
    private val sharedHttp: OkHttpClient,
    private val onCandles: (List<Candle>, Boolean) -> Unit,
    private val onStatus: (String) -> Unit
) : BaseFeedClient {
    private val handler = Handler(Looper.getMainLooper())
    private val candleMap = TreeMap<Long, Candle>()
    @Volatile private var active = false
    @Volatile private var receivedInit = false
    @Volatile private var inFlight = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!active) return
            if (!inFlight) fetchCandles()
            handler.postDelayed(this, 1500L)
        }
    }

    override fun start() {
        stop()
        active = true
        receivedInit = false
        synchronized(candleMap) { candleMap.clear() }
        onStatus("Memuat Setra.id (${key.symbol})...")
        handler.post(pollRunnable)
    }

    override fun stop() {
        active = false
        handler.removeCallbacks(pollRunnable)
    }

    private fun mapSetraTf(tfMin: Int): String = when (tfMin) {
        60 -> "1h"
        240 -> "4h"
        1440 -> "1d"
        else -> "${tfMin}m"
    }

    private fun fetchCandles() {
        inFlight = true
        val limit = if (!receivedInit) 300 else 50
        val symEnc = URLEncoder.encode(key.symbol, "UTF-8")
        val tfStr = mapSetraTf(key.tfMinutes)
        val url = "https://setra.id/api/md/candles?symbol=$symEnc&tf=$tfStr&limit=$limit"
        val req = Request.Builder().url(url).header("User-Agent", "KurumiAlert/9.1").build()

        sharedHttp.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: java.io.IOException) {
                inFlight = false
                if (active) onStatus("Setra.id retry...")
            }

            override fun onResponse(call: Call, response: Response) {
                inFlight = false
                if (!active) { response.close(); return }
                val body = runCatching { response.body?.string() }.getOrNull()
                response.close()
                if (body.isNullOrBlank()) return

                runCatching {
                    val obj = JSONObject(body)
                    if (!obj.optBoolean("ok", false)) return
                    val arr = obj.optJSONArray("data") ?: return
                    var updated = false
                    synchronized(candleMap) {
                        for (i in 0 until arr.length()) {
                            val c = arr.optJSONObject(i) ?: continue
                            val t = c.optLong("t", 0L)
                            if (t <= 0L) continue
                            val o = c.optDouble("o", Double.NaN)
                            val h = c.optDouble("h", Double.NaN)
                            val l = c.optDouble("l", Double.NaN)
                            val cl = c.optDouble("c", Double.NaN)
                            if (o.isNaN() || cl.isNaN()) continue
                            candleMap[t] = Candle(t, o, h, l, cl)
                            updated = true
                        }
                        while (candleMap.size > 350) candleMap.remove(candleMap.firstKey())
                    }
                    if (updated) {
                        val snap = synchronized(candleMap) { candleMap.values.toList() }
                        val isInit = !receivedInit
                        receivedInit = true
                        onCandles(snap, isInit)
                    }
                }
            }
        })
    }
}

// === 2. TRADINGVIEW WEBSOCKET NATIVE CLIENT ===
class TvWebSocketClient(
    private val key: FeedKey,
    private val sharedWsHttp: OkHttpClient,
    private val onCandles: (List<Candle>, Boolean) -> Unit,
    private val onStatus: (String) -> Unit
) : BaseFeedClient {
    private val handler = Handler(Looper.getMainLooper())
    private val candleMap = TreeMap<Long, Candle>()
    private var ws: WebSocket? = null
    @Volatile private var active = false
    @Volatile private var receivedInit = false

    private val reconnectRunnable = Runnable { if (active) openSocket() }

    override fun start() {
        stop()
        active = true
        receivedInit = false
        synchronized(candleMap) { candleMap.clear() }
        openSocket()
    }

    override fun stop() {
        active = false
        handler.removeCallbacks(reconnectRunnable)
        runCatching { ws?.close(1000, "Stopped") }
        ws = null
    }

    private fun openSocket() {
        if (!active) return
        handler.removeCallbacks(reconnectRunnable)
        onStatus("Menyambung TV (${key.symbol})...")

        val req = Request.Builder()
            .url("wss://data.tradingview.com/socket.io/websocket")
            .header("Origin", "https://www.tradingview.com")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36")
            .build()

        ws = sharedWsHttp.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!active) { webSocket.close(1000, "Inactive"); return }
                val cs = "cs_" + randomChars(12)
                val tfStr = when (key.tfMinutes) { 1440 -> "1D"; 10080 -> "1W"; else -> key.tfMinutes.toString() }
                val symJson = JSONObject()
                    .put("symbol", key.symbol)
                    .put("adjustment", "splits")
                    .put("session", "regular")
                    .toString()

                sendPacket(webSocket, "set_auth_token", JSONArray().put("unauthorized_user_token"))
                sendPacket(webSocket, "chart_create_session", JSONArray().put(cs).put(""))
                sendPacket(webSocket, "resolve_symbol", JSONArray().put(cs).put("sds_sym_1").put("=$symJson"))
                sendPacket(webSocket, "create_series", JSONArray().put(cs).put("sds_1").put("s1").put("sds_sym_1").put(tfStr).put(300).put(""))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!active) return
                parseFrames(webSocket, text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!active) return
                onStatus("TV putus, sambung ulang...")
                handler.postDelayed(reconnectRunnable, 4000L)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!active) return
                handler.postDelayed(reconnectRunnable, 4000L)
            }
        })
    }

    private fun parseFrames(webSocket: WebSocket, raw: String) {
        var idx = 0
        val len = raw.length
        while (idx < len) {
            if (!raw.startsWith("~m~", idx)) break
            val lenStart = idx + 3
            val lenEnd = raw.indexOf("~m~", lenStart)
            if (lenEnd == -1) break
            val payloadLen = raw.substring(lenStart, lenEnd).toIntOrNull() ?: break
            val payloadStart = lenEnd + 3
            val payloadEnd = (payloadStart + payloadLen).coerceAtMost(len)
            val payload = raw.substring(payloadStart, payloadEnd)
            idx = payloadEnd

            if (payload.startsWith("~h~")) webSocket.send("~m~${payload.length}~m~$payload")
            else if (payload.startsWith("{")) handleJson(payload)
        }
    }

    private fun handleJson(jsonStr: String) {
        runCatching {
            val obj = JSONObject(jsonStr)
            val m = obj.optString("m", "")
            if (m == "timescale_update" || m == "du") {
                val p = obj.optJSONArray("p") ?: return
                if (p.length() < 2) return
                val sds = p.optJSONObject(1)?.optJSONObject("sds_1") ?: return
                val bars = sds.optJSONArray("s") ?: return
                var updated = false
                synchronized(candleMap) {
                    for (i in 0 until bars.length()) {
                        val v = bars.optJSONObject(i)?.optJSONArray("v") ?: continue
                        if (v.length() >= 5) {
                            val tSec = v.optDouble(0, 0.0).toLong()
                            if (tSec <= 0L) continue
                            val o = v.optDouble(1, Double.NaN)
                            val h = v.optDouble(2, Double.NaN)
                            val l = v.optDouble(3, Double.NaN)
                            val c = v.optDouble(4, Double.NaN)
                            if (o.isNaN() || c.isNaN()) continue
                            candleMap[tSec * 1000L] = Candle(tSec * 1000L, o, h, l, c)
                            updated = true
                        }
                    }
                    while (candleMap.size > 350) candleMap.remove(candleMap.firstKey())
                }
                if (updated) {
                    val snap = synchronized(candleMap) { candleMap.values.toList() }
                    val isInit = !receivedInit
                    receivedInit = true
                    onCandles(snap, isInit)
                }
            } else if (m == "symbol_error") {
                onStatus("Simbol '${key.symbol}' tidak ditemukan!")
            }
        }
    }

    private fun sendPacket(ws: WebSocket, method: String, params: JSONArray) {
        val msg = JSONObject().put("m", method).put("p", params).toString()
        ws.send("~m~${msg.length}~m~$msg")
    }

    private fun randomChars(count: Int): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        return (1..count).map { chars[Random.nextInt(chars.length)] }.joinToString("")
    }
}
