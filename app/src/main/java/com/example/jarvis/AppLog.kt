package com.example.jarvis

import android.app.Application
import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AppLog {
    private fun f(c: Context) = File(c.filesDir, "applog.txt")

    @Synchronized
    fun add(c: Context, tag: String, msg: String) {
        try {
            val file = f(c)
            val line = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()) + " [" + tag + "] " +
                msg.replace("\n", " | ").take(600) + "\n"
            file.appendText(line)
            if (file.length() > 60000) file.writeText(file.readText().takeLast(30000))
        } catch (e: Exception) {
        }
    }

    fun tail(c: Context, n: Int = 4000): String = try {
        val t = f(c).readText()
        if (t.length > n) t.takeLast(n) else t
    } catch (e: Exception) {
        ""
    }

    fun clear(c: Context) {
        try { f(c).delete() } catch (e: Exception) { }
    }
}

class JarvisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val where = e.stackTrace.take(4).joinToString(" < ") {
                    it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber
                }
                AppLog.add(this, "CRASH", e.javaClass.simpleName + ": " + (e.message ?: "") + " @ " + where)
            } catch (x: Exception) {
            }
            old?.uncaughtException(t, e)
        }
    }
}
