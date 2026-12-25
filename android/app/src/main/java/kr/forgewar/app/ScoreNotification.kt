package kr.forgewar.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** The score board for the lock screen and the notification shade. Android 16 shows it as a Live Update. */
internal object ScoreNotification {
    private const val CHANNEL = "forge-war-board"

    /** Everything visible. An equal board needs no new notification. */
    data class Board(
        val title: String,
        val text: String,
        val detail: String,
        val chip: String,
        val share: Float?,
        val order: ScoreOverlay.Order,
    )

    fun channel(c: Context) {
        val channel = NotificationChannel(CHANNEL, "잠금화면 점수판", NotificationManager.IMPORTANCE_DEFAULT)
        channel.description = "전쟁 점수와 지시를 잠금화면과 알림창에 표시합니다"
        // The score changes every second, so the board itself stays silent. Orders vibrate separately.
        channel.setSound(null, null)
        channel.enableVibration(false)
        channel.setShowBadge(false)
        channel.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        c.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun board(state: JSONObject?, connected: Boolean): Board {
        val command = state?.optJSONObject("command")
        val order = if (!connected) ScoreOverlay.Order.NONE else ScoreOverlay.Order.of(command)
        val score = state?.optJSONObject("score")
        val online = state?.optJSONObject("online")
        val enemy = if (online == null) "적 온라인 미확인" else "적 온라인 ${online.optInt("online")}/${online.optInt("total")}"
        val name = when (order) {
            ScoreOverlay.Order.FIRE -> "발사!"
            ScoreOverlay.Order.HOLD -> "발사 대기"
            else -> ""
        }
        val stale = when {
            !connected -> "연결 끊김 · 다시 연결 중"
            score != null && !state.optBoolean("live") -> "송신자 없음 · 마지막 점수"
            else -> ""
        }
        if (score == null) return Board(
            name.ifEmpty { if (connected) "점수 대기 중" else "연결 중" },
            enemy, stale, name.ifEmpty { "대기" }, null, order,
        )
        val left = score.optLong("left")
        val right = score.optLong("right")
        val gap = left - right
        val lead = when {
            gap > 0 -> "아군 우세 ${full(gap)}"
            gap < 0 -> "적군 우세 ${full(-gap)}"
            else -> "동점"
        }
        val title = if (name.isEmpty()) "${full(left)} : ${full(right)}" else "$name  ${short(left)} : ${short(right)}"
        val detail = listOf(stale, if (name.isEmpty()) "" else "지시 ${command?.optString("by").orEmpty().ifEmpty { "간부" }}")
            .filter { it.isNotEmpty() }.joinToString(" · ")
        val chip = name.ifEmpty { (if (gap > 0) "+" else if (gap < 0) "-" else "") + short(abs(gap)) }
        return Board(title, "$lead · $enemy", detail, chip, ScoreOverlay.share(left, right), order)
    }

    fun build(c: Context, b: Board): Notification {
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), immutable)
        val off = PendingIntent.getService(c, 1, Intent(c, BridgeService::class.java).setAction(BridgeService.BOARD_OFF), immutable)
        val color = when (b.order) {
            ScoreOverlay.Order.FIRE -> 0xffe01b2d.toInt()
            ScoreOverlay.Order.HOLD -> 0xffffc400.toInt()
            else -> 0xff1273cc.toInt()
        }
        val n = Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_score)
            .setContentTitle(b.title)
            .setContentText(b.text)
            .setColor(color)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(open)
            // Swiping the board away turns it off instead of letting the next score bring it back.
            .setDeleteIntent(off)
            .addAction(Notification.Action.Builder(null, "점수판 끄기", off).build())
        if (b.detail.isNotEmpty()) n.setSubText(b.detail)
        if (Build.VERSION.SDK_INT >= 31) n.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (Build.VERSION.SDK_INT >= 36) {
            // Live Update: standard styles only and never colorized. The literal key also works on the first Android 16.
            n.extras.putBoolean("android.requestPromotedOngoing", true)
            n.setShortCriticalText(b.chip)
            if (b.share != null) {
                val ours = (b.share * 100).roundToInt().coerceIn(1, 99)
                n.setStyle(Notification.ProgressStyle()
                    .setStyledByProgress(false)
                    .setProgress(ours)
                    .setProgressSegments(listOf(
                        Notification.ProgressStyle.Segment(ours).setColor(0xff1e88ff.toInt()),
                        Notification.ProgressStyle.Segment(100 - ours).setColor(0xffe43a4a.toInt()),
                    )))
            }
        } else {
            n.setColorized(b.order != ScoreOverlay.Order.NONE)
            n.setStyle(Notification.BigTextStyle().bigText(b.text))
        }
        return n.build()
    }

    fun updated(c: Context, open: PendingIntent): Notification = Notification.Builder(c, CHANNEL)
        .setSmallIcon(R.drawable.ic_score)
        .setContentTitle("Forge War ${BuildConfig.VERSION_NAME}로 업데이트했습니다")
        .setContentText("눌러서 다시 여세요")
        .setContentIntent(open)
        .setAutoCancel(true)
        .build()

    /** Works with the screen off. The usage keeps it apart from touch feedback, which Android mutes in the background. */
    fun vibrate(c: Context, order: ScoreOverlay.Order) {
        val pattern = when (order) {
            ScoreOverlay.Order.FIRE -> longArrayOf(0, 500, 150, 500, 150, 900)
            ScoreOverlay.Order.HOLD -> longArrayOf(0, 300, 200, 300)
            else -> return
        }
        runCatching {
            @Suppress("DEPRECATION") val v = c.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            val effect = VibrationEffect.createWaveform(pattern, -1)
            if (Build.VERSION.SDK_INT >= 33) v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION))
            else @Suppress("DEPRECATION") v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
        }
    }

    private fun full(value: Long) = String.format(Locale.US, "%,d", value)

    private fun short(value: Long) = when {
        value >= 100_000_000 -> String.format(Locale.US, "%.0fM", value / 1e6)
        value >= 1_000_000 -> String.format(Locale.US, "%.2fM", value / 1e6)
        value >= 10_000 -> String.format(Locale.US, "%.0fK", value / 1e3)
        else -> value.toString()
    }
}
