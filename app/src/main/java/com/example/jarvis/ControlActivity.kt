package com.example.jarvis

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class ControlActivity : Activity() {
    private val tabTv = ArrayList<TextView>()
    private val pages = ArrayList<View>()
    private lateinit var repTv: TextView
    private lateinit var bakTv: TextView
    private lateinit var proList: LinearLayout
    private lateinit var proStat: TextView
    private lateinit var histList: LinearLayout
    private var lastReport = ""
    private var pendingBak: ByteArray? = null
    private var tts: TextToSpeech? = null
    @Volatile private var busy = false
    @Volatile private var alive = true

    private fun ui(f: () -> Unit) { if (alive) runOnUiThread { f() } }
    private fun toast(s: String) = Hud.toast(this, s)
    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun tv(s: String, size: Float = 13f, color: Int = Hud.txt, mono: Boolean = false): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        t.setTextColor(color)
        if (mono) t.typeface = Typeface.MONOSPACE
        return t
    }

    private fun row(): LinearLayout {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.HORIZONTAL
        return l
    }

    private fun col(): LinearLayout {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.VERTICAL
        val p = Hud.dp(this, 12)
        l.setPadding(p, p, p, p)
        return l
    }

    private fun w1(left: Int = 0): LinearLayout.LayoutParams {
        val l = LinearLayout.LayoutParams(0, -2, 1f)
        l.leftMargin = Hud.dp(this, left)
        return l
    }

    private fun sv(v: View): ScrollView {
        val s = ScrollView(this)
        s.addView(v)
        return s
    }

    private fun form(title: String, hints: List<String>, defs: List<String>, multi: Set<Int> = emptySet(),
                     ok: (List<String>) -> Unit) {
        val box = col()
        val es = ArrayList<EditText>()
        for ((i, h) in hints.withIndex()) {
            val e = Hud.edit(this, h, false, multi.contains(i))
            e.setText(defs.getOrElse(i) { "" })
            box.addView(e, Hud.lp(this, 6))
            es.add(e)
        }
        AlertDialog.Builder(this).setTitle(title).setView(sv(box))
            .setPositiveButton("OK") { _, _ -> ok(es.map { it.text.toString().trim() }) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun pwDialog(title: String, ok: (String) -> Unit) {
        val e = Hud.edit(this, "Password", true)
        val box = col()
        box.addView(e)
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ ->
                val p = e.text.toString()
                if (p.length < 4) toast("Password kompokkhe 4 okkhor") else ok(p)
            }.setNegativeButton("Cancel", null).show()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = Hud.bg
        window.navigationBarColor = Hud.bg
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        tts = TextToSpeech(this) { }
        Proactive.scheduleAll(this)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Hud.bg)
        val pd = Hud.dp(this, 12)
        root.setPadding(pd, pd, pd, pd)
        val t = tv("CONTROL CENTER", 18f, Hud.cyan)
        t.typeface = Typeface.DEFAULT_BOLD
        t.letterSpacing = 0.15f
        root.addView(t)

        val tr = row()
        for ((i, n) in listOf("HEALTH", "BACKUP", "PROACTIVE").withIndex()) {
            val x = tv(n, 12f, Hud.dim)
            x.gravity = Gravity.CENTER
            x.typeface = Typeface.DEFAULT_BOLD
            x.setPadding(0, Hud.dp(this, 10), 0, Hud.dp(this, 10))
            x.setOnClickListener { showTab(i) }
            tr.addView(x, LinearLayout.LayoutParams(0, -2, 1f))
            tabTv.add(x)
        }
        root.addView(tr, Hud.lp(this, 8))
        val frame = FrameLayout(this)
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        pages.add(buildHealth())
        pages.add(buildBackup())
        pages.add(buildPro())
        for (p in pages) frame.addView(p, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        showTab(intent.getIntExtra("tab", 0).coerceIn(0, 2))
        refreshPro()
    }

    override fun onResume() {
        super.onResume()
        if (pages.size == 3) refreshPro()
    }

    override fun onDestroy() {
        alive = false
        try { tts?.shutdown() } catch (e: Exception) { }
        super.onDestroy()
    }

    private fun showTab(i: Int) {
        for (k in pages.indices) {
            pages[k].visibility = if (k == i) View.VISIBLE else View.GONE
            tabTv[k].setTextColor(if (k == i) Hud.cyan else Hud.dim)
            tabTv[k].background = if (k == i) Hud.box(this, Color.argb(30, 0, 229, 255), Hud.cyan, 8) else null
        }
    }

    private fun speak(text: String) {
        val loc = Locale.forLanguageTag(Secure.prefs(this).getString("l", "bn-BD") ?: "bn-BD")
        tts?.language = loc
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cc")
    }

    private fun showText(title: String, text: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("OK", null)
            .setNeutralButton("Shuno") { _, _ -> speak(text) }.show()
    }

    // ---------- HEALTH ----------

    private fun buildHealth(): View {
        val l = col()
        l.addView(tv("Self-test chalao, tarpor Share kore amake pathao. API key report e dekhay na.", 12f, Hud.dim))
        val r1 = row()
        r1.addView(Hud.btn(this, "Self-test", true) { selfTest() }, w1())
        r1.addView(Hud.btn(this, "Share report") { share() }, w1(8))
        l.addView(r1, Hud.lp(this, 8))
        val r2 = row()
        r2.addView(Hud.btn(this, "Error log") {
            val s = AppLog.tail(this, 6000)
            showText("Error log", if (s.isBlank()) "Log khali" else s)
        }, w1())
        r2.addView(Hud.btn(this, "Log clear") { AppLog.clear(this); toast("Cleared") }, w1(8))
        l.addView(r2, Hud.lp(this, 6))
        l.addView(tv("SHORTCUT", 11f, Hud.cyan), Hud.lp(this, 12))
        l.addView(Hud.btn(this, "Notification permission dao") { askNotif() }, Hud.lp(this, 6))
        l.addView(Hud.btn(this, "Notification access (digest er jonno)") {
            startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
        }, Hud.lp(this, 6))
        l.addView(Hud.btn(this, "Accessibility") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, Hud.lp(this, 6))
        l.addView(Hud.btn(this, "Battery optimization") {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }, Hud.lp(this, 6))
        l.addView(Hud.btn(this, "App permissions") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }, Hud.lp(this, 6))
        repTv = tv("", 11f, Hud.txt, true)
        l.addView(repTv, Hud.lp(this, 12))
        return sv(l)
    }

    private fun askNotif() {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 3)
        else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    private fun share() {
        if (lastReport.isBlank()) { toast("Age Self-test chalao"); return }
        val i = Intent(Intent.ACTION_SEND)
        i.type = "text/plain"
        i.putExtra(Intent.EXTRA_TEXT, lastReport)
        startActivity(Intent.createChooser(i, "Report share koro"))
    }

    private fun selfTest() {
        if (busy) return
        busy = true
        repTv.text = "Test hocche (20-40 second)..."
        thread {
            val r = StringBuilder()
            try { report(r) } catch (e: Exception) { r.append("\nReport error: ").append(e.message) }
            val s = r.toString()
            AppLog.add(this, "DIAG", "self-test chalano hoyeche")
            ui { busy = false; lastReport = s; repTv.text = s }
        }
    }

    private fun ok(b: Boolean) = if (b) "OK" else "NAI"

    private fun cnt(d: String): Int =
        File(filesDir, d).listFiles { f -> f.name.endsWith(".json") }?.size ?: 0

    @Suppress("DEPRECATION")
    private fun report(r: StringBuilder) {
        val pi = packageManager.getPackageInfo(packageName, 0)
        val vc = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
        r.append("JARVIS DIAGNOSTICS\nVersion ").append(pi.versionName).append(" (").append(vc).append("), Android ")
            .append(Build.VERSION.SDK_INT).append(", ").append(Build.MODEL).append("\n\n")
        val gk = Secure.prefs(this).getString("k", "")?.trim().orEmpty()
        r.append("-- KEYS\nGemini key: ").append(if (gk.isNotEmpty()) "set" else "MISSING").append("\nOpenRouter key: ")
            .append(if (Ai.orKey(this).isNotEmpty()) "set" else "not set").append("\n\n-- NETWORK / AI\n")
        val t0 = System.currentTimeMillis()
        r.append("Internet: ").append(try {
            Ai.httpGet("https://www.google.com/generate_204", emptyMap(), 8000)
            "OK (" + (System.currentTimeMillis() - t0) + " ms)"
        } catch (e: Exception) { "FAIL " + (e.message ?: "").take(80) }).append("\n")
        r.append("Gemini: ").append(testGemini(gk)).append("\n")
        val ok0 = Ai.orKey(this)
        r.append("OpenRouter: ").append(if (ok0.isEmpty()) "skipped" else try {
            Ai.httpGet("https://openrouter.ai/api/v1/auth/key", mapOf("Authorization" to "Bearer $ok0"), 15000)
            "key OK"
        } catch (e: Exception) { "FAIL " + (e.message ?: "").take(80) }).append("\n")
        r.append("Live model: ").append(try { Ai.liveModel(this).removePrefix("models/") } catch (e: Exception) { "?" }).append("\n\n")

        r.append("-- PERMISSIONS\nMic: ").append(ok(has(android.Manifest.permission.RECORD_AUDIO)))
            .append("  Contacts: ").append(ok(has(android.Manifest.permission.READ_CONTACTS)))
            .append("  Call: ").append(ok(has(android.Manifest.permission.CALL_PHONE)))
            .append("  SMS: ").append(ok(has(android.Manifest.permission.SEND_SMS))).append("\n")
        r.append("Notifications: ").append(if (Build.VERSION.SDK_INT >= 33) ok(has("android.permission.POST_NOTIFICATIONS")) else "auto")
            .append("  Overlay: ").append(ok(Settings.canDrawOverlays(this)))
            .append("  Accessibility: ").append(ok(JarvisAccess.inst != null)).append("\n")
        val nl = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        r.append("Notification access: ").append(ok(nl.contains(packageName)))
            .append("  Battery unrestricted: ")
            .append(ok(getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))).append("\n\n")

        val sp = Secure.prefs(this)
        r.append("-- VOICE\nService: ").append(if (JarvisService.running) "running" else "stopped")
            .append("  status: ").append(JarvisService.statusText.take(60)).append("\n")
        r.append("Wake model: ").append(if (File(filesDir, "vosk-model-small-en-us-0.15/ok").exists()) "downloaded" else "not yet")
            .append("  Speaker model: ").append(if (File(filesDir, "vosk-model-spk-0.4/ok").exists()) "downloaded" else "not yet").append("\n")
        r.append("Voice lock: ").append(if (sp.getBoolean("vl", false)) "ON" else "OFF").append("  enrolled: ")
            .append(if (sp.contains("vp") && sp.contains("vc")) "yes" else "no").append("\n\n")

        r.append("-- DATA\nMemory notes: ").append(JarvisMemory.list(this).size).append("\nEng projects: ").append(cnt("eng"))
            .append("  Invention: ").append(cnt("invent")).append("  Hologram: ").append(cnt("holo"))
            .append("  Lab campaigns: ").append(cnt("lab")).append("  Parts library: ").append(EngStore.lib(this).length()).append("\n\n")

        r.append("-- PROACTIVE\nSchedules: ").append(Proactive.tasks(this).length()).append("  Notification capture: ")
            .append(if (NotifStore.enabled(this)) "ON" else "OFF").append("  captured 24h: ")
            .append(NotifStore.recent(this, 24L * 3600000L).size).append("\n\n")

        r.append("-- RECENT ERRORS\n")
        val a = AppLog.tail(this, 1500).trim()
        r.append(if (a.isEmpty()) "(app log khali)" else a).append("\n")
        val svc = JarvisService.logBuf.toString().lines().filter { it.startsWith("Error") }.takeLast(5)
        if (svc.isNotEmpty()) r.append("Jarvis transcript errors:\n").append(svc.joinToString("\n")).append("\n")
    }

    private fun testGemini(key: String): String {
        if (key.isEmpty()) return "key nai"
        val body = "{\"contents\":[{\"role\":\"user\",\"parts\":[{\"text\":\"Reply OK\"}]}]}"
        var last = ""
        for (m in listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-3.8-flash")) {
            val t0 = System.currentTimeMillis()
            try {
                Ai.httpPost("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent",
                    mapOf("x-goog-api-key" to key), body, 25000)
                return "OK " + m + " (" + (System.currentTimeMillis() - t0) + " ms)"
            } catch (e: Exception) {
                last = m + ": " + (e.message ?: "").take(100)
            }
        }
        return "FAIL " + last
    }

    // ---------- BACKUP ----------

    private fun buildBackup(): View {
        val l = col()
        l.addView(tv("Backup e thake: memory, routine, project (Eng, Invention, Hologram, Lab), parts library, setting.\n" +
            "Thake na: API key, voiceprint (abar dite hobe).\nFile password diye encrypt hoy, password bhule gele fire pabe na. " +
            "Backup jay Download/JarvisHolo e.", 12f, Hud.dim))
        l.addView(Hud.btn(this, "Backup banao", true) {
            pwDialog("Backup password") { pw ->
                if (busy) return@pwDialog
                busy = true
                bakTv.text = "Backup hocche..."
                thread {
                    try {
                        val bytes = Backup.export(this, pw)
                        val name = "jarvis_backup_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".jvbk"
                        val res = Exporter.save(this, name, bytes, "application/octet-stream")
                        ui { busy = false; bakTv.text = "Saved: " + res.path }
                    } catch (e: Exception) {
                        ui { busy = false; bakTv.text = "Backup error: " + (e.message ?: "") }
                    }
                }
            }
        }, Hud.lp(this, 10))
        l.addView(Hud.btn(this, "Restore koro (file bachai)") {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "*/*"
            startActivityForResult(i, 21)
        }, Hud.lp(this, 8))
        bakTv = tv("", 12f, Hud.cyan)
        l.addView(bakTv, Hud.lp(this, 10))
        return sv(l)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        val uri = data?.data
        if (req != 21 || res != RESULT_OK || uri == null) return
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw Exception("File porte parlam na")
            if (bytes.size > 30_000_000) throw Exception("File onek boro")
            pendingBak = bytes
            pwDialog("Backup er password") { pw ->
                AlertDialog.Builder(this).setTitle("Restore?")
                    .setMessage("Ekhon er same nam er project/memory/setting oi backup er data diye bodle jabe.")
                    .setPositiveButton("Restore") { _, _ ->
                        val b = pendingBak
                        if (b != null) thread {
                            try {
                                val m = Backup.restore(this, b, pw)
                                ui { bakTv.text = m }
                            } catch (e: Exception) {
                                ui { bakTv.text = "Restore error: " + (e.message ?: "") }
                            }
                        }
                    }.setNegativeButton("Cancel", null).show()
            }
        } catch (e: Exception) {
            bakTv.text = "Error: " + (e.message ?: "")
        }
    }

    // ---------- PROACTIVE ----------

    private fun buildPro(): View {
        val l = col()
        l.addView(tv("SCHEDULED TASKS", 11f, Hud.cyan))
        l.addView(tv("Shomoy hole notification e briefing ashbe. Kono action (call/SMS) hobe na.", 11f, Hud.dim), Hud.lp(this, 2))
        proList = LinearLayout(this)
        proList.orientation = LinearLayout.VERTICAL
        l.addView(proList, Hud.lp(this, 6))
        val r = row()
        r.addView(Hud.btn(this, "+ Briefing") { taskForm("briefing", null) }, w1())
        r.addView(Hud.btn(this, "+ AI task") { taskForm("prompt", null) }, w1(8))
        r.addView(Hud.btn(this, "AI se banao") {
            form("Schedule", listOf("Jemon: roj shokal 7:30 e Dhaka weather ar AI khobor"), listOf("")) { v -> aiTask(v[0]) }
        }, w1(8))
        l.addView(r, Hud.lp(this, 8))

        l.addView(tv("NOTIFICATION DIGEST", 11f, Hud.cyan), Hud.lp(this, 16))
        l.addView(tv("Summarize korle message gulo AI provider e jay. OTP/verification message hide kora hoy. Default OFF.", 11f, Hud.dim), Hud.lp(this, 2))
        proStat = tv("", 12f, Hud.txt)
        l.addView(proStat, Hud.lp(this, 6))
        val r2 = row()
        r2.addView(Hud.btn(this, "Capture ON/OFF") { toggleCap() }, w1())
        r2.addView(Hud.btn(this, "Apps") { appsDialog() }, w1(8))
        l.addView(r2, Hud.lp(this, 6))
        val r3 = row()
        r3.addView(Hud.btn(this, "Summarize (AI)", true) { digest() }, w1())
        r3.addView(Hud.btn(this, "Clear") { NotifStore.clear(this); refreshPro() }, w1(8))
        l.addView(r3, Hud.lp(this, 6))

        l.addView(tv("RECENT BRIEFINGS", 11f, Hud.cyan), Hud.lp(this, 16))
        histList = LinearLayout(this)
        histList.orientation = LinearLayout.VERTICAL
        l.addView(histList, Hud.lp(this, 6))
        return sv(l)
    }

    private fun refreshPro() {
        proList.removeAllViews()
        val a = Proactive.tasks(this)
        if (a.length() == 0) proList.addView(tv("Kono schedule nai", 12f, Hud.dim))
        for (i in 0 until a.length()) {
            val t = a.getJSONObject(i)
            val r = LinearLayout(this)
            r.orientation = LinearLayout.VERTICAL
            r.background = Hud.box(this, Hud.cardC, Color.argb(60, 0, 229, 255), 12)
            val pd = Hud.dp(this, 10)
            r.setPadding(pd, pd, pd, pd)
            val n = tv(t.optString("title"), 15f)
            n.typeface = Typeface.DEFAULT_BOLD
            r.addView(n)
            r.addView(tv(Proactive.describe(t), 11f, Hud.dim))
            val id = t.optString("id")
            r.setOnClickListener { taskMenu(id) }
            proList.addView(r, Hud.lp(this, 6))
        }
        val nl = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        proStat.text = "Capture: " + (if (NotifStore.enabled(this)) "ON" else "OFF") + " | access: " +
            (if (nl.contains(packageName)) "dewa ache" else "dewa nai") + " | 24h e: " +
            NotifStore.recent(this, 24L * 3600000L).size + " ta | apps: " + NotifStore.apps(this).joinToString(", ")
        histList.removeAllViews()
        val h = Proactive.history(this)
        if (h.length() == 0) histList.addView(tv("Kono briefing nai", 12f, Hud.dim))
        for (i in h.length() - 1 downTo maxOf(0, h.length() - 6)) {
            val o = h.getJSONObject(i)
            val r = LinearLayout(this)
            r.orientation = LinearLayout.VERTICAL
            r.background = Hud.box(this, Hud.cardC, Color.argb(40, 0, 229, 255), 12)
            val pd = Hud.dp(this, 10)
            r.setPadding(pd, pd, pd, pd)
            r.addView(tv(o.optString("title") + "  (" + o.optString("when") + ")", 13f))
            r.addView(tv(o.optString("text").take(80), 11f, Hud.dim))
            r.setOnClickListener { showText(o.optString("title"), o.optString("text")) }
            histList.addView(r, Hud.lp(this, 6))
        }
    }

    private fun taskMenu(id: String) {
        val t = Proactive.task(this, id) ?: return
        val items = arrayOf(if (t.optBoolean("on", true)) "OFF koro" else "ON koro", "Edit", "Ekhon chalao (test)", "Delete")
        AlertDialog.Builder(this).setTitle(t.optString("title")).setItems(items) { _, w ->
            when (w) {
                0 -> {
                    t.put("on", !t.optBoolean("on", true))
                    Proactive.upsert(this, t)
                    Proactive.schedule(this, t)
                    refreshPro()
                }
                1 -> taskForm(t.optString("type"), t)
                2 -> runNow(t)
                else -> { Proactive.delete(this, id); refreshPro() }
            }
        }.show()
    }

    private fun taskForm(type: String, old: JSONObject?) {
        val bri = type == "briefing"
        val hints = if (bri) listOf("Title", "Time (HH:MM, 24h)", "Days: daily / weekdays / weekends",
            "City (weather, optional)", "News topics (comma, optional)")
        else listOf("Title", "Time (HH:MM, 24h)", "Days: daily / weekdays / weekends", "AI prompt (ki korbe)")
        val d0 = listOf(old?.optString("title") ?: (if (bri) "Shokaler briefing" else "AI task"),
            old?.let { Proactive.timeStr(it) } ?: "07:30",
            old?.let { Proactive.daysName(it.optInt("days", 127)) } ?: "daily")
        val defs = if (bri) d0 + listOf(old?.optString("city") ?: "", old?.optString("topics") ?: "")
        else d0 + listOf(old?.optString("prompt") ?: "")
        form(if (old == null) "Notun schedule" else "Edit schedule", hints, defs, if (bri) emptySet() else setOf(3)) { v ->
            val tm = Proactive.parseTime(v[1])
            if (tm == null) {
                toast("Time bhul (jemon 07:30)")
                return@form
            }
            val t = old ?: JSONObject().put("id", System.currentTimeMillis().toString()).put("type", type).put("on", true)
            t.put("title", v[0].ifBlank { "Jarvis" }).put("hh", tm.first).put("mm", tm.second)
                .put("days", Proactive.parseDays(v[2]))
            if (bri) t.put("city", v[3]).put("topics", v[4]) else t.put("prompt", v[3])
            if (!Proactive.upsert(this, t)) {
                toast("Max 6 ta schedule")
                return@form
            }
            Proactive.schedule(this, t)
            refreshPro()
        }
    }

    private fun aiTask(text: String) {
        if (busy || text.isBlank()) return
        busy = true
        toast("Bujhchi...")
        thread {
            try {
                val m = Proactive.createFromText(this, text)
                ui { busy = false; refreshPro(); toast(m) }
            } catch (e: Exception) {
                ui { busy = false; toast("Error: " + (e.message ?: "").take(120)) }
            }
        }
    }

    private fun runNow(t: JSONObject) {
        if (busy) return
        busy = true
        toast("Toiri hocche (10-40 second)...")
        thread {
            try {
                val s = Proactive.generate(this, t)
                Proactive.addHistory(this, t.optString("title"), s)
                ui { busy = false; refreshPro(); showText(t.optString("title"), s) }
            } catch (e: Exception) {
                ui { busy = false; toast("Error: " + (e.message ?: "").take(120)) }
            }
        }
    }

    private fun toggleCap() {
        val on = !NotifStore.enabled(this)
        NotifStore.setEnabled(this, on)
        val nl = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        if (on && !nl.contains(packageName)) {
            toast("Ekhon Notification access e Jarvis ke ON koro")
            startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
        }
        refreshPro()
    }

    private fun appsDialog() {
        val names = NotifStore.groups.keys.toTypedArray()
        val on = NotifStore.apps(this)
        val checked = BooleanArray(names.size) { names[it] in on }
        AlertDialog.Builder(this).setTitle("Kon app er notification?")
            .setMultiChoiceItems(names, checked) { _, i, b -> checked[i] = b }
            .setPositiveButton("Save") { _, _ ->
                val s = HashSet<String>()
                for (i in names.indices) if (checked[i]) s.add(names[i])
                NotifStore.setApps(this, s)
                refreshPro()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun digest() {
        if (busy) return
        busy = true
        toast("Summary toiri hocche...")
        thread {
            try {
                val s = NotifStore.digest(this)
                ui { busy = false; showText("Notification summary", s) }
            } catch (e: Exception) {
                ui { busy = false; toast("Error: " + (e.message ?: "").take(120)) }
            }
        }
    }
}
