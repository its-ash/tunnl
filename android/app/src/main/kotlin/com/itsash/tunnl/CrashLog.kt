package com.itsash.tunnl

import android.content.Context
import java.io.File

/**
 * Keeps the last crash (Java/Kotlin exception) in `files/crash.txt`, so the Connection log can show
 * it after the app restarts. Then hands the crash to Android as usual.
 */
object CrashLog {
    @Volatile private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val file = file(context)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                file.writeText(
                    "${java.util.Date()} · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MODEL} · thread ${t.name}\n" +
                        e.stackTraceToString().take(8000),
                )
            }
            previous?.uncaughtException(t, e)
        }
    }

    fun read(context: Context): String? = file(context).takeIf { it.isFile }?.readText()

    fun clear(context: Context) {
        file(context).delete()
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, "crash.txt")
}
