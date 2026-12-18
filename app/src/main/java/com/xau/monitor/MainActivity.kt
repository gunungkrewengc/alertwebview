package com.xau.monitor

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.RingtoneManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsManager
    private lateinit var btnMaster: Button
    private lateinit var btnVibrate: Button
    private lateinit var statusBanner: TextView
    private lateinit var listContainer: LinearLayout

    private val expandedOhlcIds = mutableSetOf<String>()
    private var pendingSoundCallback: ((String) -> Unit)? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val uiTicker = object : Runnable {
        override fun run() {
            refreshHeaderStatus()
            renderRuleCards()
            uiHandler.postDelayed(this, 1000L)
        }
    }

    private val pickAudioFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            pendingSoundCallback?.invoke(uri.toString())
            pendingSoundCallback = null
        }
    }

    private val pickRingtone = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                res.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            else @Suppress("DEPRECATION") res.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            if (uri != null) {
                pendingSoundCallback?.invoke(uri.toString())
                pendingSoundCallback = null
            }
        }
    }

    private val exportJsonLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val ok = runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(prefs.exportAllJson().toByteArray()) }
                true
            }.getOrDefault(false)
            Toast.makeText(this, if (ok) "Backup pengaturan berhasil disimpan!" else "Gagal menyimpan backup", Toast.LENGTH_SHORT).show()
        }
    }

    private val importJsonLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching { contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
            if (!text.isNullOrBlank() && prefs.importAllJson(text)) {
                notifyServiceReload()
                renderRuleCards()
                Toast.makeText(this, "Pengaturan & daftar alert berhasil dipulihkan!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "File JSON tidak valid!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun compactBtn(label: String, bgHex: String = "#2D3748", onClick: () -> Unit): Button = Button(this).apply {
        text = label; textSize = 11f; setTextColor(Color.WHITE)
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(20, 12, 20, 12)
        background = GradientDrawable().apply { setColor(Color.parseColor(bgHex)); cornerRadius = 14f }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(5, 4, 5, 4)
        layoutParams = lp
        setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsManager(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D1117"))
        }

        // Header Judul
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 20, 24, 12)
            setBackgroundColor(Color.parseColor("#161B22"))
        }
        val titleTv = TextView(this).apply {
            text = "Kurumi Alert v9.1"
            textSize = 18f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnMaster = compactBtn("OFF", "#C53030") { toggleService() }
        header.addView(titleTv); header.addView(btnMaster)

        // Bar Tombol Cepat
        val scrollTools = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(Color.parseColor("#161B22"))
            setPadding(12, 4, 12, 12)
        }
        val toolRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnVibrate = compactBtn(if (prefs.vibrateOnly) "GETAR:ON" else "GETAR:OFF", "#4A5568") {
            prefs.vibrateOnly = !prefs.vibrateOnly
            btnVibrate.text = if (prefs.vibrateOnly) "GETAR:ON" else "GETAR:OFF"
            Toast.makeText(this, if (prefs.vibrateOnly) "Mode Getar Saja Aktif" else "Suara Alarm Aktif", Toast.LENGTH_SHORT).show()
        }
        toolRow.addView(compactBtn("STOP SUARA", "#D69E2E") { SoundManager.stop(); Toast.makeText(this, "Suara dimatikan", Toast.LENGTH_SHORT).show() })
        toolRow.addView(btnVibrate)
        toolRow.addView(compactBtn("PENGATURAN", "#2B6CB0") { showGlobalSettingsDialog() })
        toolRow.addView(compactBtn("RIWAYAT", "#2F855A") { showHistoryDialog() })
        toolRow.addView(compactBtn("BACKUP", "#553C9A") { showBackupDialog() })
        toolRow.addView(compactBtn("NO-SLEEP", "#4A5568") { requestNoSleep() })
        scrollTools.addView(toolRow)

        // Banner Status Live
        statusBanner = TextView(this).apply {
            text = "Status: Belum dinyalakan"
            textSize = 12f; setTextColor(Color.parseColor("#E2E8F0"))
            setBackgroundColor(Color.parseColor("#1F2937"))
            setPadding(24, 14, 24, 14)
        }

        // Daftar Kartu Multi-Alert
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 12, 16, 24)
        }
        val scrollList = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(listContainer)
        }

        // Tombol Tambah Alert
        val btnAdd = Button(this).apply {
            text = "+ TAMBAH ALERT BARU"
            textSize = 14f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#E91E63"))
            setPadding(24, 28, 24, 28)
            setOnClickListener { showRuleEditorDialog(null) }
        }

        root.addView(header); root.addView(scrollTools); root.addView(statusBanner); root.addView(scrollList); root.addView(btnAdd)
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        refreshHeaderStatus()
        renderRuleCards()
        uiHandler.post(uiTicker)
    }

    override fun onStop() {
        uiHandler.removeCallbacks(uiTicker)
        super.onStop()
    }

    private fun toggleService() {
        val i = Intent(this, MonitorService::class.java)
        if (MonitorService.isRunning) {
            i.action = MonitorService.ACTION_EXIT
            startService(i)
        } else {
            i.action = MonitorService.ACTION_START
            ContextCompat.startForegroundService(this, i)
        }
        uiHandler.postDelayed({ refreshHeaderStatus() }, 300)
    }

    private fun notifyServiceReload() {
        if (MonitorService.isRunning) {
            startService(Intent(this, MonitorService::class.java).apply { action = MonitorService.ACTION_RELOAD_RULES })
        }
    }

    private fun refreshHeaderStatus() {
        if (MonitorService.isRunning) {
            btnMaster.text = "ON"
            (btnMaster.background as? GradientDrawable)?.setColor(Color.parseColor("#2F855A"))
            statusBanner.text = "● ${MonitorService.statusHeader}"
        } else {
            btnMaster.text = "OFF"
            (btnMaster.background as? GradientDrawable)?.setColor(Color.parseColor("#C53030"))
            statusBanner.text = "○ Mesin OFF — Tekan tombol OFF di kanan atas untuk mulai"
        }
    }

    private fun renderRuleCards() {
        val rules = prefs.getRules()
        listContainer.removeAllViews()
        if (rules.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "Belum ada alert.\nTekan '+ TAMBAH ALERT BARU' di bawah untuk membuat alert pertama."
                setTextColor(Color.GRAY); textSize = 14f; setPadding(24, 48, 24, 48); gravity = Gravity.CENTER
            })
            return
        }

        rules.forEach { rule ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 20, 24, 18)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#161B22"))
                    setStroke(2, Color.parseColor(if (rule.enabled) "#30363D" else "#21262D"))
                    cornerRadius = 20f
                }
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.setMargins(0, 0, 0, 16)
                layoutParams = lp
            }

            val topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val nameTv = TextView(this).apply {
                text = rule.name
                textSize = 15f; setTypeface(null, Typeface.BOLD)
                setTextColor(if (rule.enabled) Color.WHITE else Color.GRAY)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val sw = Switch(this).apply {
                isChecked = rule.enabled
                setOnCheckedChangeListener { _, checked ->
                    val all = prefs.getRules()
                    all.find { it.id == rule.id }?.enabled = checked
                    prefs.saveRules(all)
                    notifyServiceReload()
                    renderRuleCards()
                }
            }
            topRow.addView(nameTv); topRow.addView(sw)

            val descTv = TextView(this).apply {
                text = rule.summaryText()
                textSize = 12f; setTextColor(Color.parseColor("#A0AEC0"))
                setPadding(0, 6, 0, 8)
            }

            val liveInfo = MonitorService.evaluator.liveSummaries[rule.id]
            val feedSt = MonitorService.feedStatusText[rule.feedKey()] ?: ""
            val liveTv = TextView(this).apply {
                text = when {
                    !rule.enabled -> "Status: Nonaktif (OFF)"
                    !MonitorService.isRunning -> "Status: Menunggu mesin ON"
                    liveInfo != null -> "$liveInfo ($feedSt)"
                    else -> "Status: ${feedSt.ifBlank { "Menyambung..." }}"
                }
                textSize = 12f
                setTextColor(Color.parseColor(if (feedSt.contains("Macet")) "#FC8181" else "#63B3ED"))
                setPadding(0, 0, 0, 8)
            }

            // Panel OHLC 3 Candle Sebelumnya (Bisa dibuka/tutup per kartu)
            val isExpanded = rule.id in expandedOhlcIds
            val ohlcToggle = TextView(this).apply {
                text = if (isExpanded) "▾ Sembunyikan OHLC 3 Candle Sebelumnya" else "▸ Lihat OHLC 3 Candle Sebelumnya"
                textSize = 11f; setTextColor(Color.parseColor("#F6AD55"))
                setPadding(0, 4, 0, 6)
                setOnClickListener {
                    if (rule.id in expandedOhlcIds) expandedOhlcIds.remove(rule.id) else expandedOhlcIds.add(rule.id)
                    renderRuleCards()
                }
            }

            val ohlcBox = TextView(this).apply {
                val ohlcText = MonitorService.evaluator.ohlc3Summaries[rule.id] ?: "Menunggu data candle..."
                text = ohlcText
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextColor(Color.parseColor("#CBD5E0"))
                setBackgroundColor(Color.parseColor("#0D1117"))
                setPadding(16, 12, 16, 12)
                visibility = if (isExpanded) View.VISIBLE else View.GONE
            }

            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 10, 0, 0)
            }
            actionRow.addView(compactBtn("Edit", "#2B6CB0") { showRuleEditorDialog(rule) })
            actionRow.addView(compactBtn("Duplikat", "#2F855A") {
                val all = prefs.getRules()
                all.add(rule.copy(id = UUID.randomUUID().toString(), name = "${rule.name} (Salinan)"))
                prefs.saveRules(all)
                notifyServiceReload()
                renderRuleCards()
                Toast.makeText(this, "Alert berhasil diduplikat!", Toast.LENGTH_SHORT).show()
            })
            actionRow.addView(compactBtn("Hapus", "#9B2C2C") {
                AlertDialog.Builder(this)
                    .setTitle("Hapus Alert?")
                    .setMessage("Hapus '${rule.name}'?")
                    .setPositiveButton("Hapus") { _, _ ->
                        prefs.saveRules(prefs.getRules().filterNot { it.id == rule.id })
                        expandedOhlcIds.remove(rule.id)
                        notifyServiceReload()
                        renderRuleCards()
                    }.setNegativeButton("Batal", null).show()
            })

            card.addView(topRow); card.addView(descTv); card.addView(liveTv)
            card.addView(ohlcToggle); card.addView(ohlcBox); card.addView(actionRow)
            listContainer.addView(card)
        }
    }

    private fun showRuleEditorDialog(existing: AlertRule?) {
        val r = existing?.copy() ?: AlertRule()
        var customSound = r.customSoundUri

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 16, 32, 16) }
        fun lbl(t: String) = TextView(this).apply { text = t; textSize = 12f; setTypeface(null, Typeface.BOLD); setPadding(0, 14, 0, 4) }

        // 1. Sumber Data & Pair
        val spSource = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Setra.id (MT5 Asli)", "TradingView (WebSocket)"))
            setSelection(r.source.coerceIn(0, 1))
        }
        val etSymbol = EditText(this).apply { hint = "Misal: XAU/USD atau OANDA:XAUUSD"; setText(r.symbol); isSingleLine = true }
        val spPresetSym = Spinner(this).apply {
            val presets = arrayOf("Pilih Pair Cepat...", "XAU/USD (Setra)", "EUR/USD (Setra)", "GBP/USD (Setra)", "OANDA:XAUUSD (TV)", "OANDA:EURUSD (TV)", "OANDA:GBPUSD (TV)", "OANDA:USDJPY (TV)", "BINANCE:BTCUSDT (TV)")
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, presets)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    when (pos) {
                        1 -> { spSource.setSelection(0); etSymbol.setText("XAU/USD") }
                        2 -> { spSource.setSelection(0); etSymbol.setText("EUR/USD") }
                        3 -> { spSource.setSelection(0); etSymbol.setText("GBP/USD") }
                        4 -> { spSource.setSelection(1); etSymbol.setText("OANDA:XAUUSD") }
                        5 -> { spSource.setSelection(1); etSymbol.setText("OANDA:EURUSD") }
                        6 -> { spSource.setSelection(1); etSymbol.setText("OANDA:GBPUSD") }
                        7 -> { spSource.setSelection(1); etSymbol.setText("OANDA:USDJPY") }
                        8 -> { spSource.setSelection(1); etSymbol.setText("BINANCE:BTCUSDT") }
                    }
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }

        // 2. Timeframe Dropdown
        val tfValues = intArrayOf(1, 5, 15, 30, 60, 240)
        val tfLabels = arrayOf("M1 (1 Menit)", "M5 (5 Menit)", "M15 (15 Menit)", "M30 (30 Menit)", "H1 (1 Jam)", "H4 (4 Jam)")
        val spTf = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, tfLabels)
            val idx = tfValues.indexOf(r.tfMinutes).let { if (it >= 0) it else 1 }
            setSelection(idx)
        }

        // 3. Jenis Alert (Hanya 2 Pilihan Utama)
        val spType = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Persilangan Garis (MA 4 & Mid BB)", "Alert Candle (Hijau / Merah)"))
            setSelection(r.alertType.coerceIn(0, 1))
        }

        // --- Grup Khusus Persilangan ---
        val groupCross = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val spCrossPreset = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("MA 4 × Mid BB 20", "MA 4 × Mid BB 60", "MA 4 × Mid BB 240", "Mid BB 20 × Mid BB 60", "Mid BB 20 × Mid BB 240", "Mid BB 60 × Mid BB 240"))
            setSelection(r.crossPreset.coerceIn(0, 5))
        }
        val spCrossDir = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Keduanya (Naik & Turun)", "Naik Saja (Potong ke Atas)", "Turun Saja (Potong ke Bawah)"))
            setSelection(r.direction.coerceIn(0, 2))
        }
        val spCrossTrig = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Langsung Bunyi (Seketika)", "Tunggu Candle Tutup (Pasti)"))
            setSelection(if (r.alertType == 0) r.triggerMode.coerceIn(0, 1) else 0)
        }
        groupCross.addView(lbl("Pilih Persilangan (BB Standar):"))
        groupCross.addView(spCrossPreset)
        groupCross.addView(lbl("Arah Persilangan:"))
        groupCross.addView(spCrossDir)
        groupCross.addView(lbl("Waktu Bunyi:"))
        groupCross.addView(spCrossTrig)

        // --- Grup Khusus Alert Candle ---
        val groupCandle = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val spCandleDir = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Keduanya (Hijau & Merah)", "Candle Hijau (Bullish)", "Candle Merah (Bearish)"))
            setSelection(r.direction.coerceIn(0, 2))
        }
        val spCandleTrig = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Tepat Saat Candle Tutup", "Sebelum Candle Tutup (Set Detik)"))
            setSelection(if (r.alertType == 1) r.triggerMode.coerceIn(0, 1) else 0)
        }
        val lblPreSec = lbl("Bunyi Berapa Detik Sebelum Close:")
        val etPreSec = EditText(this).apply {
            hint = "Misal: 10"; inputType = InputType.TYPE_CLASS_NUMBER
            setText(r.preCloseSeconds.toString())
        }
        groupCandle.addView(lbl("Pilih Warna Candle:"))
        groupCandle.addView(spCandleDir)
        groupCandle.addView(lbl("Waktu Bunyi:"))
        groupCandle.addView(spCandleTrig)
        groupCandle.addView(lblPreSec)
        groupCandle.addView(etPreSec)

        fun updatePreSecVisibility() {
            val show = spCandleTrig.selectedItemPosition == 1
            lblPreSec.visibility = if (show) View.VISIBLE else View.GONE
            etPreSec.visibility = if (show) View.VISIBLE else View.GONE
        }
        spCandleTrig.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = updatePreSecVisibility()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        fun updateTypeVisibility() {
            val isCross = spType.selectedItemPosition == 0
            groupCross.visibility = if (isCross) View.VISIBLE else View.GONE
            groupCandle.visibility = if (isCross) View.GONE else View.VISIBLE
            updatePreSecVisibility()
        }
        spType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = updateTypeVisibility()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        updateTypeVisibility()

        // 4. Opsi Lanjutan (Dilipat agar form awal tetap bersih)
        val advBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val btnToggleAdv = Button(this).apply {
            text = "▸ Pengaturan Nama, Suara & Anti-Spam (Opsional)"
            textSize = 12f
            setOnClickListener {
                val show = advBox.visibility == View.GONE
                advBox.visibility = if (show) View.VISIBLE else View.GONE
                text = if (show) "▾ Sembunyikan Pengaturan Tambahan" else "▸ Pengaturan Nama, Suara & Anti-Spam (Opsional)"
            }
        }

        val etName = EditText(this).apply { hint = "Kosongkan = Nama otomatis"; setText(if (existing != null) r.name else ""); isSingleLine = true }
        val spSpam = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Sekali per Candle", "Jeda Waktu (Istirahat)", "Sekali Bunyi Lalu Mati (Auto-OFF)"))
            setSelection(r.antiSpamMode.coerceIn(0, 2))
        }
        val lblCool = lbl("Jeda Istirahat (Detik):")
        val etCooldown = EditText(this).apply { hint = "Default 60"; inputType = InputType.TYPE_CLASS_NUMBER; setText(r.cooldownSeconds.toString()) }
        spSpam.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val show = pos == 1
                lblCool.visibility = if (show) View.VISIBLE else View.GONE
                etCooldown.visibility = if (show) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        val etRepeat = EditText(this).apply {
            hint = "0 = Terus-menerus sampai dimatikan"; inputType = InputType.TYPE_CLASS_NUMBER
            setText(r.repeatCount.toString())
        }
        val tvSoundStatus = TextView(this).apply {
            text = if (customSound.isBlank()) "Suara: Pakai Default" else "Suara: Custom dipilih"
            textSize = 12f; setPadding(0, 8, 0, 4)
        }
        val btnPickSound = Button(this).apply {
            text = "Pilih Suara Custom (MP3/File HP)"
            setOnClickListener {
                pendingSoundCallback = { uri -> customSound = uri; tvSoundStatus.text = "Suara: Custom dipilih" }
                pickAudioFile.launch(arrayOf("audio/*"))
            }
        }
        val btnResetSound = Button(this).apply {
            text = "Pakai Suara Default"
            setOnClickListener { customSound = ""; tvSoundStatus.text = "Suara: Pakai Default" }
        }

        listOf(
            lbl("Nama Alert (Opsional):"), etName,
            lbl("Mode Anti-Spam:"), spSpam, lblCool, etCooldown,
            lbl("Jumlah Putar Suara (0 = Terus, 1/2/3 = X Kali):"), etRepeat,
            tvSoundStatus, btnPickSound, btnResetSound
        ).forEach { advBox.addView(it) }

        listOf(
            lbl("1. Sumber Data & Pair:"), spSource, spPresetSym, etSymbol,
            lbl("2. Timeframe:"), spTf,
            lbl("3. Jenis Alert:"), spType,
            groupCross, groupCandle,
            TextView(this).apply { text = ""; setPadding(0, 8, 0, 0) },
            btnToggleAdv, advBox
        ).forEach { box.addView(it) }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Tambah Alert Baru" else "Edit Alert")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Simpan") { _, _ ->
                val src = spSource.selectedItemPosition
                val sym = etSymbol.text.toString().trim().ifBlank { if (src == 0) "XAU/USD" else "OANDA:XAUUSD" }.uppercase()
                val tfMin = tfValues[spTf.selectedItemPosition]
                val aType = spType.selectedItemPosition
                val cPreset = spCrossPreset.selectedItemPosition
                val dir = if (aType == 0) spCrossDir.selectedItemPosition else spCandleDir.selectedItemPosition
                val trig = if (aType == 0) spCrossTrig.selectedItemPosition else spCandleTrig.selectedItemPosition

                val autoName = if (aType == 0) {
                    AlertRule(crossPreset = cPreset).crossLabel()
                } else {
                    when (dir) { 1 -> "Candle Hijau (Bullish)"; 2 -> "Candle Merah (Bearish)"; else -> "Candle Hijau/Merah" }
                }
                val finalName = etName.text.toString().trim().ifBlank { autoName }

                val updated = AlertRule(
                    id = r.id,
                    name = finalName,
                    enabled = r.enabled,
                    source = src,
                    symbol = sym,
                    tfMinutes = tfMin,
                    alertType = aType,
                    crossPreset = cPreset,
                    direction = dir,
                    triggerMode = trig,
                    preCloseSeconds = etPreSec.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 10,
                    antiSpamMode = spSpam.selectedItemPosition,
                    cooldownSeconds = etCooldown.text.toString().toIntOrNull()?.coerceAtLeast(5) ?: 60,
                    customSoundUri = customSound,
                    repeatCount = etRepeat.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 0
                )
                val all = prefs.getRules()
                val idx = all.indexOfFirst { it.id == updated.id }
                if (idx >= 0) all[idx] = updated else all.add(updated)
                prefs.saveRules(all)
                notifyServiceReload()
                renderRuleCards()
                Toast.makeText(this, "Alert disimpan!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Batal", null).show()
    }

    private fun showGlobalSettingsDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 16, 32, 16) }

        val btnSys = Button(this).apply {
            text = "Pilih Nada Default Bawaan HP"
            setOnClickListener {
                pendingSoundCallback = { uri -> prefs.defaultSoundUri = uri; Toast.makeText(this@MainActivity, "Nada default disimpan!", Toast.LENGTH_SHORT).show() }
                pickRingtone.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply { putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL) })
            }
        }
        val btnFile = Button(this).apply {
            text = "Pilih Lagu / MP3 Default dari HP"
            setOnClickListener {
                pendingSoundCallback = { uri -> prefs.defaultSoundUri = uri; Toast.makeText(this@MainActivity, "Lagu default disimpan!", Toast.LENGTH_SHORT).show() }
                pickAudioFile.launch(arrayOf("audio/*"))
            }
        }
        val btnTest = Button(this).apply {
            text = "Tes Bunyi Default (1x)"
            setOnClickListener { SoundManager.play(this@MainActivity, prefs.defaultSoundUri, prefs.useAlarmStream, prefs.vibrateOnly, 1) }
        }
        val cbAlarm = CheckBox(this).apply { text = "Pakai Kanal Alarm (tembus mode Silent)"; isChecked = prefs.useAlarmStream }
        val cbWeekend = CheckBox(this).apply { text = "Auto-Pause Akhir Pekan (XAU/Forex, Kripto tetap jalan)"; isChecked = prefs.autoPauseWeekend }
        val cbQuiet = CheckBox(this).apply { text = "Aktifkan Jam Senyap (Mute otomatis)"; isChecked = prefs.quietHoursOn }
        val etQStart = EditText(this).apply { hint = "Jam Mulai Senyap (0-23, misal 23)"; inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.quietStartHour.toString()) }
        val etQEnd = EditText(this).apply { hint = "Jam Selesai Senyap (0-23, misal 5)"; inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.quietEndHour.toString()) }
        val etWatchdog = EditText(this).apply { hint = "Watchdog feed macet (detik, default 60)"; inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.watchdogSeconds.toString()) }
        val etShortcut = EditText(this).apply { hint = "Link tombol 'Buka Chart' di notifikasi"; setText(prefs.shortcutUrl); isSingleLine = true }
        val etTgTok = EditText(this).apply { hint = "Token Bot Telegram (opsional)"; setText(prefs.tgToken); isSingleLine = true }
        val etTgChat = EditText(this).apply { hint = "Chat ID Telegram (opsional)"; setText(prefs.tgChatId); isSingleLine = true }

        listOf(
            btnSys, btnFile, btnTest, cbAlarm, cbWeekend, cbQuiet,
            TextView(this).apply { text = "Jam Mulai & Selesai Senyap (0-23):" }, etQStart, etQEnd,
            TextView(this).apply { text = "Watchdog Koneksi (detik):" }, etWatchdog,
            TextView(this).apply { text = "Link Pintas Chart (Notifikasi):" }, etShortcut,
            TextView(this).apply { text = "Telegram (Opsional):" }, etTgTok, etTgChat
        ).forEach { box.addView(it) }

        AlertDialog.Builder(this)
            .setTitle("Pengaturan Suara & Keandalan 24 Jam")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Simpan") { _, _ ->
                prefs.useAlarmStream = cbAlarm.isChecked
                prefs.autoPauseWeekend = cbWeekend.isChecked
                prefs.quietHoursOn = cbQuiet.isChecked
                prefs.quietStartHour = etQStart.text.toString().toIntOrNull()?.coerceIn(0, 23) ?: 23
                prefs.quietEndHour = etQEnd.text.toString().toIntOrNull()?.coerceIn(0, 23) ?: 5
                prefs.watchdogSeconds = etWatchdog.text.toString().toIntOrNull()?.coerceAtLeast(20) ?: 60
                prefs.shortcutUrl = etShortcut.text.toString().trim()
                prefs.tgToken = etTgTok.text.toString().trim()
                prefs.tgChatId = etTgChat.text.toString().trim()
                notifyServiceReload()
                Toast.makeText(this, "Pengaturan disimpan!", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("Tutup", null).show()
    }

    private fun showBackupDialog() {
        AlertDialog.Builder(this)
            .setTitle("Backup & Pulihkan (JSON)")
            .setMessage("Simpan semua daftar alert dan pengaturan suara ke file JSON, atau pulihkan dari file backup.")
            .setPositiveButton("Export JSON") { _, _ -> exportJsonLauncher.launch("kurumi_alert_v91_backup.json") }
            .setNeutralButton("Import JSON") { _, _ -> importJsonLauncher.launch(arrayOf("application/json", "*/*")) }
            .setNegativeButton("Tutup", null).show()
    }

    private fun showHistoryDialog() {
        val hist = prefs.getHistory()
        val msg = if (hist.isEmpty()) "Belum ada riwayat alert." else hist.joinToString("\n\n") { "[${it.timeStr}] ${it.title}\n${it.detail}" }
        AlertDialog.Builder(this)
            .setTitle("Riwayat Alert")
            .setMessage(msg)
            .setNeutralButton("Hapus Riwayat") { _, _ -> prefs.clearHistory(); Toast.makeText(this, "Riwayat dibersihkan", Toast.LENGTH_SHORT).show() }
            .setPositiveButton("Tutup", null).show()
    }

    @SuppressLint("BatteryLife")
    private fun requestNoSleep() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { data = Uri.parse("package:$packageName") })
        } else Toast.makeText(this, "Anti-tidur sudah aktif!", Toast.LENGTH_SHORT).show()
    }
}
