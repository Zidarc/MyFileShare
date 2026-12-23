package com.zidarc.myfileshare

import android.content.Context
import java.io.File
import java.io.IOException
import java.time.LocalDateTime

/**
 * A short diary for when something doesn't work. Never contains what was sent. It is a file because some phones drop what apps
 * write to Android's own log.
 */
object Diary {
    lateinit var file: File
        private set

    fun open(context: Context) {
        file = File(context.filesDir, "log/log.txt").apply { parentFile?.mkdirs() }
    }

    @Synchronized fun note(line: String) {
        try {
            if (file.length() > 200_000) file.renameTo(File(file.path + ".old"))
            file.appendText("${LocalDateTime.now()} $line\n")
        } catch (_: IOException) {} // a full disk must not stop anything else
    }
}
