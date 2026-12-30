package com.example.jarvis

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round

object EngCalc {
    class Calc(val name: String, val labels: List<String>, val run: (List<Double?>) -> String)

    private val e24 = doubleArrayOf(1.0, 1.1, 1.2, 1.3, 1.5, 1.6, 1.8, 2.0, 2.2, 2.4, 2.7, 3.0, 3.3, 3.6, 3.9,
        4.3, 4.7, 5.1, 5.6, 6.2, 6.8, 7.5, 8.2, 9.1)

    fun num(s: String): Double? {
        val t = s.trim().replace(",", "").replace("\u00b5", "u")
        if (t.isEmpty()) return null
        t.toDoubleOrNull()?.let { return it }
        val m = Regex("^([-+]?\\d*\\.?\\d+(?:[eE][-+]?\\d+)?)\\s*(meg|[TGMkKmunpf])?[A-Za-z\u03a9]*$").find(t)
            ?: return null
        val v = m.groupValues[1].toDoubleOrNull() ?: return null
        val k = when (m.groupValues[2]) {
            "T" -> 1e12
            "G" -> 1e9
            "M", "meg" -> 1e6
            "k", "K" -> 1e3
            "m" -> 1e-3
            "u" -> 1e-6
            "n" -> 1e-9
            "p" -> 1e-12
            "f" -> 1e-15
            else -> 1.0
        }
        return v * k
    }

    fun d(x: Double, n: Int = 2): String = String.format(Locale.US, "%." + n + "f", x)

    fun f(v: Double, u: String = ""): String {
        if (v.isNaN() || v.isInfinite()) return "?"
        if (v == 0.0) return ("0 " + u).trim()
        val a = abs(v)
        val (m, p) = when {
            a >= 1e9 -> Pair(1e9, "G")
            a >= 1e6 -> Pair(1e6, "M")
            a >= 1e3 -> Pair(1e3, "k")
            a >= 1.0 -> Pair(1.0, "")
            a >= 1e-3 -> Pair(1e-3, "m")
            a >= 1e-6 -> Pair(1e-6, "u")
            a >= 1e-9 -> Pair(1e-9, "n")
            else -> Pair(1e-12, "p")
        }
        var s = String.format(Locale.US, "%.4g", v / m)
        if (s.contains('.') && !s.contains('e')) s = s.trimEnd('0').trimEnd('.')
        return (s + " " + p + u).trim()
    }

    fun e24Up(r: Double): Double {
        if (r <= 0.0) return r
        val dec = 10.0.pow(floor(log10(r)))
        for (e in e24) if (e * dec >= r * 0.9999) return e * dec
        return 10.0 * dec
    }

    private fun need(v: List<Double?>, i: Int, n: String): Double = v.getOrNull(i) ?: throw Exception(n + " dao")
    private fun opt(v: List<Double?>, i: Int, d: Double): Double = v.getOrNull(i) ?: d
    private fun l(vararg s: String): List<String> = s.toList()

    val all: List<Calc> = listOf(
        Calc("Ohm's law (V, I, R, P)", l("Voltage V", "Current A", "Resistance ohm")) { v ->
            val a = v[0]
            val b = v[1]
            val c = v[2]
            val volt: Double
            val amp: Double
            val res: Double
            when {
                a != null && b != null -> { volt = a; amp = b; res = a / b }
                a != null && c != null -> { volt = a; res = c; amp = a / c }
                b != null && c != null -> { amp = b; res = c; volt = b * c }
                else -> throw Exception("Kompokkhe duto ta dao")
            }
            "V = " + f(volt, "V") + "\nI = " + f(amp, "A") + "\nR = " + f(res, "ohm") + "\nP = " + f(volt * amp, "W")
        },
        Calc("LED resistor", l("Supply V", "LED Vf (V)", "LED current mA")) { v ->
            val vs = need(v, 0, "Supply V")
            val vf = need(v, 1, "LED Vf")
            val ma = need(v, 2, "LED mA")
            if (vs <= vf) throw Exception("Supply Vf er cheye boro hote hobe")
            val r = (vs - vf) / (ma / 1000.0)
            val rs = e24Up(r)
            val ia = (vs - vf) / rs
            "R (hisab) = " + f(r, "ohm") + "\nE24 value (borober dike) = " + f(rs, "ohm") +
                "\nashol current = " + f(ia, "A") + "\nresistor power = " + f(ia * ia * rs, "W") +
                " (2x rating nao, jemon 0.25 W)"
        },
        Calc("Voltage divider", l("Vin", "R1 (upore)", "R2 (niche)", "Load R (khali = nai)")) { v ->
            val vin = need(v, 0, "Vin")
            val r1 = need(v, 1, "R1")
            val r2 = need(v, 2, "R2")
            val rl = v[3]
            val r2e = if (rl != null) r2 * rl / (r2 + rl) else r2
            val vo = vin * r2e / (r1 + r2e)
            val i = vin / (r1 + r2e)
            "Vout = " + f(vo, "V") + (if (rl != null) "  (load soho, R2||RL = " + f(r2e, "ohm") + ")" else "") +
                "\nsource current = " + f(i, "A") + "\nR1 power = " + f(i * i * r1, "W")
        },
        Calc("RC circuit", l("R ohm", "C farad")) { v ->
            val r = need(v, 0, "R")
            val c = need(v, 1, "C")
            val tau = r * c
            "tau = " + f(tau, "s") + "\ncutoff (-3dB) = " + f(1.0 / (2.0 * PI * tau), "Hz") +
                "\nrise time 10-90% = " + f(2.2 * tau, "s") + "\n5 tau (prai full charge) = " + f(5.0 * tau, "s")
        },
        Calc("Battery life", l("Capacity mAh", "Load mA", "Usable % (khali = 80)")) { v ->
            val cap = need(v, 0, "Capacity")
            val ld = need(v, 1, "Load")
            val us = opt(v, 2, 80.0)
            val h = cap * us / 100.0 / ld
            "Shomoy = " + d(h) + " ghonta (" + d(h / 24.0) + " din)\nAsol e kom hote pare: peak load, thanda, purano battery."
        },
        Calc("DC motor power / torque", l("Supply V", "Current A", "Speed rpm", "Efficiency % (khali = 60)")) { v ->
            val vv = need(v, 0, "Supply V")
            val ia = need(v, 1, "Current")
            val rpm = need(v, 2, "rpm")
            val eta = opt(v, 3, 60.0)
            val pin = vv * ia
            val pout = pin * eta / 100.0
            val tq = pout / (rpm * 2.0 * PI / 60.0)
            "Electrical power = " + f(pin, "W") + "\nShaft power (" + d(eta, 0) + "% dhore) = " + f(pout, "W") +
                "\nTorque = " + f(tq, "N.m") + " = " + d(tq * 10.197) + " kg.cm\nNote: efficiency ondaj, motor datasheet er man dao."
        },
        Calc("Gearbox", l("Input rpm", "Input torque N.m", "Ratio (30 = 30:1)", "Efficiency % (khali = 90)")) { v ->
            val rpm = need(v, 0, "rpm")
            val tq = need(v, 1, "Torque")
            val ra = need(v, 2, "Ratio")
            val eta = opt(v, 3, 90.0)
            "Output speed = " + d(rpm / ra) + " rpm\nOutput torque = " + f(tq * ra * eta / 100.0, "N.m")
        },
        Calc("Wire voltage drop (copper)", l("Current A", "One-way length m", "Area mm2", "AWG (area na dile)")) { v ->
            val i = need(v, 0, "Current")
            val len = need(v, 1, "Length")
            val awg = v[3]
            var area = v[2]
            if (area == null && awg != null) {
                val dia = 0.127 * 92.0.pow((36.0 - awg) / 39.0)
                area = PI / 4.0 * dia * dia
            }
            val a = area ?: throw Exception("Area mm2 ba AWG dao")
            val r = 0.0172 * 2.0 * len / a
            "Area = " + d(a, 3) + " mm2\nWire resistance (jaoa-asha) = " + f(r, "ohm") + "\nVoltage drop = " +
                f(i * r, "V") + "\nPower loss = " + f(i * i * r, "W") + "\n(copper 20C dhore)"
        },
        Calc("Cantilever beam (point load)", l("Force N", "Length m", "E GPa", "Width mm", "Height mm")) { v ->
            val fn = need(v, 0, "Force")
            val len = need(v, 1, "Length")
            val e = need(v, 2, "E GPa") * 1e9
            val b = need(v, 3, "Width")
            val h = need(v, 4, "Height")
            val ii = b * h * h * h / 12.0 * 1e-12
            val delta = fn * len * len * len / (3.0 * e * ii)
            val sigma = fn * len * (h / 2.0 * 1e-3) / ii
            "Tip deflection = " + f(delta, "m") + "\nMax bending stress = " + f(sigma / 1e6, "MPa") +
                "\nI = " + f(ii, "m4") + "\nNijer ojon dhora hoyni. Material er yield strength datasheet theke mila ao."
        },
        Calc("Resistors series / parallel", l("R1", "R2", "R3 (khali ok)", "R4 (khali ok)")) { v ->
            val rs = v.filterNotNull()
            if (rs.size < 2) throw Exception("Kompokkhe duto R dao")
            var inv = 0.0
            for (r in rs) inv += 1.0 / r
            "Series = " + f(rs.sum(), "ohm") + "\nParallel = " + f(1.0 / inv, "ohm")
        },
        Calc("Linear regulator heat", l("Vin", "Vout", "Current A", "Theta ja C/W (khali ok)")) { v ->
            val vin = need(v, 0, "Vin")
            val vo = need(v, 1, "Vout")
            val i = need(v, 2, "Current")
            val th = v[3]
            val p = (vin - vo) * i
            "Power dissipation = " + f(p, "W") + "\nEfficiency = " + d(vo / vin * 100.0, 1) + "%" +
                (if (th != null) "\nTemperature rise = " + d(p * th, 1) + " C (ambient er upor)" else "") +
                (if (p > 1.0) "\nBeshi gorom hobe, heatsink ba buck converter bhabo." else "")
        },
        Calc("PWM average", l("Vcc", "Duty %", "Frequency Hz (khali ok)")) { v ->
            val vcc = need(v, 0, "Vcc")
            val du = need(v, 1, "Duty")
            val fr = v[2]
            "Average = " + f(vcc * du / 100.0, "V") +
                (if (fr != null) "\nPeriod = " + f(1.0 / fr, "s") + "\nON time = " + f(du / 100.0 / fr, "s") else "")
        },
        Calc("ADC resolution", l("Vref", "Bits", "Vin")) { v ->
            val vref = need(v, 0, "Vref")
            val bits = need(v, 1, "Bits")
            val vin = need(v, 2, "Vin")
            val levels = 2.0.pow(bits)
            "LSB = " + f(vref / levels, "V") + "\nCount = " + round(vin / vref * (levels - 1.0)).toLong() +
                " / " + (levels - 1.0).toLong()
        },
        Calc("Power supply sizing", l("Load 1 mA", "Load 2 mA", "Load 3 mA", "Load 4 mA", "Margin % (khali = 30)")) { v ->
            val loads = v.take(4).filterNotNull()
            if (loads.isEmpty()) throw Exception("Kompokkhe ekta load dao")
            val mg = opt(v, 4, 30.0)
            val tot = loads.sum()
            "Total load = " + d(tot, 0) + " mA\nSupply kompokkhe = " + d(tot * (1.0 + mg / 100.0), 0) + " mA (" + d(mg, 0) + "% margin)"
        }
    )
}
