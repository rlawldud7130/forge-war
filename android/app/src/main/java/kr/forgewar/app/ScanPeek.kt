package kr.forgewar.app

import kotlin.math.max

/**
 * Decides when the progress window gets out of the way. The window never moves by itself, so it is
 * hidden for a moment whenever it lies over something the open screen has to show. Nothing is read
 * from under it. No Android code, so it runs in tests on a PC.
 */
internal class ScanPeek {
    @Volatile var hidden = false
        private set
    private var changed = 0L
    private var screen: ResourceReader.Screen? = null
    private var tried = false
    private var filled = false

    private fun put(hide: Boolean, now: Long) {
        hidden = hide
        changed = now
    }

    /**
     * [since] is when [reading] last changed, [wanted] whether this screen still has something to read,
     * and [blind] whether the window lies where screens are told apart. True means the picture may be read now.
     */
    fun step(now: Long, since: Long, reading: ResourceReader.Reading?, window: ResourceReader.Box?, wanted: Boolean, blind: Boolean): Boolean {
        if (reading?.screen != screen) {
            screen = reading?.screen
            tried = false
            filled = false
        }
        // The picture needs a moment to follow a change of the window.
        val settled = now - max(since, changed) >= SETTLE
        val text = screen == ResourceReader.Screen.HOME || screen == ResourceReader.Screen.BONUS
        if (hidden) {
            if (reading == null) {
                if (now - changed >= 1000) put(false, now)
                return false
            }
            if (!wanted) {
                put(false, now)
                return false
            }
            if (!settled) return false
            val limit = when (screen) {
                // The list has to be scrolled down before everything has been seen.
                ResourceReader.Screen.BONUS -> 15_000
                ResourceReader.Screen.HOME -> 4_000
                else -> 2_500
            }
            if (reading.complete || now - changed >= limit) {
                put(false, now)
                tried = true
                filled = reading.values.values.any { it > 0 }
                return true
            }
            return text
        }
        if (reading == null) {
            if (wanted && blind && now - changed >= 4000 && now - since >= 600) put(true, now)
            return false
        }
        if (!wanted) return false
        val under = window != null && reading.areas.any(window::touches)
        if (!under && (reading.complete || text || tried)) {
            if (settled) filled = reading.values.values.any { it > 0 }
            return settled
        }
        val again = when {
            !tried -> 0
            // The number of selected items changes while the list is open.
            window != null && reading.count?.let(window::touches) == true -> 3000
            // Everything was merged or unselected.
            filled && reading.count != null && reading.values.isEmpty() -> 1000
            else -> return false
        }
        if (now - changed >= again) put(true, now)
        return false
    }

    private companion object { const val SETTLE = 400L }
}
