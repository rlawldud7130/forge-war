package kr.forgewar.app

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONObject
import java.util.Locale

/** Scanned amounts, which can be corrected by hand, the expected points, and the upload to the table. */
@SuppressLint("ViewConstructor")
internal class ScanPage(private val host: Activity, private val scan: () -> Unit) : LinearLayout(host) {
    private val ui = Handler(Looper.getMainLooper())
    private val inputs = LinkedHashMap<Resources.Field, EditText>()
    private val start = Ui.button(host, "스캔 시작") { scan() }
    private val points = Ui.text(host, "—", 30f).apply { gravity = Gravity.CENTER }
    private val parts = Ui.text(host, "", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) }
    private val days = (1..5).map { Ui.text(host, "—", 12f).apply { gravity = Gravity.CENTER; maxLines = 1 } }
    private val ranks = Resources.RANKS.keys.associateWith { Ui.text(host, "—", 15f, Ui.MUTED) }
    private val name = Ui.input(host, "게임 닉네임").apply {
        filters = arrayOf(android.text.InputFilter.LengthFilter(20))
        setText(Resources.name(host))
    }
    private val state = Ui.text(host, "", 13f, Ui.MUTED).apply { setLineSpacing(0f, 1.2f) }
    private val upload = Ui.button(host, "고친 내용 올리기") { send() }
    private var shown = -1
    private var filling = false
    private var run = 0
    private val estimate = Runnable { calculate() }

    init {
        orientation = VERTICAL
        val gap = Ui.dp(host, 12f)
        val guide = Ui.card(host)
        guide.addView(Ui.text(host, "스캔을 켜고 게임에서 탈것 소환, 탈것 합성, 스킬, 펫, 펫 합성, 기술 트리 화면을 차례로 열어 주세요. 닉네임이 비어 있을 때만 메인 화면도 열어 주세요. 합성 화면에서는 합칠 것을 모두 선택하세요. 추가 탈것은 기술 트리 → 힘 → 총 보너스, 추가 알과 스킬 소환은 스킬, 펫 & 기술 → 총 보너스를 천천히 아래로 내리면 읽습니다. 재화 등록과 기술 등록이 모두 초록색이 되면 재화표에 등록하고 스캔을 끝냅니다. 하나만 읽었으면 끝내기를 눌러 등록하세요.", 14f, Ui.MUTED)
            .apply { setLineSpacing(0f, 1.2f) })
        guide.addView(start, Ui.row(top = gap))
        addView(guide, Ui.row())

        val result = Ui.card(host)
        result.addView(Ui.text(host, "예상 전쟁 점수 합계", 14f, Ui.MUTED).apply { gravity = Gravity.CENTER }, Ui.row())
        result.addView(points, Ui.row())
        result.addView(LinearLayout(host).apply {
            days.forEachIndexed { i, view ->
                addView(LinearLayout(host).apply {
                    orientation = VERTICAL
                    addView(Ui.text(host, "${i + 1}일차", 12f, Ui.MUTED).apply { gravity = Gravity.CENTER }, Ui.row())
                    addView(view, Ui.row())
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
        }, Ui.row(top = Ui.dp(host, 6f)))
        result.addView(parts, Ui.row(top = Ui.dp(host, 6f)))
        result.addView(Ui.text(host, "일차별 점수는 그날 모두 썼을 때의 값입니다. 합계에는 같은 재화를 한 번만 더합니다.", 12f, Ui.MUTED)
            .apply { gravity = Gravity.CENTER }, Ui.row(top = Ui.dp(host, 6f)))
        result.addView(Ui.text(host, "승천", 14f, Ui.MUTED), Ui.row(top = gap))
        for ((screen, view) in ranks) result.addView(LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.text(host, Resources.RANKS.getValue(screen), 15f), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(view)
        }, Ui.row(top = Ui.dp(host, 4f)))
        for (field in Resources.Field.entries) {
            val input = Ui.input(host, "").apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                contentDescription = field.label
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) { if (!filling) edited() }
                })
            }
            inputs[field] = input
            result.addView(LinearLayout(host).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(Ui.icon(host, field.icon, 30f))
                addView(Ui.text(host, field.label, 15f), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = Ui.dp(host, 10f) })
                addView(input, LayoutParams(Ui.dp(host, 128f), LayoutParams.WRAP_CONTENT))
            }, Ui.row(top = Ui.dp(host, 8f)))
        }
        addView(result, Ui.row(top = gap))

        val share = Ui.card(host)
        share.addView(Ui.text(host, "닉네임", 14f, Ui.MUTED))
        share.addView(name, Ui.row(top = Ui.dp(host, 4f)))
        name.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = Resources.saveName(host, s.toString())
        })
        share.addView(state, Ui.row(top = Ui.dp(host, 8f)))
        share.addView(upload, Ui.row(top = gap))
        addView(share, Ui.row(top = gap))
        refresh()
    }

    /** Called twice a second while the app is open. */
    fun refresh() {
        val label = if (ScanService.running) "스캔 끝내기" else "스캔 시작"
        if (start.text.toString() != label) {
            start.text = label
            start.paint(if (ScanService.running) Ui.RED else Ui.BLUE)
        }
        val waiting = Resources.waiting(host)
        val note = when {
            Resources.sending -> "재화표에 올리는 중"
            ScanService.running -> if (waiting) "모두 읽거나 스캔을 끝내면 재화표에 자동으로 등록됩니다." else "재화표에 등록했습니다."
            waiting && Resources.name(host).isEmpty() -> "게임 메인 화면을 스캔하거나 닉네임을 적어 주세요."
            waiting -> "아직 올리지 않은 숫자가 있습니다."
            Resources.values(host).isEmpty() -> "모두 읽거나 스캔을 끝내면 재화표에 자동으로 등록됩니다."
            else -> "재화표에 올렸습니다."
        }
        if (state.text.toString() != note) state.text = note
        upload.visibility = if (waiting && !Resources.sending && !ScanService.running) VISIBLE else GONE
        if (shown == Resources.version) return
        shown = Resources.version
        val values = Resources.values(host)
        val found = Resources.ranks(host)
        for ((screen, view) in ranks) {
            val rank = found[screen]
            view.text = if (rank == null) "—" else listOfNotNull(rank.level?.let { "Lv. $it" } ?: "최대", "별 ${rank.stars}개",
                if (rank.waiting) "승천 대기" else null).joinToString(" · ")
            view.setTextColor(if (rank == null) Ui.MUTED else if (rank.waiting) Ui.DANGER else Ui.INK)
        }
        if (name.text.isBlank()) name.setText(Resources.name(host))
        filling = true
        for ((field, input) in inputs) {
            val text = values[field]?.let { String.format(Locale.US, "%,d", it) }.orEmpty()
            if (input.text.toString() != text) input.setText(text)
        }
        filling = false
        calculate()
    }

    private fun typed(): Map<Resources.Field, Long>? {
        val out = LinkedHashMap<Resources.Field, Long>()
        for ((field, input) in inputs) {
            val value = Resources.parse(input.text.toString()) ?: continue
            if (value !in field.low..field.limit) return null
            out[field] = value
        }
        return out
    }

    private fun edited() {
        typed()?.let { Resources.save(host, it) }
        ui.removeCallbacks(estimate)
        ui.postDelayed(estimate, 400)
    }

    private fun work(job: () -> JSONObject, done: (JSONObject?, String) -> Unit) = Thread {
        var message = ""
        val data = try {
            job()
        } catch (e: Exception) {
            message = if (e is java.io.IOException) "서버에 연결할 수 없습니다." else e.message ?: "요청에 실패했습니다."
            null
        }
        ui.post { if (!host.isDestroyed) done(data, message) }
    }.start()

    /** The server holds the points table, so new game rules need no app update. */
    private fun calculate() {
        val mine = ++run
        val values = typed()
        if (values.isNullOrEmpty()) {
            days.forEach { it.text = "—" }
            points.text = "—"
            parts.text = if (values == null) "숫자를 확인해 주세요. 26.1k처럼 적어도 됩니다." else "아직 읽은 숫자가 없습니다"
            return
        }
        work({ GuildSession.call(host.applicationContext, "/api/resources/estimate", Resources.json(values)) }) { data, message ->
            if (mine != run) return@work
            if (data == null) {
                days.forEach { it.text = "—" }
                points.text = "—"
                parts.text = message
                return@work
            }
            points.text = String.format(Locale.US, "%,d", data.optLong("points"))
            val daily = data.optJSONObject("days") ?: JSONObject()
            days.forEachIndexed { i, view ->
                val key = "${i + 1}"
                view.text = if (daily.has(key)) String.format(Locale.US, "%,d", daily.optLong(key)) else "—"
            }
            val found = data.optJSONObject("parts") ?: JSONObject()
            parts.text = listOf("skill" to "스킬", "mount" to "탈것", "petMerge" to "펫 합성", "mountMerge" to "탈것 합성").mapNotNull { (key, label) ->
                found.optJSONObject(key)?.let { String.format(Locale.US, "%s %,d회 %,d점", label, it.optLong("count"), it.optLong("points")) }
            }.joinToString("\n")
        }
    }

    /** Only for numbers corrected by hand, a changed nickname, or an upload that failed. */
    private fun send() {
        if (typed() == null) return Toast.makeText(host, "숫자를 확인해 주세요.", Toast.LENGTH_LONG).show()
        upload.isEnabled = false
        val app = host.applicationContext
        Thread {
            Resources.upload(app) { text -> ui.post { Toast.makeText(app, text, Toast.LENGTH_LONG).show() } }
            ui.post { upload.isEnabled = true }
        }.start()
    }
}
