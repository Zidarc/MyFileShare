package com.zidarc.myfileshare.core

/**
 * How long the connection to the relay may stay silent before we check whether it still works. Every check wakes the phone up, so
 * the pause grows for as long as that works out, and shrinks when a connection died in the meantime (some mobile networks forget
 * silent ones). Uses the wall clock, because the other one stands still while the phone sleeps.
 */
internal class Rest(private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile var millis = SHORT
        private set
    private var limit = LONG
    private var heard = clock()

    /** Something came from the other end. */
    fun alive() {
        val now = clock()
        if (now - heard >= millis) millis = minOf(millis * 3 / 2, limit)
        heard = now
    }

    /** It didn't answer. */
    fun dead() {
        if (clock() - heard >= millis) limit = maxOf(millis * 2 / 3, SHORT)
        millis = minOf(millis, limit)
    }

    /** Another network, so nothing we learned counts. */
    fun reset() {
        millis = SHORT
        limit = LONG
    }

    companion object {
        const val SHORT = 4 * 60_000L
        const val LONG = 15 * 60_000L
    }
}
