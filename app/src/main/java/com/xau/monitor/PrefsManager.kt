package com.xau.monitor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class PrefsManager(context: Context) {
    private val prefs = context.getSharedPreferences("kurumi_alert_v91_prefs", Context.MODE_PRIVATE)

    var defaultSoundUri: String
        get() = prefs.getString("default_sound_uri", "") ?: ""
        set(v) = prefs.edit().putString("default_sound_uri", v).apply()

    var useAlarmStream: Boolean
        get() = prefs.getBoolean("use_alarm_stream", true)
        set(v) = prefs.edit().putBoolean("use_alarm_stream", v).apply()

    var vibrateOnly: Boolean
        get() = prefs.getBoolean("vibrate_only", false)
        set(v) = prefs.edit().putBoolean("vibrate_only", v).apply()

    var watchdogSeconds: Int
        get() = prefs.getInt("watchdog_sec", 60)
        set(v) = prefs.edit().putInt("watchdog_sec", v.coerceAtLeast(20)).apply()

    var autoPauseWeekend: Boolean
        get() = prefs.getBoolean("auto_pause_weekend", true)
        set(v) = prefs.edit().putBoolean("auto_pause_weekend", v).apply()

    var quietHoursOn: Boolean
        get() = prefs.getBoolean("quiet_hours_on", false)
        set(v) = prefs.edit().putBoolean("quiet_hours_on", v).apply()

    var quietStartHour: Int
        get() = prefs.getInt("quiet_start_hour", 23)
        set(v) = prefs.edit().putInt("quiet_start_hour", v.coerceIn(0, 23)).apply()

    var quietEndHour: Int
        get() = prefs.getInt("quiet_end_hour", 5)
        set(v) = prefs.edit().putInt("quiet_end_hour", v.coerceIn(0, 23)).apply()

    var shortcutUrl: String
        get() = prefs.getString("shortcut_url", "https://setra.id/member/chart") ?: "https://setra.id/member/chart"
        set(v) = prefs.edit().putString("shortcut_url", v.trim()).apply()

    var tgToken: String
        get() = prefs.getString("tg_token", "") ?: ""
        set(v) = prefs.edit().putString("tg_token", v.trim()).apply()

    var tgChatId: String
        get() = prefs.getString("tg_chat_id", "") ?: ""
        set(v) = prefs.edit().putString("tg_chat_id", v.trim()).apply()

    fun getRules(): MutableList<AlertRule> {
        val raw = prefs.getString("rules_json", null)
        val list = mutableListOf<AlertRule>()
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) list.add(AlertRule.fromJson(arr.getJSONObject(i)))
            }
        }
        if (list.isEmpty() && !prefs.getBoolean("rules_initialized", false)) {
            list.add(
                AlertRule(
                    name = "MA 4 × Mid BB 20",
                    enabled = true,
                    source = 0,
                    symbol = "XAU/USD",
                    tfMinutes = 5,
                    alertType = 0,
                    crossPreset = 0
                )
            )
            prefs.edit().putBoolean("rules_initialized", true).apply()
            saveRules(list)
        }
        return list
    }

    fun saveRules(list: List<AlertRule>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("rules_json", arr.toString()).putBoolean("rules_initialized", true).apply()
    }

    fun getHistory(): MutableList<AlertHistoryItem> {
        val raw = prefs.getString("history_json", null)
        val list = mutableListOf<AlertHistoryItem>()
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) list.add(AlertHistoryItem.fromJson(arr.getJSONObject(i)))
            }
        }
        return list
    }

    fun addHistory(item: AlertHistoryItem) {
        val list = getHistory()
        list.add(0, item)
        while (list.size > 100) list.removeAt(list.lastIndex)
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("history_json", arr.toString()).apply()
    }

    fun clearHistory() = prefs.edit().remove("history_json").apply()

    fun exportAllJson(): String {
        val root = JSONObject()
        root.put("version", 91)
        root.put("defaultSoundUri", defaultSoundUri)
        root.put("useAlarmStream", useAlarmStream)
        root.put("vibrateOnly", vibrateOnly)
        root.put("watchdogSeconds", watchdogSeconds)
        root.put("autoPauseWeekend", autoPauseWeekend)
        root.put("quietHoursOn", quietHoursOn)
        root.put("quietStartHour", quietStartHour)
        root.put("quietEndHour", quietEndHour)
        root.put("shortcutUrl", shortcutUrl)
        root.put("tgToken", tgToken)
        root.put("tgChatId", tgChatId)
        val arr = JSONArray()
        getRules().forEach { arr.put(it.toJson()) }
        root.put("rules", arr)
        return root.toString(2)
    }

    fun importAllJson(jsonStr: String): Boolean = runCatching {
        val root = JSONObject(jsonStr)
        if (root.has("defaultSoundUri")) defaultSoundUri = root.optString("defaultSoundUri", "")
        if (root.has("useAlarmStream")) useAlarmStream = root.optBoolean("useAlarmStream", true)
        if (root.has("vibrateOnly")) vibrateOnly = root.optBoolean("vibrateOnly", false)
        if (root.has("watchdogSeconds")) watchdogSeconds = root.optInt("watchdogSeconds", 60)
        if (root.has("autoPauseWeekend")) autoPauseWeekend = root.optBoolean("autoPauseWeekend", true)
        if (root.has("quietHoursOn")) quietHoursOn = root.optBoolean("quietHoursOn", false)
        if (root.has("quietStartHour")) quietStartHour = root.optInt("quietStartHour", 23)
        if (root.has("quietEndHour")) quietEndHour = root.optInt("quietEndHour", 5)
        if (root.has("shortcutUrl")) shortcutUrl = root.optString("shortcutUrl", "https://setra.id/member/chart")
        if (root.has("tgToken")) tgToken = root.optString("tgToken", "")
        if (root.has("tgChatId")) tgChatId = root.optString("tgChatId", "")
        val arr = root.optJSONArray("rules")
        if (arr != null) {
            val list = mutableListOf<AlertRule>()
            for (i in 0 until arr.length()) list.add(AlertRule.fromJson(arr.getJSONObject(i)))
            saveRules(list)
        }
        true
    }.getOrDefault(false)
}
