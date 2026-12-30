package com.example.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object EngStore {
    private fun dir(c: Context): File {
        val d = File(c.filesDir, "eng")
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun clean(s: String): String = s.trim().replace(Regex("[^\\p{L}\\p{N}_ -]"), "_").take(40).ifBlank { "project" }
    fun now(): String = SimpleDateFormat("d MMM HH:mm", Locale.ENGLISH).format(Date())

    // ---------- projects ----------

    fun projects(c: Context): List<String> {
        val f = dir(c).listFiles { x -> x.name.endsWith(".json") } ?: return emptyList()
        return f.sortedByDescending { it.lastModified() }.map { it.name.removeSuffix(".json") }
    }

    fun load(c: Context, n: String): JSONObject? {
        val f = File(dir(c), clean(n) + ".json")
        return try { if (f.exists()) JSONObject(f.readText()) else null } catch (e: Exception) { null }
    }

    fun save(c: Context, p: JSONObject) {
        File(dir(c), clean(p.optString("name")) + ".json").writeText(p.toString())
    }

    fun delete(c: Context, n: String) {
        File(dir(c), clean(n) + ".json").delete()
    }

    fun create(name: String): JSONObject = JSONObject().put("name", clean(name)).put("notes", "")
        .put("netlist", "").put("bom", JSONArray()).put("calcs", JSONArray()).put("ver", JSONArray())

    fun snapshot(p: JSONObject, label: String) {
        val v = p.optJSONArray("ver") ?: JSONArray().also { p.put("ver", it) }
        v.put(JSONObject().put("when", now()).put("label", label).put("netlist", p.optString("netlist"))
            .put("notes", p.optString("notes")).put("bom", JSONArray(p.optJSONArray("bom")?.toString() ?: "[]")))
        while (v.length() > 12) v.remove(0)
    }

    fun restore(p: JSONObject, s: JSONObject) {
        p.put("netlist", s.optString("netlist"))
        p.put("notes", s.optString("notes"))
        p.put("bom", JSONArray(s.optJSONArray("bom")?.toString() ?: "[]"))
    }

    fun addCalc(p: JSONObject, s: String) {
        val a = p.optJSONArray("calcs") ?: JSONArray().also { p.put("calcs", it) }
        a.put(s)
        while (a.length() > 30) a.remove(0)
    }

    // ---------- BOM ----------

    fun addBom(p: JSONObject, name: String, qty: Int, price: Double, src: String) {
        val b = p.optJSONArray("bom") ?: JSONArray().also { p.put("bom", it) }
        for (i in 0 until b.length()) {
            val o = b.getJSONObject(i)
            if (o.optString("name").equals(name, true)) {
                o.put("qty", o.optInt("qty", 1) + qty)
                return
            }
        }
        b.put(JSONObject().put("name", name).put("qty", qty).put("price", price).put("src", src))
    }

    fun removeBom(p: JSONObject, idx: Int) {
        val b = p.optJSONArray("bom") ?: return
        val n = JSONArray()
        for (i in 0 until b.length()) if (i != idx) n.put(b.getJSONObject(i))
        p.put("bom", n)
    }

    fun bomTotal(p: JSONObject): Double {
        val b = p.optJSONArray("bom") ?: return 0.0
        var t = 0.0
        for (i in 0 until b.length()) {
            val o = b.getJSONObject(i)
            t += o.optInt("qty", 1) * o.optDouble("price", 0.0)
        }
        return t
    }

    private fun srcLabel(s: String) = when (s) {
        "ai_estimate" -> "AI ondaj"
        "library" -> "library"
        else -> "tumi"
    }

    fun bomText(p: JSONObject): String {
        val b = p.optJSONArray("bom")
        if (b == null || b.length() == 0) return "BOM khali"
        val sb = StringBuilder()
        for (i in 0 until b.length()) {
            val o = b.getJSONObject(i)
            val q = o.optInt("qty", 1)
            val pr = o.optDouble("price", 0.0)
            sb.append(i + 1).append(". ").append(q).append("x ").append(o.optString("name")).append("  @ ")
                .append(EngCalc.d(pr, 0)).append(" = ").append(EngCalc.d(q * pr, 0)).append(" BDT  [")
                .append(srcLabel(o.optString("src"))).append("]\n")
        }
        sb.append("TOTAL ~ ").append(EngCalc.d(bomTotal(p), 0)).append(" BDT (dam ondaj, dokane check koro)")
        return sb.toString()
    }

    fun bomCsv(p: JSONObject): String {
        val sb = StringBuilder("name,qty,unit_price_bdt,total_bdt,source\n")
        val b = p.optJSONArray("bom") ?: return sb.toString()
        for (i in 0 until b.length()) {
            val o = b.getJSONObject(i)
            val q = o.optInt("qty", 1)
            val pr = o.optDouble("price", 0.0)
            sb.append("\"").append(o.optString("name").replace("\"", "\"\"")).append("\",").append(q).append(',')
                .append(EngCalc.d(pr, 2)).append(',').append(EngCalc.d(q * pr, 2)).append(',')
                .append(srcLabel(o.optString("src"))).append('\n')
        }
        return sb.toString()
    }

    fun markdown(p: JSONObject): String {
        val fence = "\u0060\u0060\u0060"
        val sb = StringBuilder("# " + p.optString("name") + "\n\n")
        val n = p.optString("notes")
        if (n.isNotBlank()) sb.append(n).append("\n\n")
        sb.append("## BOM\n\n").append(bomText(p)).append("\n\n")
        val nl = p.optString("netlist")
        if (nl.isNotBlank()) sb.append("## Circuit netlist\n\n").append(fence).append("\n").append(nl).append("\n").append(fence).append("\n\n")
        val ca = p.optJSONArray("calcs")
        if (ca != null && ca.length() > 0) {
            sb.append("## Calculations\n\n")
            for (i in 0 until ca.length()) sb.append("- ").append(ca.optString(i)).append("\n")
        }
        return sb.toString()
    }

    fun importInvention(c: Context, p: JSONObject, name: String): Int {
        val inv = Invention.load(c, name) ?: return 0
        val parts = inv.optJSONArray("parts") ?: return 0
        var n = 0
        for (i in 0 until parts.length()) {
            val o = parts.getJSONObject(i)
            val nm = o.optString("name")
            if (nm.isBlank()) continue
            addBom(p, nm, maxOf(1, o.optInt("qty", 1)), o.optInt("est_bdt", 0).toDouble(), "ai_estimate")
            n++
        }
        val old = p.optString("notes")
        p.put("notes", (if (old.isBlank()) "" else old + "\n\n") + "Invention project: " + inv.optString("title") +
            "\n" + inv.optString("summary"))
        return n
    }

    // ---------- component library ----------

    private fun comp(id: String, name: String, cat: String, mfr: String, model: String, specs: String): JSONObject =
        JSONObject().put("id", id).put("name", name).put("cat", cat).put("mfr", mfr).put("model", model)
            .put("specs", specs).put("datasheet", "").put("pinout", "").put("price", "").put("status", "general")
            .put("owned", false).put("ai_note", "").put("sources", JSONArray())

    private fun seeds(): JSONArray = JSONArray()
        .put(comp("s1", "Arduino Uno R3", "Microcontroller board", "Arduino", "Uno R3",
            "MCU: ATmega328P\nLogic level: 5 V\nClock: 16 MHz\nFlash 32 KB, SRAM 2 KB, EEPROM 1 KB\nDigital I/O: 14 (6 PWM)\nAnalog inputs: 6\nDC current per I/O pin: 20 mA\nInput voltage (recommended): 7-12 V"))
        .put(comp("s2", "LM7805 regulator (generic)", "Voltage regulator", "various", "LM7805",
            "Fixed 5 V linear regulator\nOutput current: about 1 A to 1.5 A (maker dependent)\nNeeds Vin a few volts above 5 V (dropout about 2 V)\nWaste power becomes heat: P = (Vin - 5) x I"))
        .put(comp("s3", "1N4007 diode", "Rectifier diode", "various", "1N4007",
            "Max repetitive reverse voltage: 1000 V\nAverage forward current: 1 A\nForward voltage: about 1 V at rated current"))
        .put(comp("s4", "L298N dual H-bridge", "Motor driver IC", "STMicroelectronics", "L298N",
            "Motor supply: up to 46 V\nDC current: 2 A per bridge, 4 A total\nLogic supply: 5 V\nModule boards add their own voltage drop"))
        .put(comp("s5", "HC-SR04 ultrasonic sensor", "Sensor module", "various", "HC-SR04",
            "Supply: 5 V DC\nWorking current: about 15 mA\nRange: about 2 cm to 400 cm\nMeasuring angle: about 15 degrees\nTrigger: 10 us pulse on TRIG, echo pulse width on ECHO"))
        .put(comp("s6", "LED 5 mm (generic)", "LED", "various", "5mm",
            "Typical max continuous current: 20 mA\nTypical forward voltage: red about 1.8-2.2 V, green about 2.0-3.0 V, blue/white about 3.0-3.4 V\nAlways use a series resistor"))

    fun lib(c: Context): JSONArray {
        val f = File(dir(c), "library.dat")
        if (!f.exists()) {
            val s = seeds()
            f.writeText(s.toString())
            return s
        }
        return try { JSONArray(f.readText()) } catch (e: Exception) { JSONArray() }
    }

    fun libSave(c: Context, a: JSONArray) {
        File(dir(c), "library.dat").writeText(a.toString())
    }

    fun libAdd(c: Context, o: JSONObject) {
        val a = lib(c)
        a.put(o)
        libSave(c, a)
    }

    fun libUpdate(c: Context, id: String, fn: (JSONObject) -> Unit) {
        val a = lib(c)
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.optString("id") == id) {
                fn(o)
                libSave(c, a)
                return
            }
        }
    }

    fun libDelete(c: Context, id: String) {
        val a = lib(c)
        val n = JSONArray()
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") != id) n.put(a.getJSONObject(i))
        libSave(c, n)
    }

    fun research(c: Context, q: String): Pair<String, List<Pair<String, String>>> {
        val key = Secure.prefs(c).getString("k", "")?.trim().orEmpty()
        if (key.isEmpty()) throw Exception("Gemini key nai")
        val prompt = "Find the official datasheet or manufacturer or distributor page for: " + q + ". " +
            "Report ONLY facts that appear on a page you found (supply voltage, current limits, pinout, dimensions). " +
            "If a value is not stated there, write 'not found'. Never guess or use memory. Under 150 words, plain text."
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        var last: Exception? = null
        for (m in listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite")) {
            try {
                val txt = Ai.httpPost("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent",
                    mapOf("x-goog-api-key" to key), body.toString(), 60000)
                val cand = JSONObject(txt).getJSONArray("candidates").getJSONObject(0)
                val ps = cand.getJSONObject("content").getJSONArray("parts")
                val sb = StringBuilder()
                for (i in 0 until ps.length()) sb.append(ps.getJSONObject(i).optString("text"))
                val src = ArrayList<Pair<String, String>>()
                val ch = cand.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
                if (ch != null) {
                    for (i in 0 until ch.length()) {
                        val w = ch.getJSONObject(i).optJSONObject("web") ?: continue
                        src.add(Pair(w.optString("title"), w.optString("uri")))
                    }
                }
                return Pair(sb.toString().trim(), src.take(5))
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: Exception("Search error")
    }
}
