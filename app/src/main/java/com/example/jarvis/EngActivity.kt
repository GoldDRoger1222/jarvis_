package com.example.jarvis

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

private const val EX_LED = "* LED + resistor, 5V supply\nV1 vcc 0 DC 5\nR1 vcc a 330 p=0.25\nLED1 a 0 red imax=0.02\n"
private const val EX_RC = "* RC low-pass, 1 kHz square wave\nV1 in 0 PULSE 0 5 1k 50\nR1 in out 1k\nC1 out 0 100n vmax=16\n.tran 20u 4m\n"
private const val EX_DIV = "* Voltage divider with load\nV1 vin 0 DC 9\nR1 vin out 10k\nR2 out 0 10k\nR3 out 0 47k\n"
private const val HELP = "Ek line e ek element. Ground node: 0\n\n" +
    "R name n1 n2 value [p=watt]\nC name n1 n2 value [vmax=volt]\nL name n1 n2 value\n" +
    "V name n+ n- DC value\nV name n+ n- PULSE low high freq [duty%]\nV name n+ n- SIN offset amp freq\n" +
    "I name n+ n- value\nD name anode cathode [imax=amp]\nLED name anode cathode [red|green|blue|yellow|white|orange] [imax=amp]\n" +
    ".tran step stop   (time simulation, scope er jonno)\n\n" +
    "Value suffix: k, meg (ba M), m, u, n, p. Line er shesh e ; diye comment.\nTransistor, opamp, IC nai."
private const val NET_SPEC = "Write a netlist for the circuit below using ONLY this syntax (one element per line, ground node is 0):\n" +
    "R name n1 n2 value [p=watts]\nC name n1 n2 value [vmax=volts]\nL name n1 n2 value\n" +
    "V name n+ n- DC value | PULSE low high freq [duty%] | SIN offset amp freq\nI name n+ n- value\n" +
    "D name anode cathode [imax=amps]\nLED name anode cathode [red|green|blue|yellow|white|orange] [imax=amps]\n" +
    "Optional last line for a time simulation: .tran step stop\n" +
    "Value suffixes: k, meg, m, u, n, p. Supported parts ONLY: resistor, capacitor, inductor, voltage source, current source, diode, LED. " +
    "No transistors, ICs or opamps: if the request needs them, model only the supported parts and add a comment line starting with * saying what was left out. " +
    "Output ONLY the netlist, no markdown, no explanation.\n"

class EngActivity : Activity() {
    private lateinit var proj: JSONObject
    private lateinit var projBtn: Button
    private val tabTv = ArrayList<TextView>()
    private val pages = ArrayList<View>()
    private lateinit var notes: EditText
    private lateinit var bomTv: TextView
    private lateinit var calcTv: TextView
    private lateinit var net: EditText
    private lateinit var resTv: TextView
    private lateinit var scope: ScopeView
    private lateinit var scopeTv: TextView
    private lateinit var search: EditText
    private lateinit var libList: LinearLayout
    private var last: SimOut? = null
    private var c1 = ""
    private var c2 = ""
    @Volatile private var busy = false
    @Volatile private var alive = true

    private fun ui(f: () -> Unit) { if (alive) runOnUiThread { f() } }
    private fun sp() = getSharedPreferences("j", MODE_PRIVATE)
    private fun toast(s: String) = Hud.toast(this, s)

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

    private fun newDefault(): JSONObject = EngStore.create("My project").also { EngStore.save(this, it) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = Hud.bg
        window.navigationBarColor = Hud.bg
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val cur = sp().getString("eng_cur", null)
        proj = (if (cur != null) EngStore.load(this, cur) else null) ?: newDefault()
        sp().edit().putString("eng_cur", proj.optString("name")).apply()

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Hud.bg)
        val pd = Hud.dp(this, 12)
        root.setPadding(pd, pd, pd, pd)

        val head = row()
        head.gravity = Gravity.CENTER_VERTICAL
        val t = tv("ENGINEERING LAB", 18f, Hud.cyan)
        t.typeface = Typeface.DEFAULT_BOLD
        t.letterSpacing = 0.15f
        head.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        projBtn = Hud.btn(this, "") { projMenu() }
        head.addView(projBtn)
        root.addView(head)

        val tr = row()
        for ((i, n) in listOf("PROJECT", "CALC", "CIRCUIT", "PARTS").withIndex()) {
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
        pages.add(buildProject())
        pages.add(buildCalc())
        pages.add(buildCircuit())
        pages.add(buildLib())
        for (p in pages) frame.addView(p, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        refreshAll()
        showTab(0)
        val ask = intent.getStringExtra("ask")
        if (!ask.isNullOrBlank()) {
            showTab(2)
            aiNet(ask)
        }
    }

    override fun onPause() {
        saveProj()
        super.onPause()
    }

    override fun onDestroy() {
        alive = false
        super.onDestroy()
    }

    private fun showTab(i: Int) {
        for (k in pages.indices) {
            pages[k].visibility = if (k == i) View.VISIBLE else View.GONE
            tabTv[k].setTextColor(if (k == i) Hud.cyan else Hud.dim)
            tabTv[k].background = if (k == i) Hud.box(this, Color.argb(30, 0, 229, 255), Hud.cyan, 8) else null
        }
    }

    private fun saveProj() {
        try {
            proj.put("notes", notes.text.toString())
            proj.put("netlist", net.text.toString())
            EngStore.save(this, proj)
        } catch (e: Exception) {
        }
    }

    private fun refreshAll() {
        projBtn.text = proj.optString("name") + " \u25BE"
        refreshBom()
        refreshLib()
    }

    private fun refreshBom() {
        bomTv.text = EngStore.bomText(proj)
        val ca = proj.optJSONArray("calcs")
        val sb = StringBuilder()
        if (ca != null) for (i in maxOf(0, ca.length() - 8) until ca.length()) sb.append("- ").append(ca.optString(i)).append("\n")
        calcTv.text = if (sb.isEmpty()) "Kono saved calculation nai" else sb.toString()
    }

    private fun switchTo(p: JSONObject, save: Boolean = true) {
        if (save) saveProj()
        proj = p
        sp().edit().putString("eng_cur", p.optString("name")).apply()
        notes.setText(p.optString("notes"))
        net.setText(p.optString("netlist"))
        last = null
        resTv.text = ""
        scope.set(null, null, "", null, "")
        scopeTv.text = ""
        refreshAll()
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

    private fun export(name: String, text: String, mime: String) {
        try {
            val r = Exporter.save(this, name, text.toByteArray(), mime)
            toast("Saved: " + r.path)
        } catch (e: Exception) {
            toast("Export error: " + (e.message ?: ""))
        }
    }

    private fun fileBase() = proj.optString("name").replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "project" }

    // ---------- PROJECT ----------

    private fun buildProject(): View {
        val l = col()
        l.addView(tv("NOTES / REQUIREMENTS", 11f, Hud.cyan))
        notes = Hud.edit(this, "Notes, requirement, decision", false, true)
        notes.minLines = 4
        notes.gravity = Gravity.TOP
        notes.setText(proj.optString("notes"))
        l.addView(notes, Hud.lp(this, 6))
        l.addView(tv("BILL OF MATERIALS (BDT)", 11f, Hud.cyan), Hud.lp(this, 14))
        bomTv = tv("", 12f, Hud.txt, true)
        l.addView(bomTv, Hud.lp(this, 6))
        val r = row()
        r.addView(Hud.btn(this, "+ Item") { bomAdd() }, w1())
        r.addView(Hud.btn(this, "Library") { pickLib { o -> bomFromLib(o) } }, w1(8))
        r.addView(Hud.btn(this, "- Soriye dao") { bomRemove() }, w1(8))
        l.addView(r, Hud.lp(this, 8))
        l.addView(tv("SAVED CALCULATIONS", 11f, Hud.cyan), Hud.lp(this, 14))
        calcTv = tv("", 12f, Hud.dim, true)
        l.addView(calcTv, Hud.lp(this, 6))
        return sv(l)
    }

    private fun projMenu() {
        val items = arrayOf("Notun project", "Project kholo", "Snapshot (version save)", "Versions / restore",
            "Export BOM CSV", "Export Markdown", "Invention theke import", "Ei project delete")
        AlertDialog.Builder(this).setTitle(proj.optString("name")).setItems(items) { _, w ->
            when (w) {
                0 -> form("Notun project", listOf("Nam"), listOf("")) { v ->
                    if (v[0].isNotBlank()) switchTo(EngStore.create(v[0]).also { EngStore.save(this, it) })
                }
                1 -> {
                    val n = EngStore.projects(this)
                    if (n.isEmpty()) toast("Kono project nai")
                    else AlertDialog.Builder(this).setItems(n.toTypedArray()) { _, k ->
                        val p = EngStore.load(this, n[k])
                        if (p != null) switchTo(p)
                    }.show()
                }
                2 -> form("Version label", listOf("Label"),
                    listOf("v" + ((proj.optJSONArray("ver")?.length() ?: 0) + 1))) { v ->
                    saveProj()
                    EngStore.snapshot(proj, v[0].ifBlank { "snapshot" })
                    EngStore.save(this, proj)
                    toast("Snapshot saved")
                }
                3 -> versions()
                4 -> { saveProj(); export(fileBase() + "_bom.csv", EngStore.bomCsv(proj), "text/csv") }
                5 -> { saveProj(); export(fileBase() + ".md", EngStore.markdown(proj), "text/markdown") }
                6 -> importInv()
                else -> AlertDialog.Builder(this).setTitle("Delete?").setMessage(proj.optString("name"))
                    .setPositiveButton("Delete") { _, _ ->
                        EngStore.delete(this, proj.optString("name"))
                        val rest = EngStore.projects(this)
                        val nx = if (rest.isNotEmpty()) EngStore.load(this, rest[0]) else null
                        switchTo(nx ?: newDefault(), false)
                    }.setNegativeButton("Cancel", null).show()
            }
        }.show()
    }

    private fun versions() {
        val v = proj.optJSONArray("ver")
        if (v == null || v.length() == 0) { toast("Kono version nai"); return }
        val names = Array(v.length()) { i -> v.getJSONObject(i).optString("label") + "  (" + v.getJSONObject(i).optString("when") + ")" }
        AlertDialog.Builder(this).setTitle("Restore koro").setItems(names) { _, i ->
            val snap = v.getJSONObject(i)
            saveProj()
            EngStore.snapshot(proj, "auto, restore er age")
            EngStore.restore(proj, snap)
            EngStore.save(this, proj)
            notes.setText(proj.optString("notes"))
            net.setText(proj.optString("netlist"))
            refreshAll()
            toast("Restored")
        }.show()
    }

    private fun importInv() {
        val n = Invention.list(this)
        if (n.isEmpty()) { toast("Invention Lab e kono project nai"); return }
        AlertDialog.Builder(this).setTitle("Invention project").setItems(n.toTypedArray()) { _, k ->
            val c = EngStore.importInvention(this, proj, n[k])
            notes.setText(proj.optString("notes"))
            refreshBom()
            toast(c.toString() + " ta part BOM e (AI ondaj dam)")
        }.show()
    }

    private fun bomAdd() {
        form("BOM item", listOf("Nam", "Quantity", "Unit price BDT (optional)"), listOf("", "1", "")) { v ->
            if (v[0].isNotBlank()) {
                EngStore.addBom(proj, v[0], v[1].toIntOrNull() ?: 1, EngCalc.num(v[2]) ?: 0.0, "user")
                refreshBom()
            }
        }
    }

    private fun bomRemove() {
        val b = proj.optJSONArray("bom")
        if (b == null || b.length() == 0) { toast("BOM khali"); return }
        val names = Array(b.length()) { i -> b.getJSONObject(i).optString("name") }
        AlertDialog.Builder(this).setTitle("Kon ta soriye dibe?").setItems(names) { _, i ->
            EngStore.removeBom(proj, i)
            refreshBom()
        }.show()
    }

    private fun pickLib(cb: (JSONObject) -> Unit) {
        val a = EngStore.lib(this)
        if (a.length() == 0) { toast("Library khali"); return }
        val names = Array(a.length()) { i -> a.getJSONObject(i).optString("name") }
        AlertDialog.Builder(this).setTitle("Component").setItems(names) { _, i -> cb(a.getJSONObject(i)) }.show()
    }

    private fun bomFromLib(o: JSONObject) {
        form(o.optString("name"), listOf("Quantity", "Unit price BDT"), listOf("1", o.optString("price"))) { v ->
            EngStore.addBom(proj, o.optString("name"), v[0].toIntOrNull() ?: 1, EngCalc.num(v[1]) ?: 0.0, "library")
            refreshBom()
        }
    }

    // ---------- CALC ----------

    private fun buildCalc(): View {
        val l = col()
        l.addView(tv("Formula real, kintu default (efficiency ityadi) ondaj. Result e likha thake.", 11f, Hud.dim))
        for (c in EngCalc.all) l.addView(Hud.btn(this, c.name) { calcDialog(c) }, Hud.lp(this, 6))
        return sv(l)
    }

    private fun calcDialog(c: EngCalc.Calc) {
        val box = col()
        val es = ArrayList<EditText>()
        for (lb in c.labels) {
            val e = Hud.edit(this, lb)
            box.addView(e, Hud.lp(this, 6))
            es.add(e)
        }
        val res = tv("", 14f, Hud.cyan, true)
        var lastRes = ""
        box.addView(Hud.btn(this, "Hisab koro", true) {
            try {
                lastRes = c.run(es.map { EngCalc.num(it.text.toString()) })
                res.text = lastRes
            } catch (e: Exception) {
                lastRes = ""
                res.text = "Error: " + (e.message ?: "")
            }
        }, Hud.lp(this, 10))
        box.addView(Hud.btn(this, "Project e save") {
            if (lastRes.isNotEmpty()) {
                EngStore.addCalc(proj, c.name + ": " + lastRes.replace("\n", " | "))
                EngStore.save(this, proj)
                refreshBom()
                toast("Saved")
            }
        }, Hud.lp(this, 6))
        box.addView(res, Hud.lp(this, 10))
        AlertDialog.Builder(this).setTitle(c.name).setView(sv(box)).setNegativeButton("Close", null).show()
    }

    // ---------- CIRCUIT ----------

    private fun buildCircuit(): View {
        val l = col()
        net = Hud.edit(this, "Netlist (Example button dekho)", false, true)
        net.typeface = Typeface.MONOSPACE
        net.textSize = 12f
        net.minLines = 8
        net.gravity = Gravity.TOP
        net.setText(proj.optString("netlist"))
        l.addView(net)
        val r1 = row()
        r1.addView(Hud.btn(this, "Run", true) { runSim() }, w1())
        r1.addView(Hud.btn(this, "Example") { examples() }, w1(8))
        r1.addView(Hud.btn(this, "AI circuit") {
            form("AI circuit", listOf("Ki circuit? (jemon: 9V battery, red LED, resistor soho)"), listOf("")) { v -> aiNet(v[0]) }
        }, w1(8))
        l.addView(r1, Hud.lp(this, 8))
        val r2 = row()
        r2.addView(Hud.btn(this, "Multimeter") { meter() }, w1())
        r2.addView(Hud.btn(this, "Scope CH") { pickChannels() }, w1(8))
        r2.addView(Hud.btn(this, "Tolerance") { tol() }, w1(8))
        l.addView(r2, Hud.lp(this, 6))
        resTv = tv("", 12f, Hud.txt, true)
        l.addView(resTv, Hud.lp(this, 10))
        l.addView(tv("OSCILLOSCOPE (sim er data)", 11f, Hud.cyan), Hud.lp(this, 12))
        scope = ScopeView(this)
        l.addView(scope, LinearLayout.LayoutParams(-1, Hud.dp(this, 220)))
        scopeTv = tv("", 12f, Hud.dim, true)
        l.addView(scopeTv, Hud.lp(this, 6))
        return sv(l)
    }

    private fun examples() {
        val items = arrayOf("LED + resistor", "RC filter (square wave)", "Voltage divider", "Syntax help")
        AlertDialog.Builder(this).setItems(items) { _, w ->
            when (w) {
                0 -> net.setText(EX_LED)
                1 -> net.setText(EX_RC)
                2 -> net.setText(EX_DIV)
                else -> AlertDialog.Builder(this).setTitle("Netlist syntax").setMessage(HELP)
                    .setPositiveButton("OK", null).show()
            }
        }.show()
    }

    private fun runSim() {
        if (busy) return
        val text = net.text.toString()
        saveProj()
        busy = true
        resTv.text = "Simulate hocche..."
        thread {
            try {
                val o = Sim.run(text)
                val chk = Sim.checks(o)
                ui { busy = false; last = o; showResult(o, chk) }
            } catch (e: Exception) {
                ui {
                    busy = false
                    last = null
                    resTv.text = "Error: " + (e.message ?: "")
                    scope.set(null, null, "", null, "")
                    scopeTv.text = ""
                }
            }
        }
    }

    private fun chList(o: SimOut): List<String> {
        val l = ArrayList<String>()
        for (i in 1 until o.net.nodes.size) l.add("V(" + o.net.nodes[i] + ")")
        for (e in o.net.els) l.add("I(" + e.name + ")")
        return l
    }

    private fun chData(o: SimOut, name: String): DoubleArray? {
        val vt = o.vT ?: return null
        val it2 = o.iT ?: return null
        if (name.length < 4) return null
        val n = name.substring(2, name.length - 1)
        if (name.startsWith("V(")) {
            val i = o.net.nodes.indexOfFirst { it == n }
            return if (i >= 0) vt[i] else null
        }
        if (name.startsWith("I(")) {
            val k = o.net.els.indexOfFirst { it.name == n }
            return if (k >= 0) it2[k] else null
        }
        return null
    }

    private fun showResult(o: SimOut, chk: List<String>) {
        val sb = StringBuilder("DC OPERATING POINT\n")
        for (i in 1 until o.net.nodes.size) {
            sb.append("V(").append(o.net.nodes[i]).append(") = ").append(EngCalc.f(o.vDc[i], "V")).append('\n')
        }
        for ((k, e) in o.net.els.withIndex()) {
            sb.append("I(").append(e.name).append(") = ").append(EngCalc.f(o.iDc[k], "A")).append('\n')
        }
        val t = o.t
        if (t != null) sb.append("\nTRANSIENT: ").append(t.size - 1).append(" step, ").append(EngCalc.f(t[t.size - 1], "s")).append('\n')
        for (n in o.notes) sb.append(n).append('\n')
        sb.append("\nCHECKS\n")
        if (chk.isEmpty()) sb.append("Kono warning nai. (Shudhu R power, LED/diode current, C voltage, source current check hoyeche. Transistor/IC modelled na.)")
        else for (m in chk) sb.append(m).append('\n')
        resTv.text = sb.toString()
        val names = chList(o)
        if (c1.isEmpty() || !names.contains(c1)) c1 = names.firstOrNull { it.startsWith("V(") } ?: ""
        if (c2.isEmpty() || !names.contains(c2)) c2 = names.filter { it.startsWith("V(") }.getOrNull(1) ?: ""
        updateScope(o)
    }

    private fun updateScope(o: SimOut) {
        val t = o.t
        if (t == null) {
            scope.set(null, null, "", null, "")
            scopeTv.text = "Scope er jonno netlist e '.tran step stop' line dao"
            return
        }
        val d1 = chData(o, c1)
        val d2 = chData(o, c2)
        scope.set(t, d1, c1, d2, c2)
        val sb = StringBuilder()
        if (d1 != null) sb.append("CH1 ").append(c1).append("\n").append(Sim.stats(t, d1, if (c1.startsWith("I")) "A" else "V")).append("\n")
        if (d2 != null) sb.append("CH2 ").append(c2).append("\n").append(Sim.stats(t, d2, if (c2.startsWith("I")) "A" else "V"))
        scopeTv.text = sb.toString()
    }

    private fun pickChannels() {
        val o = last
        if (o == null || o.t == null) { toast("Age .tran soho Run koro"); return }
        val ch = chList(o)
        AlertDialog.Builder(this).setTitle("CH1").setItems(ch.toTypedArray()) { _, a ->
            c1 = ch[a]
            val ch2 = listOf("(none)") + ch
            AlertDialog.Builder(this).setTitle("CH2").setItems(ch2.toTypedArray()) { _, b ->
                c2 = if (b == 0) "" else ch2[b]
                updateScope(o)
            }.show()
        }.show()
    }

    private fun meter() {
        val o = last
        if (o == null) { toast("Age Run koro"); return }
        AlertDialog.Builder(this).setTitle("Multimeter").setItems(arrayOf("Voltage (V)", "Current (A)")) { _, w ->
            if (w == 0) {
                val nn = o.net.nodes.toTypedArray()
                AlertDialog.Builder(this).setTitle("Red probe").setItems(nn) { _, r ->
                    AlertDialog.Builder(this).setTitle("Black probe").setItems(nn) { _, k -> showMeter(o, r, k) }.show()
                }.show()
            } else {
                val en = o.net.els.map { it.name }.toTypedArray()
                AlertDialog.Builder(this).setTitle("Element").setItems(en) { _, k -> showMeterI(o, k) }.show()
            }
        }.show()
    }

    private fun meterLines(arr: DoubleArray?, unit: String): String {
        if (arr == null) return ""
        var s = 0.0
        var s2 = 0.0
        for (x in arr) { s += x; s2 += x * x }
        return "\nTransient avg = " + EngCalc.f(s / arr.size, unit) + "\nTransient RMS = " + EngCalc.f(Math.sqrt(s2 / arr.size), unit)
    }

    private fun showMeter(o: SimOut, r: Int, k: Int) {
        val dc = o.vDc[r] - o.vDc[k]
        val vt = o.vT
        val arr = if (vt != null) DoubleArray(vt[r].size) { vt[r][it] - vt[k][it] } else null
        AlertDialog.Builder(this).setTitle("V(" + o.net.nodes[r] + ") - V(" + o.net.nodes[k] + ")")
            .setMessage("DC = " + EngCalc.f(dc, "V") + meterLines(arr, "V")).setPositiveButton("OK", null).show()
    }

    private fun showMeterI(o: SimOut, k: Int) {
        val arr = o.iT?.get(k)
        AlertDialog.Builder(this).setTitle("I(" + o.net.els[k].name + ")")
            .setMessage("DC = " + EngCalc.f(o.iDc[k], "A") + meterLines(arr, "A")).setPositiveButton("OK", null).show()
    }

    private fun tol() {
        AlertDialog.Builder(this).setTitle("Resistor tolerance").setItems(arrayOf("1%", "5%", "10%")) { _, w ->
            if (busy) return@setItems
            val pct = doubleArrayOf(0.01, 0.05, 0.10)[w]
            val text = net.text.toString()
            busy = true
            resTv.text = "Tolerance run hocche..."
            thread {
                try {
                    val r = Sim.tolerance(text, pct)
                    ui { busy = false; resTv.text = r }
                } catch (e: Exception) {
                    ui { busy = false; resTv.text = "Error: " + (e.message ?: "") }
                }
            }
        }.show()
    }

    private fun aiNet(desc: String) {
        if (busy || desc.isBlank()) return
        busy = true
        resTv.text = "AI netlist banachhe..."
        thread {
            try {
                var err = ""
                var res: String? = null
                val fence = "\u0060\u0060\u0060"
                for (t in 1..2) {
                    val p = NET_SPEC + "Circuit: " + desc +
                        (if (err.isEmpty()) "" else "\nYour previous attempt failed with: " + err + "\nFix it.")
                    var txt = Ai.text(this, p, false, 60000).trim()
                    if (txt.startsWith(fence)) txt = txt.substringAfter('\n', txt)
                    if (txt.endsWith(fence)) txt = txt.substringBeforeLast(fence)
                    txt = txt.trim()
                    try {
                        Sim.parse(txt)
                        res = txt
                        break
                    } catch (e: Exception) {
                        err = e.message ?: ""
                    }
                }
                val r = res
                ui {
                    busy = false
                    if (r == null) resTv.text = "AI netlist thik hoyni: " + err
                    else {
                        resTv.text = ""
                        AlertDialog.Builder(this).setTitle("AI circuit (check koro)").setMessage(r)
                            .setPositiveButton("Eta babohar koro") { _, _ -> net.setText(r); showTab(2) }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
            } catch (e: Exception) {
                ui { busy = false; resTv.text = "Error: " + (e.message ?: "").take(160) }
            }
        }
    }

    // ---------- PARTS (library) ----------

    private fun buildLib(): View {
        val l = col()
        search = Hud.edit(this, "Search (nam, category, model, spec)")
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { refreshLib() }
            override fun afterTextChanged(s: Editable?) {}
        })
        l.addView(search, Hud.lp(this, 4))
        l.addView(Hud.btn(this, "+ Notun component") { compForm(null) }, Hud.lp(this, 8))
        l.addView(tv("general = amar general jan, datasheet check koro | AI = source dekho | verified = tumi mila ocho", 11f, Hud.dim), Hud.lp(this, 6))
        libList = LinearLayout(this)
        libList.orientation = LinearLayout.VERTICAL
        l.addView(libList, Hud.lp(this, 6))
        return sv(l)
    }

    private fun statusLabel(s: String) = when (s) {
        "general" -> "general (check koro)"
        "ai_found" -> "AI found"
        "verified_user" -> "verified by you"
        else -> "tomar add kora"
    }

    private fun libGet(id: String): JSONObject? {
        val a = EngStore.lib(this)
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") == id) return a.getJSONObject(i)
        return null
    }

    private fun refreshLib() {
        libList.removeAllViews()
        val a = EngStore.lib(this)
        val q = search.text.toString().trim().lowercase()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val hay = (o.optString("name") + " " + o.optString("cat") + " " + o.optString("model") + " " + o.optString("specs")).lowercase()
            if (q.isNotEmpty() && !hay.contains(q)) continue
            val r = LinearLayout(this)
            r.orientation = LinearLayout.VERTICAL
            r.background = Hud.box(this, Hud.cardC, Color.argb(60, 0, 229, 255), 12)
            val pd = Hud.dp(this, 10)
            r.setPadding(pd, pd, pd, pd)
            val n = tv(o.optString("name"), 15f)
            n.typeface = Typeface.DEFAULT_BOLD
            r.addView(n)
            r.addView(tv(o.optString("cat") + " | " + o.optString("model") + " | " + statusLabel(o.optString("status")) +
                (if (o.optBoolean("owned")) " | amar ache" else ""), 11f, Hud.dim))
            val id = o.optString("id")
            r.setOnClickListener { libMenu(id) }
            libList.addView(r, Hud.lp(this, 6))
        }
    }

    private fun libMenu(id: String) {
        val o = libGet(id) ?: return
        val items = arrayOf("Details", "BOM e jog koro", "AI: datasheet/spec khujo (source soho)", "Edit",
            "Amar kache ache (toggle)", "Ami datasheet mila ye verify korechi", "Delete")
        AlertDialog.Builder(this).setTitle(o.optString("name")).setItems(items) { _, w ->
            when (w) {
                0 -> libDetails(o)
                1 -> bomFromLib(o)
                2 -> libResearch(o)
                3 -> compForm(o)
                4 -> { EngStore.libUpdate(this, id) { it.put("owned", !it.optBoolean("owned")) }; refreshLib() }
                5 -> { EngStore.libUpdate(this, id) { it.put("status", "verified_user") }; refreshLib() }
                else -> { EngStore.libDelete(this, id); refreshLib() }
            }
        }.show()
    }

    private fun libDetails(o: JSONObject) {
        val sb = StringBuilder()
        sb.append(o.optString("cat")).append(" | ").append(o.optString("mfr")).append(" | ").append(o.optString("model"))
            .append("\nStatus: ").append(statusLabel(o.optString("status"))).append("\n\n").append(o.optString("specs"))
        if (o.optString("datasheet").isNotBlank()) sb.append("\n\nDatasheet: ").append(o.optString("datasheet"))
        if (o.optString("price").isNotBlank()) sb.append("\nPrice: ").append(o.optString("price")).append(" BDT")
        if (o.optString("ai_note").isNotBlank()) sb.append("\n\nAI search (unverified):\n").append(o.optString("ai_note"))
        val src = o.optJSONArray("sources")
        if (src != null && src.length() > 0) {
            sb.append("\n\nSources:\n")
            for (i in 0 until src.length()) sb.append("- ").append(src.optString(i)).append("\n")
        }
        AlertDialog.Builder(this).setTitle(o.optString("name")).setMessage(sb.toString()).setPositiveButton("OK", null).show()
    }

    private fun libResearch(o: JSONObject) {
        if (busy) return
        busy = true
        toast("Khujchi (30-60 second)...")
        val id = o.optString("id")
        val q = (o.optString("mfr") + " " + o.optString("model").ifBlank { o.optString("name") }).trim()
        thread {
            try {
                val r = EngStore.research(this, q)
                val srcArr = JSONArray()
                for (s in r.second) srcArr.put(s.first + " | " + s.second)
                EngStore.libUpdate(this, id) {
                    it.put("ai_note", r.first)
                    it.put("sources", srcArr)
                    if (it.optString("status") != "verified_user") it.put("status", "ai_found")
                }
                ui { busy = false; refreshLib(); libDetails(libGet(id) ?: o) }
            } catch (e: Exception) {
                ui { busy = false; toast("Search error: " + (e.message ?: "").take(120)) }
            }
        }
    }

    private fun compForm(o: JSONObject?) {
        form(if (o == null) "Notun component" else "Edit",
            listOf("Nam", "Category", "Manufacturer", "Model", "Specs (datasheet theke)", "Datasheet URL", "Price BDT (optional)"),
            listOf(o?.optString("name") ?: "", o?.optString("cat") ?: "", o?.optString("mfr") ?: "",
                o?.optString("model") ?: "", o?.optString("specs") ?: "", o?.optString("datasheet") ?: "",
                o?.optString("price") ?: ""), setOf(4)) { v ->
            if (v[0].isBlank()) return@form
            if (o == null) {
                EngStore.libAdd(this, JSONObject().put("id", System.currentTimeMillis().toString()).put("name", v[0])
                    .put("cat", v[1]).put("mfr", v[2]).put("model", v[3]).put("specs", v[4]).put("datasheet", v[5])
                    .put("pinout", "").put("price", v[6]).put("status", "user").put("owned", false)
                    .put("ai_note", "").put("sources", JSONArray()))
            } else {
                EngStore.libUpdate(this, o.optString("id")) {
                    it.put("name", v[0]).put("cat", v[1]).put("mfr", v[2]).put("model", v[3])
                        .put("specs", v[4]).put("datasheet", v[5]).put("price", v[6])
                }
            }
            refreshLib()
        }
    }
}

class ScopeView(ctx: Context) : View(ctx) {
    private var t: DoubleArray? = null
    private var a: DoubleArray? = null
    private var b: DoubleArray? = null
    private var na = ""
    private var nb = ""
    private val gridP = Paint().apply { color = Color.argb(60, 0, 229, 255); strokeWidth = 1f }
    private val pa = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 255); strokeWidth = 3f; style = Paint.Style.STROKE
    }
    private val pb = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 225, 60); strokeWidth = 3f; style = Paint.Style.STROKE
    }
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f }

    fun set(t: DoubleArray?, a: DoubleArray?, na: String, b: DoubleArray?, nb: String) {
        this.t = t
        this.a = a
        this.b = b
        this.na = na
        this.nb = nb
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(3, 8, 12))
        val w = width.toFloat()
        val h = height.toFloat()
        for (i in 0..10) c.drawLine(w * i / 10f, 0f, w * i / 10f, h, gridP)
        for (i in 0..8) c.drawLine(0f, h * i / 8f, w, h * i / 8f, gridP)
        val tt = t
        if (tt == null || tt.size < 2) {
            tp.color = Color.rgb(150, 190, 205)
            c.drawText("Scope: .tran soho Run koro", 20f, h / 2, tp)
            return
        }
        trace(c, tt, a, pa, na, 0, w, h)
        trace(c, tt, b, pb, nb, 1, w, h)
        tp.color = Color.rgb(150, 190, 205)
        c.drawText("0 .. " + EngCalc.f(tt[tt.size - 1], "s"), w - 260f, h - 8f, tp)
    }

    private fun trace(c: Canvas, tt: DoubleArray, y: DoubleArray?, p: Paint, name: String, row: Int, w: Float, h: Float) {
        if (y == null || y.size != tt.size) return
        var mn = y[0]
        var mx = y[0]
        for (v in y) {
            if (v < mn) mn = v
            if (v > mx) mx = v
        }
        if (mx - mn < 1e-12) mx = mn + 1.0
        val span = tt[tt.size - 1] - tt[0]
        val path = Path()
        for (i in y.indices) {
            val x = ((tt[i] - tt[0]) / span * w).toFloat()
            val yy = (h * 0.92 - (y[i] - mn) / (mx - mn) * h * 0.80).toFloat()
            if (i == 0) path.moveTo(x, yy) else path.lineTo(x, yy)
        }
        c.drawPath(path, p)
        tp.color = p.color
        c.drawText(name + "  " + EngCalc.f(mn) + " .. " + EngCalc.f(mx), 12f, 30f + row * 30f, tp)
    }
}
