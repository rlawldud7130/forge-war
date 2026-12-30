package kr.forgewar.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/** Aggregate history lives in memory only. No roster identities are retained. */
object PresenceTrend {
    private data class Sample(val time: Long, val online: Int, val total: Int, val seen: Int = total)
    private val points = mutableListOf<Sample>()
    private var war = -1
    private var delta = 0L

    @Synchronized fun reset() {
        points.clear()
        war = -1
    }

    @Synchronized fun history(json: JSONArray?) {
        reset()
        if (json == null) return
        for (i in 0 until json.length()) {
            val row = json.optJSONArray(i) ?: continue
            points.add(Sample(row.optLong(0), row.optInt(1), row.optInt(2)))
        }
    }

    @Synchronized fun update(state: JSONObject) {
        val current = state.optInt("war")
        if (war != -1 && war != current) points.clear()
        war = current
        delta = state.optLong("serverAt", System.currentTimeMillis()) - System.currentTimeMillis()
        val row = state.optJSONObject("online") ?: return
        val at = row.optLong("at")
        if (points.lastOrNull()?.time != at) {
            points.add(Sample(at, row.optInt("online"), row.optInt("total"), row.optInt("seen", row.optInt("total"))))
            if (points.size > 240) points.removeAt(0)
        }
    }

    @Synchronized fun summary(): String {
        val p = points.lastOrNull() ?: return ""
        val secs = ((System.currentTimeMillis() + delta - p.time) / 1000).coerceAtLeast(0)
        val ago = when {
            secs < 60 -> "${secs}초 전"
            secs < 3600 -> "${secs/60}분 전"
            else -> "${secs/3600}시간 전"
        }
        val part = if (p.seen < p.total) "(${p.seen}명 확인) " else ""
        return "적 온라인 ${p.online}/${p.total} $part· $ago"
    }

    class Panel(c: Context): LinearLayout(c) {
        private val scale = resources.displayMetrics.density
        private val summary = TextView(c).apply {
            setTextColor(Ui.INK)
            typeface = Ui.font(c)
            textSize = 15f
            setPadding(8,18,8,18)
        }
        private val plot = object : View(c) {
            private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply {color=0xff157781.toInt();strokeWidth=2f*scale}
            override fun onDraw(canvas: Canvas) {
                val data = synchronized(PresenceTrend) { points.toList().takeLast(60) }
                if(data.isEmpty()) return
                val start = data.first().time
                val duration = (data.last().time-start).coerceAtLeast(1).toFloat()
                val max = data.maxOf { it.total }.coerceAtLeast(1)
                var px=0f
                var py=0f
                for((i,p) in data.withIndex()) {
                    val x=10*scale+(p.time-start)/duration*(width-20*scale)
                    val y=height-10*scale-p.online.toFloat()/max*(height-20*scale)
                    if(i>0) canvas.drawLine(px,py,x,y,ink)
                    canvas.drawCircle(x,y,2.5f*scale,ink)
                    px=x; py=y
                }
            }
        }
        init {
            orientation=VERTICAL
            addView(summary)
            addView(plot, LayoutParams(LayoutParams.MATCH_PARENT, (88*scale).toInt()))
            plot.visibility=GONE
            plot.contentDescription="적 온라인 인원 변화"
            summary.setOnClickListener { plot.visibility = if(plot.visibility==GONE) VISIBLE else GONE }
            refresh()
        }
        fun refresh() {
            val line=PresenceTrend.summary()
            visibility = if(line.isEmpty()) GONE else VISIBLE
            summary.text="$line  ▾"
            if(plot.visibility == VISIBLE) plot.invalidate()
        }
    }
}
