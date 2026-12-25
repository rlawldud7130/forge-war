package kr.forgewar.app

import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Finds a newer APK on the relay server, downloads it and hands it to the system installer.
 * Android itself refuses an update whose signature differs from the installed app.
 */
internal object AppUpdate {
    enum class State { NONE, AVAILABLE, DOWNLOADING, READY, INSTALLING, FAILED }
    class Release(val code: Int, val name: String, val file: String, val size: Long, val sha256: String, val notes: String)

    const val STATUS = "kr.forgewar.INSTALL_STATUS"
    private const val RETRY = 30 * 60_000L
    @Volatile var state = State.NONE
        private set
    @Volatile var release: Release? = null
        private set
    @Volatile var percent = 0
        private set
    @Volatile var error = ""
        private set
    private var checkedAt = 0L
    private var busy = false

    private fun folder(c: Context) = File(c.cacheDir, "updates")
    private fun target(c: Context, r: Release) = File(folder(c), "forge-war-${r.code}.apk")

    /** Safe to call often from the main thread. A found update downloads by itself only on an unmetered network. */
    @Synchronized
    fun check(context: Context) {
        val c = context.applicationContext
        if (busy || state == State.INSTALLING || checkedAt != 0L && SystemClock.elapsedRealtime() - checkedAt < RETRY) return
        checkedAt = SystemClock.elapsedRealtime()
        background {
            // Being offline is not worth a message here. The next check tries again.
            val found = runCatching { latest(c) }.getOrNull() ?: return@background
            if (found.code <= BuildConfig.VERSION_CODE) {
                folder(c).deleteRecursively()
                state = State.NONE
                return@background
            }
            release = found
            when {
                valid(target(c, found), found) -> state = State.READY
                !c.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered -> download(c, found)
                else -> state = State.AVAILABLE
            }
        }
    }

    @Synchronized
    fun download(context: Context) {
        val r = release ?: return
        if (!busy) background { download(context.applicationContext, r) }
    }

    private fun background(work: () -> Unit) {
        busy = true
        Thread {
            try { work() } finally { synchronized(this) { busy = false } }
        }.start()
    }

    private fun latest(c: Context): Release {
        val request = Request.Builder().url(GuildSession.base(c) + "/static/app/latest.json").build()
        GuildConnection.builder(c).build().newCall(request).execute().use { res ->
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            return parse(JSONObject(res.body?.string().orEmpty()))
        }
    }

    internal fun parse(o: JSONObject): Release {
        val r = Release(o.getInt("code"), o.getString("name"), o.getString("file"), o.getLong("size"),
            o.getString("sha256").lowercase(), o.optString("notes"))
        require(Regex("[A-Za-z0-9._-]+\\.apk").matches(r.file) && Regex("[0-9a-f]{64}").matches(r.sha256))
        require(r.size in 1..200_000_000L)
        return r
    }

    private fun download(c: Context, r: Release) {
        percent = 0
        state = State.DOWNLOADING
        val part = File(folder(c), "part")
        try {
            folder(c).deleteRecursively()
            folder(c).mkdirs()
            val request = Request.Builder().url(GuildSession.base(c) + "/static/app/" + r.file).build()
            GuildConnection.builder(c).build().newCall(request).execute().use { res ->
                val body = res.body
                if (!res.isSuccessful || body == null) throw IOException("HTTP ${res.code}")
                part.outputStream().use { out ->
                    val input = body.byteStream()
                    val buffer = ByteArray(65536)
                    var done = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > r.size) throw IOException("크기가 다릅니다")
                        out.write(buffer, 0, n)
                        percent = (done * 100 / r.size).toInt()
                    }
                }
            }
            if (!valid(part, r)) throw IOException("파일이 손상되었습니다")
            val info = c.packageManager.getPackageArchiveInfo(part.path, 0)
            if (info?.packageName != c.packageName) throw IOException("다른 앱 파일입니다")
            if (!part.renameTo(target(c, r))) throw IOException("저장할 수 없습니다")
            state = State.READY
        } catch (e: Exception) {
            part.delete()
            error = "업데이트를 받지 못했습니다"
            state = State.FAILED
        }
    }

    private fun valid(file: File, r: Release): Boolean {
        if (!file.isFile || file.length() != r.size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == r.sha256
    }

    /** False when the user still has to allow this app to install updates. */
    fun allowed(a: Activity): Boolean {
        if (a.packageManager.canRequestPackageInstalls()) return true
        a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
        return false
    }

    @Synchronized
    fun install(context: Context) {
        val c = context.applicationContext
        val r = release ?: return
        if (busy || state != State.READY) return
        state = State.INSTALLING
        background {
            var id = -1
            val installer = c.packageManager.packageInstaller
            try {
                val file = target(c, r)
                if (!valid(file, r)) throw IOException("파일이 손상되었습니다")
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(c.packageName)
                params.setSize(r.size)
                // Android may skip its own question once this app has installed itself before.
                if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("base.apk", 0, r.size).use { out ->
                        file.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    // The installer fills in the result, so this explicit intent has to stay mutable.
                    val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    session.commit(PendingIntent.getBroadcast(c, id, Intent(STATUS).setPackage(c.packageName),
                        PendingIntent.FLAG_UPDATE_CURRENT or mutable).intentSender)
                }
            } catch (e: Exception) {
                if (id != -1) runCatching { installer.abandonSession(id) }
                error = "설치를 시작하지 못했습니다"
                state = State.FAILED
            }
        }
    }

    /** The system question can disappear without an answer, for example after the home button. */
    @Synchronized
    fun again() { if (!busy && state == State.INSTALLING) state = State.READY }

    /** Runs while the main screen is open, so the system question may appear on top of it. */
    fun result(a: Activity, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) a.startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> state = State.NONE
            PackageInstaller.STATUS_FAILURE_ABORTED -> state = State.READY
            else -> {
                error = if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) "서명이 달라 설치할 수 없습니다" else "설치하지 못했습니다"
                state = State.FAILED
            }
        }
    }
}

/** The system closes the app during an update. This message brings the user back. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        ScoreNotification.channel(c)
        val open = PendingIntent.getActivity(c, 2, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        c.getSystemService(NotificationManager::class.java).notify(402, ScoreNotification.updated(c, open))
    }
}
