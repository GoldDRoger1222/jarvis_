package com.example.jarvis

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object Backup {
    private val magic = "JVBK1".toByteArray()
    private val skip = setOf("k", "kx", "okx", "vp", "vc", "vl")
    private val dirs = listOf("eng", "invent", "holo", "lab")

    private fun key(pw: String, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(f.generateSecret(PBEKeySpec(pw.toCharArray(), salt, 100000, 256)).encoded, "AES")
    }

    private fun unpack(s: String?): String = when {
        s == null -> ""
        s.startsWith("PLAIN:") -> s.substring(6)
        else -> Secure.dec(s) ?: ""
    }

    private fun pack(s: String): String = try { Secure.enc(s) } catch (e: Exception) { "PLAIN:" + s }

    private fun collect(c: Context): JSONObject {
        val o = JSONObject().put("v", 1).put("ts", System.currentTimeMillis())
        val sp = JSONObject()
        for ((k, v) in c.getSharedPreferences("j", Context.MODE_PRIVATE).all) {
            if (k in skip || v == null || v is Set<*>) continue
            val t = when (v) {
                is Boolean -> "b"
                is Int -> "i"
                is Long -> "l"
                is Float -> "f"
                else -> "s"
            }
            sp.put(k, JSONObject().put("t", t).put("v", v.toString()))
        }
        o.put("prefs", sp)
        o.put("mem", unpack(c.getSharedPreferences("mem2", Context.MODE_PRIVATE).getString("d", null)))
        o.put("routines", unpack(c.getSharedPreferences("routines", Context.MODE_PRIVATE).getString("d", null)))
        val files = JSONObject()
        for (d in dirs) {
            val fl = File(c.filesDir, d).listFiles() ?: continue
            for (f in fl) {
                if (!f.isFile || f.length() > 400000) continue
                files.put(d + "/" + f.name, Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
            }
        }
        o.put("files", files)
        return o
    }

    fun export(c: Context, pw: String): ByteArray {
        val plain = collect(c).toString().toByteArray()
        val salt = ByteArray(16)
        val iv = ByteArray(12)
        val r = SecureRandom()
        r.nextBytes(salt)
        r.nextBytes(iv)
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.ENCRYPT_MODE, key(pw, salt), GCMParameterSpec(128, iv))
        return magic + salt + iv + ci.doFinal(plain)
    }

    fun restore(c: Context, data: ByteArray, pw: String): String {
        val m = magic.size
        if (data.size < m + 29 || !data.copyOfRange(0, m).contentEquals(magic)) throw Exception("Eta Jarvis backup file na")
        val salt = data.copyOfRange(m, m + 16)
        val iv = data.copyOfRange(m + 16, m + 28)
        val ct = data.copyOfRange(m + 28, data.size)
        val plain = try {
            val ci = Cipher.getInstance("AES/GCM/NoPadding")
            ci.init(Cipher.DECRYPT_MODE, key(pw, salt), GCMParameterSpec(128, iv))
            ci.doFinal(ct)
        } catch (e: Exception) {
            throw Exception("Password bhul ba file noshto")
        }
        val o = JSONObject(String(plain))
        var np = 0
        val sp = o.optJSONObject("prefs")
        val ed = c.getSharedPreferences("j", Context.MODE_PRIVATE).edit()
        if (sp != null) {
            for (k in sp.keys()) {
                if (k in skip) continue
                val e = sp.getJSONObject(k)
                val v = e.optString("v")
                when (e.optString("t")) {
                    "b" -> ed.putBoolean(k, v == "true")
                    "i" -> ed.putInt(k, v.toIntOrNull() ?: 0)
                    "l" -> ed.putLong(k, v.toLongOrNull() ?: 0L)
                    "f" -> ed.putFloat(k, v.toFloatOrNull() ?: 0f)
                    else -> ed.putString(k, v)
                }
                np++
            }
        }
        ed.apply()
        val mem = o.optString("mem")
        if (mem.isNotBlank()) c.getSharedPreferences("mem2", Context.MODE_PRIVATE).edit().putString("d", pack(mem)).apply()
        val rt = o.optString("routines")
        if (rt.isNotBlank()) c.getSharedPreferences("routines", Context.MODE_PRIVATE).edit().putString("d", pack(rt)).apply()
        var nf = 0
        val fl = o.optJSONObject("files")
        if (fl != null) {
            for (name in fl.keys()) {
                val d = name.substringBefore('/')
                val fn = name.substringAfter('/').substringAfterLast('/')
                if (d !in dirs || fn.isBlank() || fn.contains("..")) continue
                val dir = File(c.filesDir, d)
                dir.mkdirs()
                File(dir, fn).writeBytes(Base64.decode(fl.getString(name), Base64.NO_WRAP))
                nf++
            }
        }
        return "Restore hoyeche: setting " + np + ", file " + nf + ", memory " + (if (mem.isNotBlank()) "ha" else "na") +
            ". App bondho kore abar kholo."
    }
}
