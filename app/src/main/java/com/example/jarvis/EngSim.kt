package com.example.jarvis

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class El(
    val type: Char,
    val name: String,
    val a: Int,
    val b: Int,
    var value: Double,
    val src: String = "dc",
    val sp: DoubleArray = DoubleArray(0),
    val lim: Double = 0.0,
    val led: Boolean = false,
    val vf: Double = 0.0
) {
    val nn: Double get() = if (led) 2.0 else 1.0
    val isat: Double get() = if (led) 0.01 / exp(vf / (2.0 * Sim.VT)) else 1e-14
}

class Net(val els: List<El>, val nodes: List<String>, val tstep: Double, val tstop: Double)

class SimOut(
    val net: Net,
    val vDc: DoubleArray,
    val iDc: DoubleArray,
    val t: DoubleArray?,
    val vT: Array<DoubleArray>?,
    val iT: Array<DoubleArray>?,
    val notes: List<String>
)

private fun pnjlim(vnew: Double, vold: Double, vt: Double, vcrit: Double): Double {
    if (vnew > vcrit && abs(vnew - vold) > 2.0 * vt) {
        if (vold > 0.0) {
            val arg = 1.0 + (vnew - vold) / vt
            return if (arg > 0.0) vold + vt * ln(arg) else vcrit
        }
        return vt * ln(vnew / vt)
    }
    return vnew
}

private class Solver(val net: Net) {
    val nn = net.nodes.size
    val vsrc = net.els.count { it.type == 'V' }
    val n = (nn - 1) + vsrc
    val vd = DoubleArray(net.els.size)
    val cv = DoubleArray(net.els.size)
    val il = DoubleArray(net.els.size)
    val nonlin = net.els.any { it.type == 'D' }

    fun volt(x: DoubleArray, i: Int): Double = if (i == 0) 0.0 else x[i - 1]

    private fun srcVal(e: El, t: Double, dc: Boolean): Double {
        if (dc || e.src == "dc") return e.value
        return if (e.src == "pulse") {
            val ph = (t * e.sp[2]) % 1.0
            if (ph < e.sp[3]) e.sp[1] else e.sp[0]
        } else {
            e.sp[0] + e.sp[1] * sin(2.0 * Math.PI * e.sp[2] * t)
        }
    }

    private fun build(t: Double, dt: Double, dc: Boolean): Pair<Array<DoubleArray>, DoubleArray> {
        val m = Array(n) { DoubleArray(n) }
        val z = DoubleArray(n)
        fun g(a: Int, b: Int, gv: Double) {
            if (a > 0) m[a - 1][a - 1] += gv
            if (b > 0) m[b - 1][b - 1] += gv
            if (a > 0 && b > 0) {
                m[a - 1][b - 1] -= gv
                m[b - 1][a - 1] -= gv
            }
        }
        fun cur(a: Int, b: Int, i: Double) {
            if (a > 0) z[a - 1] -= i
            if (b > 0) z[b - 1] += i
        }
        for (k in 0 until nn - 1) m[k][k] += 1e-12
        var vi = 0
        for ((k, e) in net.els.withIndex()) {
            when (e.type) {
                'R' -> g(e.a, e.b, 1.0 / e.value)
                'C' -> if (!dc) {
                    val gc = e.value / dt
                    g(e.a, e.b, gc)
                    cur(e.a, e.b, -gc * cv[k])
                }
                'L' -> if (dc) g(e.a, e.b, 1000.0) else {
                    val gl = dt / e.value
                    g(e.a, e.b, gl)
                    cur(e.a, e.b, il[k])
                }
                'I' -> cur(e.a, e.b, e.value)
                'V' -> {
                    val r = (nn - 1) + vi
                    vi++
                    if (e.a > 0) { m[e.a - 1][r] += 1.0; m[r][e.a - 1] += 1.0 }
                    if (e.b > 0) { m[e.b - 1][r] -= 1.0; m[r][e.b - 1] -= 1.0 }
                    z[r] = srcVal(e, t, dc)
                }
                'D' -> {
                    val nvt = e.nn * Sim.VT
                    val v = vd[k]
                    val ex = exp(min(v / nvt, 80.0))
                    val id = e.isat * (ex - 1.0)
                    val gd = e.isat / nvt * ex + 1e-12
                    g(e.a, e.b, gd)
                    cur(e.a, e.b, id - gd * v)
                }
            }
        }
        return Pair(m, z)
    }

    private fun gauss(m: Array<DoubleArray>, z: DoubleArray): DoubleArray {
        val sz = z.size
        for (c in 0 until sz) {
            var p = c
            var mx = abs(m[c][c])
            for (r in c + 1 until sz) if (abs(m[r][c]) > mx) { mx = abs(m[r][c]); p = r }
            if (mx < 1e-18) throw Exception("Circuit solve hoyni (floating node, V-source loop ba short)")
            if (p != c) {
                val tr = m[p]; m[p] = m[c]; m[c] = tr
                val tz = z[p]; z[p] = z[c]; z[c] = tz
            }
            for (r in c + 1 until sz) {
                val f = m[r][c] / m[c][c]
                if (f != 0.0) {
                    for (k in c until sz) m[r][k] -= f * m[c][k]
                    z[r] -= f * z[c]
                }
            }
        }
        val x = DoubleArray(sz)
        for (r in sz - 1 downTo 0) {
            var s = z[r]
            for (k in r + 1 until sz) s -= m[r][k] * x[k]
            x[r] = s / m[r][r]
        }
        return x
    }

    fun point(t: Double, dt: Double, dc: Boolean): DoubleArray {
        var prev: DoubleArray? = null
        for (iter in 0 until 150) {
            val bz = build(t, dt, dc)
            val x = gauss(bz.first, bz.second)
            if (!nonlin) return x
            var ok = prev != null
            val pv = prev
            if (pv != null) {
                for (i in 0 until nn - 1) {
                    if (abs(x[i] - pv[i]) > 1e-6 + 1e-3 * abs(x[i])) { ok = false; break }
                }
            }
            for ((k, e) in net.els.withIndex()) {
                if (e.type == 'D') {
                    val nvt = e.nn * Sim.VT
                    val vnew = volt(x, e.a) - volt(x, e.b)
                    val vcrit = nvt * ln(nvt / (sqrt(2.0) * e.isat))
                    vd[k] = pnjlim(vnew, vd[k], nvt, vcrit)
                }
            }
            if (ok) return x
            prev = x
        }
        throw Exception("Diode/LED circuit converge hoyni")
    }

    fun currents(x: DoubleArray, dt: Double, dc: Boolean): DoubleArray {
        val c = DoubleArray(net.els.size)
        var vi = 0
        for ((k, e) in net.els.withIndex()) {
            val v = volt(x, e.a) - volt(x, e.b)
            c[k] = when (e.type) {
                'R' -> v / e.value
                'C' -> if (dc) 0.0 else (e.value / dt) * (v - cv[k])
                'L' -> if (dc) 1000.0 * v else il[k] + dt / e.value * v
                'I' -> e.value
                'V' -> {
                    val r = x[(nn - 1) + vi]
                    vi++
                    -r
                }
                else -> e.isat * (exp(min(v / (e.nn * Sim.VT), 80.0)) - 1.0)
            }
        }
        return c
    }

    fun accept(x: DoubleArray, c: DoubleArray) {
        for ((k, e) in net.els.withIndex()) {
            when (e.type) {
                'C' -> cv[k] = volt(x, e.a) - volt(x, e.b)
                'L' -> il[k] = c[k]
                'D' -> vd[k] = volt(x, e.a) - volt(x, e.b)
            }
        }
    }
}

object Sim {
    const val VT = 0.025852
    val ledV = mapOf("red" to 1.9, "orange" to 2.0, "yellow" to 2.1, "green" to 2.2, "blue" to 3.0, "white" to 3.0)

    private fun at(p: List<String>, i: Int, what: String): Double =
        EngCalc.num(p.getOrNull(i) ?: "") ?: throw Exception(what + " er maan nai ba bhul")

    fun parse(text: String): Net {
        val map = HashMap<String, Int>()
        val nodes = ArrayList<String>()
        nodes.add("0")
        fun node(s: String): Int {
            val k = s.lowercase()
            if (k == "0" || k == "gnd") return 0
            return map.getOrPut(k) {
                nodes.add(s)
                nodes.size - 1
            }
        }
        val els = ArrayList<El>()
        val seen = HashSet<String>()
        var ts = 0.0
        var te = 0.0
        var ln = 0
        for (raw in text.lines()) {
            ln++
            val line = raw.substringBefore(';').trim()
            if (line.isEmpty() || line[0] == '*' || line[0] == '#') continue
            val tk = line.split(Regex("\\s+"))
            val head = tk[0]
            try {
                if (head.startsWith(".")) {
                    when (head.lowercase()) {
                        ".tran" -> {
                            ts = at(tk, 1, "tstep")
                            te = at(tk, 2, "tstop")
                        }
                        ".end" -> {}
                        else -> throw Exception("Directive chini na: " + head)
                    }
                    continue
                }
                val kv = HashMap<String, Double>()
                val pos = ArrayList<String>()
                for (i in 1 until tk.size) {
                    val x = tk[i]
                    if (x.contains('=')) {
                        kv[x.substringBefore('=').lowercase()] =
                            EngCalc.num(x.substringAfter('=')) ?: throw Exception("'" + x + "' er maan bhul")
                    } else {
                        pos.add(x)
                    }
                }
                if (!seen.add(head.lowercase())) throw Exception("Nam duplicate: " + head)
                val up = head.uppercase()
                val a = node(pos.getOrNull(0) ?: throw Exception("node nai"))
                val b = node(pos.getOrNull(1) ?: throw Exception("node nai"))
                val el: El = when {
                    up.startsWith("LED") -> {
                        val col = pos.getOrNull(2)?.lowercase() ?: "red"
                        val vf = ledV[col] ?: EngCalc.num(col) ?: 2.0
                        El('D', head, a, b, 0.0, lim = kv["imax"] ?: 0.02, led = true, vf = vf)
                    }
                    up[0] == 'R' -> {
                        val x = at(pos, 2, "R")
                        if (x <= 0.0) throw Exception("R positive hote hobe")
                        El('R', head, a, b, x, lim = kv["p"] ?: 0.25)
                    }
                    up[0] == 'C' -> {
                        val x = at(pos, 2, "C")
                        if (x <= 0.0) throw Exception("C positive hote hobe")
                        El('C', head, a, b, x, lim = kv["vmax"] ?: 0.0)
                    }
                    up[0] == 'L' -> {
                        val x = at(pos, 2, "L")
                        if (x <= 0.0) throw Exception("L positive hote hobe")
                        El('L', head, a, b, x)
                    }
                    up[0] == 'V' -> {
                        val k0 = (pos.getOrNull(2) ?: throw Exception("V er maan nai")).lowercase()
                        val im = kv["imax"] ?: 0.0
                        when (k0) {
                            "dc" -> El('V', head, a, b, at(pos, 3, "V"), lim = im)
                            "pulse" -> {
                                val sp = doubleArrayOf(at(pos, 3, "low"), at(pos, 4, "high"), at(pos, 5, "freq"),
                                    (EngCalc.num(pos.getOrNull(6) ?: "") ?: 50.0) / 100.0)
                                if (sp[2] <= 0.0) throw Exception("freq positive hote hobe")
                                El('V', head, a, b, sp[0], "pulse", sp, im)
                            }
                            "sin" -> {
                                val sp = doubleArrayOf(at(pos, 3, "offset"), at(pos, 4, "amp"), at(pos, 5, "freq"))
                                if (sp[2] <= 0.0) throw Exception("freq positive hote hobe")
                                El('V', head, a, b, sp[0], "sin", sp, im)
                            }
                            else -> El('V', head, a, b, at(pos, 2, "V"), lim = im)
                        }
                    }
                    up[0] == 'I' -> El('I', head, a, b, at(pos, 2, "I"))
                    up[0] == 'D' -> El('D', head, a, b, 0.0, lim = kv["imax"] ?: 0.0)
                    else -> throw Exception("Element chini na (R C L V I D LED): " + head)
                }
                if (a == b) throw Exception("Element er dui pa ek e node e")
                els.add(el)
            } catch (e: Exception) {
                throw Exception("Line " + ln + ": " + (e.message ?: ""))
            }
        }
        if (els.isEmpty()) throw Exception("Netlist khali")
        if (nodes.size < 2) throw Exception("Kompokkhe ekta non-ground node lagbe")
        if (els.none { it.a == 0 || it.b == 0 }) throw Exception("Ground (0 ba gnd) e kichu connect koro")
        if ((ts > 0.0) != (te > 0.0) || (ts > 0.0 && te < ts)) throw Exception(".tran step stop bhul")
        return Net(els, nodes, ts, te)
    }

    fun run(text: String): SimOut {
        val net = parse(text)
        if (net.els.size > 80) throw Exception("Onek boro circuit (max 80 element)")
        val s = Solver(net)
        val xd = s.point(0.0, 0.0, true)
        val iDc = s.currents(xd, 0.0, true)
        val vDc = DoubleArray(net.nodes.size) { s.volt(xd, it) }
        s.accept(xd, iDc)
        val notes = ArrayList<String>()
        if (net.tstep <= 0.0 || net.tstop <= 0.0) return SimOut(net, vDc, iDc, null, null, null, notes)

        var dt = net.tstep
        val maxSteps = min(4000, max(200, (3e8 / (s.n.toDouble() * s.n * s.n + 1.0)).toInt()))
        var steps = Math.ceil(net.tstop / dt).toInt()
        if (steps > maxSteps) {
            dt = net.tstop / maxSteps
            steps = maxSteps
            notes.add("Step beshi, dt boro kore " + EngCalc.f(dt, "s") + " kora holo")
        }
        val ts = DoubleArray(steps + 1)
        val vt = Array(net.nodes.size) { DoubleArray(steps + 1) }
        val it2 = Array(net.els.size) { DoubleArray(steps + 1) }
        fun rec(k: Int, x: DoubleArray, c: DoubleArray) {
            for (i in vt.indices) vt[i][k] = s.volt(x, i)
            for (j in c.indices) it2[j][k] = c[j]
        }
        rec(0, xd, iDc)
        for (k in 1..steps) {
            val tt = k * dt
            val x = s.point(tt, dt, false)
            val c = s.currents(x, dt, false)
            s.accept(x, c)
            ts[k] = tt
            rec(k, x, c)
        }
        notes.add("Transient: Backward-Euler, dt = " + EngCalc.f(dt, "s") + " (ondaj model)")
        return SimOut(net, vDc, iDc, ts, vt, it2, notes)
    }

    fun checks(o: SimOut): List<String> {
        val m = ArrayList<String>()
        for ((k, e) in o.net.els.withIndex()) {
            var pk = abs(o.iDc[k])
            val arr = o.iT?.get(k)
            if (arr != null) for (x in arr) pk = max(pk, abs(x))
            if (e.type == 'R' && e.lim > 0.0) {
                val p = pk * pk * e.value
                if (p > e.lim) m.add("! " + e.name + ": " + EngCalc.f(p, "W") + " > rating " + EngCalc.f(e.lim, "W") +
                    " (boro watt er resistor ba boro value nao)")
            } else if (e.type == 'D' && e.lim > 0.0) {
                if (pk > e.lim) m.add("! " + e.name + ": " + EngCalc.f(pk, "A") + " > max " + EngCalc.f(e.lim, "A") +
                    " (series resistor lagbe ba boro koro)")
            } else if (e.type == 'C' && e.lim > 0.0) {
                var vm = abs(o.vDc[e.a] - o.vDc[e.b])
                val vt = o.vT
                if (vt != null) for (i in vt[e.a].indices) vm = max(vm, abs(vt[e.a][i] - vt[e.b][i]))
                if (vm > e.lim) m.add("! " + e.name + ": " + EngCalc.f(vm, "V") + " > vmax " + EngCalc.f(e.lim, "V"))
            } else if (e.type == 'V') {
                if (e.lim > 0.0 && pk > e.lim) m.add("! " + e.name + ": " + EngCalc.f(pk, "A") + " > imax " + EngCalc.f(e.lim, "A"))
                else if (pk > 10.0) m.add("! " + e.name + ": " + EngCalc.f(pk, "A") + " (short circuit hote pare)")
            }
        }
        return m
    }

    fun tolerance(text: String, pct: Double, runs: Int = 60): String {
        val net = parse(text)
        val nn = net.nodes.size
        val orig = net.els.map { it.value }
        val s0 = Solver(net)
        val x0 = s0.point(0.0, 0.0, true)
        val nom = DoubleArray(nn) { s0.volt(x0, it) }
        val mn = DoubleArray(nn) { 1e18 }
        val mx = DoubleArray(nn) { -1e18 }
        val rnd = java.util.Random(42)
        try {
            for (r in 0 until runs) {
                for ((k, e) in net.els.withIndex()) {
                    if (e.type == 'R') e.value = orig[k] * (1.0 + pct * (2.0 * rnd.nextDouble() - 1.0))
                }
                val s = Solver(net)
                val x = s.point(0.0, 0.0, true)
                for (i in 0 until nn) {
                    val v = s.volt(x, i)
                    mn[i] = min(mn[i], v)
                    mx[i] = max(mx[i], v)
                }
            }
        } finally {
            for ((k, e) in net.els.withIndex()) e.value = orig[k]
        }
        val sb = StringBuilder("TOLERANCE (shudhu R +-" + EngCalc.d(pct * 100.0, 0) + "%, " + runs + " random run)\n")
        for (i in 1 until nn) {
            sb.append("V(").append(net.nodes[i]).append("): ").append(EngCalc.f(mn[i], "V")).append(" .. ")
                .append(EngCalc.f(mx[i], "V")).append("  (nominal ").append(EngCalc.f(nom[i], "V")).append(")\n")
        }
        sb.append("C, LED, source tolerance dhora hoyni.")
        return sb.toString()
    }

    fun stats(t: DoubleArray, y: DoubleArray, unit: String): String {
        if (y.isEmpty() || t.size != y.size) return ""
        var mn = y[0]
        var mx = y[0]
        var s = 0.0
        var s2 = 0.0
        for (x in y) {
            mn = min(mn, x)
            mx = max(mx, x)
            s += x
            s2 += x * x
        }
        val mid = (mn + mx) / 2.0
        var first = 0.0
        var lastT = 0.0
        var cnt = 0
        if (mx - mn > 1e-9) {
            for (i in 1 until y.size) {
                if (y[i - 1] < mid && y[i] >= mid) {
                    val tt = t[i - 1] + (mid - y[i - 1]) / (y[i] - y[i - 1]) * (t[i] - t[i - 1])
                    if (cnt == 0) first = tt
                    lastT = tt
                    cnt++
                }
            }
        }
        return "min " + EngCalc.f(mn, unit) + "  max " + EngCalc.f(mx, unit) + "\npk-pk " + EngCalc.f(mx - mn, unit) +
            "  avg " + EngCalc.f(s / y.size, unit) + "  rms " + EngCalc.f(sqrt(s2 / y.size), unit) +
            (if (cnt >= 3) "\nfreq ~ " + EngCalc.f((cnt - 1) / (lastT - first), "Hz") else "")
    }
}
