package com.zidarc.myfileshare

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import java.io.IOException
import kotlin.concurrent.thread

/**
 * What you copy here can be pasted on the laptop, without another tap. Android shows the clipboard only to the app that has the
 * user's attention. So when something was copied, an invisible window of one pixel takes it for a blink, reads and is gone.
 *
 * Only in the "full" version of the app, and only while the user has it switched on in Android's settings. It can't read the screen.
 */
class CopyService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val windows by lazy { getSystemService(WindowManager::class.java) }
    private val look = Runnable(::open)
    private val giveUp = Runnable { close(); again() }
    private var window: View? = null
    private var tries = 0
    @Volatile private var last = 0L

    override fun onServiceConnected() = Diary.note("automatic copying is on")
    override fun onInterrupt() {}
    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        close()
    }

    /**
     * No single sign works everywhere, so there are three: Android's own bubble, the short message that vivo and others show instead,
     * and a tap on something called "Copy". A false alarm costs a blink: only something new is sent.
     */
    @Suppress("DEPRECATION") // apps shouldn't make announcements any more, but Android itself still does
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val words = (event.text + event.contentDescription).filterNotNull().filter { it.length < 60 }
        fun says(vararg signs: String) = words.any { word -> signs.any { word.contains(it, ignoreCase = true) } }
        val system = event.packageName == "android" || event.packageName == "com.android.systemui"
        val copied = when (event.eventType) {
            AccessibilityEvent.TYPE_ANNOUNCEMENT -> system
            AccessibilityEvent.TYPE_VIEW_CLICKED -> says(getString(android.R.string.copy), getString(android.R.string.cut))
            // "MyFileShare pasted from your clipboard" is about us.
            else -> event.className?.endsWith("Toast") == true && !says("MyFileShare") && (system || says("copied"))
        }
        if (!copied) return
        if (BuildConfig.DEBUG) Diary.note("copied? (${AccessibilityEvent.eventTypeToString(event.eventType)} from ${event.packageName})")
        tries = 2
        main.removeCallbacks(look)
        main.postDelayed(look, 150) // the signs come in a bunch
    }

    private fun open() {
        if (window != null) return
        tries--
        val view = object : View(this) {
            override fun onWindowFocusChanged(focused: Boolean) {
                if (!focused) return
                main.removeCallbacks(giveUp)
                main.post { close() } // not right here, Android is still using the window
                if (!read()) again()
            }
        }
        // The keyboard stays with the app below, and touches go there too.
        val flags = LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_ALT_FOCUSABLE_IM
        try {
            windows.addView(view, LayoutParams(1, 1, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT).apply { title = "MyFileShare" })
        } catch (e: RuntimeException) { // Android is just switching the service off
            return Diary.note("could not look at the clipboard: ${e.javaClass.simpleName}")
        }
        window = view
        main.postDelayed(giveUp, 800)
    }

    private fun close() {
        window?.let(windows::removeViewImmediate)
        window = null
    }

    /** Some apps take a moment to put it there, a picture for example. */
    private fun again() {
        if (tries > 0) main.postDelayed(look, 700)
    }

    /** False if there is nothing new. */
    private fun read(): Boolean {
        val copied = readClipboard()
        if (copied == null || copied.time == last || System.currentTimeMillis() - copied.time > 10_000) return false
        last = copied.time
        if (!copied.ours && !copied.secret) send(copied)
        return true
    }

    private fun send(copied: Copied) {
        val picture = copied.files.singleOrNull()?.takeIf { contentResolver.getType(it)?.startsWith("image/") == true }
        if (picture != null) thread {
            try {
                val copy = app.toOutbox(app.open(picture))
                if (copied.time == last) app.engine.copied(copy) else copy.delete() // that took long, and something newer was copied
            } catch (e: IOException) {
                Diary.note("could not read the copied picture: ${e.javaClass.simpleName}")
            }
        } else if (copied.text != null) {
            app.engine.copied(copied.text)
        }
        Diary.note(if (picture != null) "copied a picture" else if (copied.text != null) "copied a text" else "copied something else")
    }
}
