package kr.forgewar.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Process
import android.os.SystemClock

/** Finds the installed game, tells whether it is on the screen and opens it. */
internal object GameLink {
    private const val KEY = "gamePackage"
    @Volatile private var found: String? = null
    @Volatile private var searchedAt = 0L
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("forge", Context.MODE_PRIVATE)

    fun launchers(c: Context): List<ResolveInfo> {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return c.packageManager.queryIntentActivities(main, 0)
            .filter { it.activityInfo.packageName != c.packageName }
            .distinctBy { it.activityInfo.packageName }
    }

    internal fun named(label: String): Boolean {
        val plain = label.lowercase().filter { it.isLetterOrDigit() }
        return plain.contains("forgemaster") || plain.contains("포지마스터")
    }

    /** The choice made by the user, or the only installed app with the game's name. */
    fun find(c: Context): String? {
        val known = prefs(c).getString(KEY, null) ?: found
        if (known != null && c.packageManager.getLaunchIntentForPackage(known) != null) return known
        // Reading every app name is slow, so a missing game is looked for only now and then.
        val now = SystemClock.elapsedRealtime()
        if (searchedAt != 0L && now - searchedAt < 5000) return null
        searchedAt = now
        found = launchers(c).filter { named(it.loadLabel(c.packageManager).toString()) }.singleOrNull()?.activityInfo?.packageName
        return found
    }

    fun choose(c: Context, name: String) = prefs(c).edit().putString(KEY, name).apply()

    fun icon(c: Context, name: String): Drawable? = runCatching { c.packageManager.getApplicationIcon(name) }.getOrNull()

    /** Brings a running game back as it was, or starts it. */
    fun open(c: Context, name: String): Boolean {
        val intent = c.packageManager.getLaunchIntentForPackage(name) ?: return false
        return runCatching { c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    fun allowed(c: Context): Boolean {
        val ops = c.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
            else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Follows only when the game came to or left the screen. Nothing else is read, stored or sent. */
    class Watch(private val context: Context, val game: String) {
        private var from = System.currentTimeMillis() - 24 * 3_600_000L
        private var changedAt = 0L
        private var open = false

        fun check(): Boolean {
            val now = System.currentTimeMillis()
            val events = context.getSystemService(UsageStatsManager::class.java).queryEvents(minOf(from, now), now) ?: return open
            // Events can arrive late, so each look overlaps the one before.
            from = now - 10_000
            val event = UsageEvents.Event()
            while (events.getNextEvent(event)) {
                if (event.packageName != game || event.timeStamp < changedAt) continue
                @Suppress("DEPRECATION")
                when (event.eventType) {
                    UsageEvents.Event.MOVE_TO_FOREGROUND -> { open = true; changedAt = event.timeStamp }
                    UsageEvents.Event.MOVE_TO_BACKGROUND -> { open = false; changedAt = event.timeStamp }
                }
            }
            return open
        }
    }
}
