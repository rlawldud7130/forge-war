package kr.forgewar.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.content.pm.ServiceInfo
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import okhttp3.*
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.max
import java.util.concurrent.atomic.AtomicInteger

class BridgeService : Service() {
    companion object { const val START="kr.forgewar.START"; const val MODE="kr.forgewar.MODE"; const val CHANNEL="forge-war"; const val NOTIFY=401
        // A projection grant belongs to the running service, never to a saved Activity.
        @Volatile var tx=false
            private set
        @Volatile var rx=false
            private set
    }
    private val prefs by lazy { getSharedPreferences("forge", MODE_PRIVATE) }
    private val handler=Handler(Looper.getMainLooper())
    private val captureThread=HandlerThread("forge-war-capture").apply { start() }
    private val captureHandler=Handler(captureThread.looper)
    private val http by lazy { GuildConnection.builder(this).pingInterval(15,TimeUnit.SECONDS).retryOnConnectionFailure(true).build() }
    @Volatile private var socket:WebSocket?=null
    private var projection:MediaProjection?=null
    private var display:VirtualDisplay?=null
    private var reader:ImageReader?=null
    private var overlay:WindowManager?=null
    private val overlayViews= mutableListOf<android.view.View>()
    private var lastState:JSONObject?=null
    @Volatile private var lastAck=0L
    private var lastScan=0L
    private var buffer:android.graphics.Bitmap?=null
    private val colorTick=object:Runnable {
        override fun run() {
            if(destroyed) return
            refreshHealth()
            handler.postDelayed(this,200)
        }
    }
    private fun refreshHealth() {
        val healthy=connected && tx && lastAck>0 && SystemClock.elapsedRealtime()-lastAck<=460
        val msg=when { !connected -> "연결 오류"; healthy -> "정상 송신 중"; else -> "점수 화면 인식 대기" }
        statusView?.let { it.text=msg; it.setTextColor(when { !connected -> 0xffff6868.toInt();healthy -> 0xff4ade80.toInt();else -> 0xffffd24d.toInt() }) }
        if(prefs.getBoolean("healthy",false)!=healthy) prefs.edit().putBoolean("healthy",healthy).apply()
    }
    @Volatile private var config=JSONObject().put("confidence",0.80).put("maxJump",50000).put("fps",20).put("left",org.json.JSONArray(listOf(0.1,0.1,0.3,0.2))).put("right",org.json.JSONArray(listOf(0.6,0.1,0.3,0.2)))
    private var name=""; private var role="member"; @Volatile private var connected=false
    private var currentWar=0
    private var guilds=listOf("","")
    @Volatile private var surveyTicket:String?=null
    private var surveyProgress=RosterScanner.Progress(RosterScanner.State.DISABLED,null,0,0,0,0,0,"온라인 확인 전")
    @Volatile private var rosterScanner:RosterScanner?=null
    @Volatile private var scanInFlight=false
    private var onlineCount=0; private var onlineTotal=0; private var onlineAt=0L; private var surveying=false
    @Volatile private var surveyUploaded=false
    private var requestingSurvey=false
    private val seqCounter=AtomicInteger(0)
    @Volatile private var offset=0L; private var rtt=0L; private var lastPing=0L; private var lastPair=""; private var lastReport=0L; @Volatile private var lastScoreSeq=0; @Volatile private var pendingCommandSeq=0; private var lastScoreId=""; private var lastCommandId=""
    @Volatile private var destroyed=false
    private var recognizer:ScoreRecognizer?=null
    private var screenW=0; private var screenH=0; private var density=1
    private val frameLoop=object:Runnable { override fun run() { if(!tx || destroyed) return; val begin=SystemClock.elapsedRealtime(); processFrame(); val fps=config.optInt("fps",20).coerceIn(1,30); captureHandler.postDelayed(this,(1000L/fps-(SystemClock.elapsedRealtime()-begin)).coerceAtLeast(4)) } }
    private val pingLoop=object:Runnable { override fun run() { if(connected) { lastPing=System.currentTimeMillis(); socket?.send(JSONObject().put("type","ping").put("at",lastPing).put("rtt",rtt).toString()) }; handler.postDelayed(this,2000) } }

    override fun onCreate() { super.onCreate(); handler.post(colorTick); createChannel(); overlay=getSystemService(WINDOW_SERVICE) as WindowManager; if(Build.VERSION.SDK_INT>=29) startForeground(NOTIFY,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(NOTIFY,notification()) }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent==null) { stopSelf(); return START_NOT_STICKY }
        if(intent?.action==MODE) {
            rx=intent.getBooleanExtra("rx",rx)
            if(connected) socket?.send(JSONObject().put("type","mode").put("tx",tx).put("rx",rx).toString())
            showOverlay()
        } else if(intent?.action==START) {
            val newTx=intent.hasExtra("projectionData")
            if(tx && !newTx) stopCapture()
            tx=newTx; rx=intent.getBooleanExtra("rx",true)
            connect()
            if(tx) beginProjection(intent) else showOverlay()
            if(!tx && !rx) stopSelf()
            if(connected) socket?.send(JSONObject().put("type","mode").put("tx",tx).put("rx",rx).toString())
        }
        prefs.edit().putBoolean("tx",tx).putBoolean("rx",rx).apply()
        return START_NOT_STICKY
    }
    private fun createChannel() { if(Build.VERSION.SDK_INT>=26) { val c=NotificationChannel(CHANNEL,"Forge War 연결",NotificationManager.IMPORTANCE_LOW); (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(c) } }
    private fun notification():Notification = Notification.Builder(this,CHANNEL).setContentTitle("Forge War").setContentText("점수 공유 연결 유지 중").setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).build()
    private fun connect() {
        if(socket!=null || prefs.getString("token",null)==null) return
        val base=prefs.getString("server",BuildConfig.DEFAULT_SERVER) ?: return
        name=prefs.getString("name","") ?: ""; role=prefs.getString("role","member") ?: "member"
        val url=base.replaceFirst("https://","wss://").replaceFirst("http://","ws://")+"/ws"
        socket=http.newWebSocket(Request.Builder().url(url).build(),object:WebSocketListener() {
            override fun onOpen(webSocket:WebSocket,response:Response) { seqCounter.set(0); lastScoreSeq=0; pendingCommandSeq=0; webSocket.send(JSONObject().put("type","auth").put("token",prefs.getString("token","")).put("tx",tx).put("rx",rx).toString()) }
            override fun onMessage(webSocket:WebSocket,text:String) { handler.post { if(socket===webSocket && !destroyed) handle(JSONObject(text)) } }
            override fun onMessage(webSocket:WebSocket,bytes:ByteString) {}
            override fun onClosing(webSocket:WebSocket,code:Int,reason:String) { webSocket.close(code,null) }
            override fun onClosed(webSocket:WebSocket,code:Int,reason:String) { if(destroyed || socket!==webSocket) return; if(code==4401) { connected=false; socket=null; prefs.edit().remove("token").putBoolean("connected",false).putBoolean("healthy",false).putString("status","인증이 만료되었습니다. 다시 로그인해 주세요.").apply(); handler.post { stopSelf() } } else disconnect() }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) { if(socket===webSocket) disconnect() }
        })
    }
    private fun disconnect() { if(destroyed || (!connected && socket==null)) return; connected=false; socket=null; lastAck=0
        handler.post {
            surveyTicket=null; requestingSurvey=false
            surveyProgress=rosterScanner?.stop() ?: surveyProgress
            surveyUploaded=false
            lastState?.let { updateOverlayText(JSONObject(it.toString()).put("live",false)) }
            updateSurveyUi()
        }
        prefs.edit().putBoolean("connected",false).putBoolean("healthy",false).putString("status","서버 연결 끊김").apply(); handler.postDelayed({ if(!destroyed) connect() },1500) }
    private fun handle(o:JSONObject) {
        when(o.optString("type")) {
            "hello" -> { PresenceTrend.history(o.optJSONArray("onlineHistory")); offset=o.optLong("serverAt")-System.currentTimeMillis(); connected=true; role=o.optString("role",role); prefs.edit().putBoolean("connected",true).putString("status","연결됨").putString("role",role).apply(); config=o.optJSONObject("config") ?: config; recognizer=ScoreRecognizer(config); handler.removeCallbacks(pingLoop); handler.post(pingLoop); socket?.send(JSONObject().put("type","mode").put("tx",tx).put("rx",rx).toString()); showOverlay() }
            "role" -> { role=o.optString("role",role); prefs.edit().putString("role",role).apply(); showOverlay() }
            "config" -> { config=o.optJSONObject("config") ?: config; recognizer?.updateConfig(config) }
            "pong" -> { val now=System.currentTimeMillis(); rtt=max(0,now-lastPing); offset=o.optLong("serverAt")-(lastPing+now)/2 }
            "ack" -> {
                val ackSeq=o.optInt("seq")
                if(o.optBoolean("ok") && ackSeq==lastScoreSeq && lastPair.isNotEmpty() && tx) { lastAck=SystemClock.elapsedRealtime(); refreshHealth(); prefs.edit().putBoolean("healthy",true).putString("status","점수 확인 및 서버 수신 확인 완료").apply(); handler.post { statusView?.text="정상 송신 중" } }
                if(o.optBoolean("ok") && ackSeq==pendingCommandSeq) { pendingCommandSeq=0; buzz() }
                if(!o.optBoolean("ok") && ackSeq==lastScoreSeq) { lastAck=0; prefs.edit().putBoolean("healthy",false).putString("status",o.optString("reason","전송 오류")).apply(); handler.post { statusView?.text=if(connected) "점수 화면 인식 대기" else "연결 오류" } }
            }
            "state" -> {
                val score=o.optJSONObject("score"); val command=o.optJSONObject("command")
                lastState=o
                PresenceTrend.update(o)
                if(o.isNull("online")) { onlineAt=0; onlineTotal=0; onlineCount=0 }
                currentWar=o.optInt("war",currentWar)
                o.optJSONArray("guilds")?.let { if(it.length()>=2) guilds=listOf(it.optString(0),it.optString(1)) }
                surveying=o.optBoolean("surveying",surveying)
                o.optJSONObject("online")?.let { onlineCount=it.optInt("online"); onlineTotal=it.optInt("total"); onlineAt=it.optLong("at") }
                prefs.edit().putInt("active",o.optInt("active")).putInt("teamOnline",o.optInt("teamOnline",-1)).putLong("delay",score?.optLong("delayMs") ?: 0).apply()
                if(rx) { handler.post { updateOverlayText(o); score?.let { render("score",it.optString("id")) }; command?.let { render("command",it.optString("id")) } } }
                handler.post { updateSurveyUi() }
            }
            "survey" -> handleSurvey(o)
            "error" -> prefs.edit().putBoolean("healthy",false).putString("status",o.optString("reason","서버 오류")).apply()
        }
    }
    private fun render(kind:String,id:String) { if(id.isBlank()) return; val last=if(kind=="score") lastScoreId else lastCommandId; if(last==id) return; if(kind=="score") lastScoreId=id else lastCommandId=id; socket?.send(JSONObject().put("type","render").put("kind",kind).put("id",id).put("at",System.currentTimeMillis()+offset).put("client","android").toString()) }
    private fun sendCommand(action:String) { if(!connected || role !in listOf("admin","officer")) return; val seq=seqCounter.incrementAndGet(); pendingCommandSeq=seq; val now=System.currentTimeMillis()+offset; socket?.send(JSONObject().put("type","command").put("seq",seq).put("action",action).put("sentAt",now).toString()) }
    private fun handleSurvey(o:JSONObject) {
        requestingSurvey=false
        if(!o.optBoolean("ok")) { surveyTicket=null; surveyUploaded=false; rosterScanner?.stop(); handler.post { updateSurveyUi(); surveyView?.text=o.optString("reason","온라인 확인을 시작하지 못했습니다.") }; return }
        when(o.optString("phase")) {
            "started" -> { surveyTicket=o.optString("ticket"); surveyUploaded=false; surveyProgress=ensureScanner().start(guilds[1],guilds[0]); handler.post { updateSurveyUi() } }
            "cancelled" -> { surveyTicket=null; surveyProgress=ensureScanner().stop(); handler.post { updateSurveyUi() } }
            "done" -> { surveyTicket=null; surveying=false; surveyProgress=ensureScanner().stop(); handler.post { updateSurveyUi() } }
        }
    }
    private fun ensureScanner():RosterScanner { if(rosterScanner==null) rosterScanner=RosterScanner.create(180_000); return rosterScanner!! }
    private fun toggleSurvey() {
        if(!connected || !tx || requestingSurvey || role !in listOf("admin","officer")) return
        if(surveyTicket!=null) {
            if(!surveyUploaded) {
                socket?.send(JSONObject().put("type","surveyCancel").put("ticket",surveyTicket).toString())
                surveyTicket=null; surveyProgress=ensureScanner().stop(); updateSurveyUi()
            }
            return
        }
        if(currentWar<=0 || guilds.size!=2 || guilds[0].isBlank() || guilds[1].isBlank() || guilds[0]==guilds[1]) { surveyView?.text="길드 정보 확인 중"; return }
        if(surveying) { surveyView?.text="다른 간부가 확인 중입니다."; return }
        requestingSurvey=socket?.send(JSONObject().put("type","surveyStart").put("war",currentWar).toString())==true
        updateSurveyUi()
        surveyView?.text="상대 길드 확인 중"
    }
    private fun completeSurvey() {
        val ticket=surveyTicket ?: return
        if(surveyUploaded || surveyProgress.state!=RosterScanner.State.COMPLETE) return
        surveyUploaded=true
        socket?.send(JSONObject().put("type","surveyDone").put("ticket",ticket).put("online",surveyProgress.online).put("total",surveyProgress.total ?: surveyProgress.seen).put("unique",surveyProgress.seen).put("completedAt",System.currentTimeMillis()+offset).toString())
        updateSurveyUi()
    }
    private fun updateSurveyUi() {
        val active=surveyTicket!=null
        surveyView?.text=when {
            active && surveyProgress.total!=null -> "${surveyProgress.seen}/${surveyProgress.total}명 · ${surveyProgress.message.substringAfter("확인. ")}"
            active -> surveyProgress.message
            requestingSurvey -> "상대 길드 확인 중"
            surveying -> "다른 간부가 확인 중입니다."
            onlineAt>0L -> "상대 온라인 ${onlineCount}/${onlineTotal}명 · ${((System.currentTimeMillis()+offset-onlineAt)/1000).coerceAtLeast(0)}초 전"
            else -> "상대 온라인 확인 전"
        }
        surveyButton?.text=when { !active -> "온라인 체크"; surveyProgress.state==RosterScanner.State.COMPLETE -> "완료"; else -> "중단" }
        surveyButton?.isEnabled=connected && tx && role in listOf("admin","officer") && (active && surveyProgress.state!=RosterScanner.State.COMPLETE || !active && !surveying && !requestingSurvey && currentWar>0)
    }
    private fun beginProjection(i:Intent) {
        try {
            val code=i.getIntExtra("projectionCode",Activity.RESULT_CANCELED); val data=i.getParcelableExtra<Intent>("projectionData") ?: return
            if(Build.VERSION.SDK_INT>=29) startForeground(NOTIFY,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val manager=getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val activeProjection=manager.getMediaProjection(code,data) ?: throw IllegalStateException("화면 캡처 승인 실패")
            projection=activeProjection
            activeProjection.registerCallback(object:MediaProjection.Callback(){ override fun onStop(){ handler.post { if(projection===activeProjection && !destroyed) { stopCapture(); showOverlay(); if(!rx) stopSelf() } } } },captureHandler)
            val metrics=resources.displayMetrics; screenW=metrics.widthPixels; screenH=metrics.heightPixels; density=metrics.densityDpi
            reader=ImageReader.newInstance(screenW,screenH,PixelFormat.RGBA_8888,2)
            display=projection?.createVirtualDisplay("ForgeWarCapture",screenW,screenH,density,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,reader?.surface,null,captureHandler)
            recognizer=ScoreRecognizer(config); showOverlay(); captureHandler.removeCallbacks(frameLoop); captureHandler.post(frameLoop)
        } catch(e:Exception) { prefs.edit().putBoolean("healthy",false).putString("status","화면 캡처 시작 실패: ${e.message}").apply(); stopCapture(); showOverlay() }
    }
    private fun processFrame() {
        val image=runCatching { reader?.acquireLatestImage() }.getOrNull() ?: return
        try {
            val captureStarted=System.currentTimeMillis(); val captureElapsed=SystemClock.elapsedRealtime(); val plane=image.planes[0]; val pixel=plane.pixelStride; val row=plane.rowStride; val paddedW=row/pixel
            val padded=buffer?.takeIf { it.width==paddedW && it.height==image.height } ?:
                android.graphics.Bitmap.createBitmap(paddedW,image.height,android.graphics.Bitmap.Config.ARGB_8888).also {
                    buffer?.recycle(); buffer=it
                }
            padded.copyPixelsFromBuffer(plane.buffer)
            val bitmap=if(paddedW==image.width) padded else android.graphics.Bitmap.createBitmap(padded,0,0,image.width,image.height)
            val captureMs=SystemClock.elapsedRealtime()-captureElapsed
            // Always process the score before copying a frame for the lower-priority survey.
            val readerForFrame=recognizer
            val result=readerForFrame?.process(bitmap)
            try {
                if(result?.screenDetected==true) {
                    submitScore(result,captureStarted,captureMs)
                } else if(readerForFrame?.confirmingDigits != true && lastPair.isNotEmpty()) {
                    lastAck=0
                    socket?.send(JSONObject().put("type","lost").toString())
                    lastPair=""
                    prefs.edit().putBoolean("healthy",false).putString("status","점수 화면 인식 대기").apply()
                }
                val ticket=surveyTicket
                val scanner=rosterScanner
                if(ticket!=null && scanner!=null && !surveyUploaded && !scanInFlight && captureElapsed-lastScan>=240) {
                    lastScan=captureElapsed
                    val scanBitmap=bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888,false)
                    scanInFlight=true
                    RosterScanner.worker.execute {
                        fun finish(progress:RosterScanner.Progress?) {
                            scanBitmap.recycle()
                            handler.post {
                                scanInFlight=false
                                if(ticket==surveyTicket && !destroyed && progress!=null) {
                                    surveyProgress=progress
                                    updateSurveyUi()
                                    if(progress.state==RosterScanner.State.COMPLETE) completeSurvey()
                                }
                            }
                        }
                        try {
                            if(!destroyed && ticket==surveyTicket) scanner.process(scanBitmap) { finish(it) }
                            else finish(null)
                        } catch(_:Exception) { finish(null) }
                    }
                }
            } finally { if(bitmap!==padded) bitmap.recycle() }
        } catch(_:Exception) { lastAck=0 } finally { image.close() }
    }

    private fun submitScore(result:ScoreRecognizer.ScoreResult,captureStarted:Long,captureMs:Long) {
            val pair="${result.left}:${result.right}"
            val heartbeatMs=config.optLong("unchangedHeartbeatMs",200).coerceIn(100,2000)
            if(connected && (pair!=lastPair || SystemClock.elapsedRealtime()-lastReport>=heartbeatMs)) {
                lastPair=pair; lastReport=SystemClock.elapsedRealtime(); val seq=seqCounter.incrementAndGet()
                lastScoreSeq=seq
                val sent=socket?.send(JSONObject().put("type","score").put("seq",seq).put("left",result.left).put("right",result.right).put("confidence",result.confidence).put("capturedAt",captureStarted+offset).put("ocrMs",result.processingMs).put("captureMs",captureMs).toString()) ?: false
                if(!sent) { lastAck=0; prefs.edit().putBoolean("healthy",false).putString("status","연결 오류").apply() }
            }
    }
    private var scoreView:TextView?=null; private var statusView:TextView?=null
    private var surveyView:TextView?=null; private var surveyButton:Button?=null
    private fun showOverlay() {
        if(!SettingsOverlay.allowed(this)) return
        overlayViews.forEach { try { overlay?.removeView(it) } catch(_:Exception){} }; overlayViews.clear(); scoreView=null; statusView=null; surveyView=null; surveyButton=null
        if(!rx && !tx) return
        fun add(v:android.view.View,params:WindowManager.LayoutParams) { try { overlay?.addView(v,params); overlayViews.add(v) } catch(_:Exception){} }
        val status=TextView(this).apply { setTextColor(-1); textSize=12f; setPadding(10,5,10,5); text="점수 화면 인식 대기"; setBackgroundColor(0xcc111827.toInt()) }; statusView=status
        if(tx) add(status,WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT).apply { gravity=Gravity.TOP or Gravity.CENTER_HORIZONTAL; y=(24*density/160f).toInt(); alpha=.75f })
        if(rx) {
            val score=TextView(this).apply {
                setTextColor(-1)
                typeface=Typeface.MONOSPACE
                text="연결 중"
            }
            scoreView=score
            val params=WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT)
            OverlayOptions.score(this,params,score)
            OverlayOptions.draggable(score,score,params,requireNotNull(overlay),"score")
            add(score,params)
        }
        if(rx) lastState?.let { updateOverlayText(it) }
        refreshHealth()
        if(tx && role in listOf("admin","officer")) {
            val controls=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setBackgroundColor(0xcc111827.toInt()) }
            val info=TextView(this).apply { setTextColor(-1); textSize=12f; setPadding(8,2,8,2) }; surveyView=info; controls.addView(info)
            val online=Button(this).apply { setOnClickListener { toggleSurvey() } }; surveyButton=online; controls.addView(online,LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT))
            val row=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
            row.addView(Button(this).apply { text="발사 대기"; setBackgroundColor(0xffffc107.toInt()); setOnClickListener { sendCommand("hold") } },LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f))
            row.addView(Button(this).apply { text="발사"; setTextColor(-1); setBackgroundColor(0xffdc2626.toInt()); setOnClickListener { sendCommand("fire") } },LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f))
            controls.addView(row)
            val params=WindowManager.LayoutParams(((screenW.takeIf{it>0} ?: resources.displayMetrics.widthPixels)*0.72f).toInt(),WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT)
            OverlayOptions.command(this,params)
            info.minimumHeight=(resources.displayMetrics.density*32).toInt()
            info.gravity=Gravity.CENTER
            OverlayOptions.draggable(controls,info,params,requireNotNull(overlay),"command")
            add(controls,params)
            updateSurveyUi()
        }
    }
    private fun updateOverlayText(o:JSONObject) {
        val state=o.optJSONObject("score"); val command=o.optJSONObject("command")
        refreshHealth()
        val text=android.text.SpannableStringBuilder()
        fun part(label:String,color:Int) {
            val start=text.length
            text.append(label)
            if(label.isNotEmpty()) text.setSpan(ForegroundColorSpan(color),start,text.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        when(command?.optString("action")) {
            "fire" -> part("발사  ",0xffff606d.toInt())
            "hold" -> part("발사 대기  ",0xffffd24d.toInt())
        }
        val blue=0xff66b7ff.toInt(); val red=0xffff636e.toInt()
        fun fmt(v:Long)=String.format(java.util.Locale.US,"%,d",v)
        if(state!=null) {
            val l=state.optLong("left"); val r=state.optLong("right")
            part(fmt(kotlin.math.abs(l-r)),if(l>r) blue else if(l<r) red else -1)
            text.append("\n")
            part(fmt(l),blue); text.append("  "); part(fmt(r),red)
            if(!o.optBoolean("live") || !connected) {
                val age=((System.currentTimeMillis()+offset-o.optLong("lastSeen"))/1000).coerceAtLeast(0)
                part("\n마지막 점수 · ${age}초 전",0xffffd24d.toInt())
            }
        }
        val team=o.optInt("teamOnline",-1)
        val stats=if(connected) "송신자 ${o.optInt("active")}  우리 팀 온라인 ${if(team>=0) team else "—"}  ${state?.optLong("delayMs") ?: 0}ms" else "연결 끊김"
        if(text.isNotEmpty()) text.append("\n")
        part(stats,0xffb4c6db.toInt())
        val online=PresenceTrend.summary()
        if(online.isNotBlank()) part("\n$online",0xffc4e4d9.toInt())
        scoreView?.text=text
    }
    private fun buzz() { try { val v=getSystemService(VIBRATOR_SERVICE) as Vibrator; if(Build.VERSION.SDK_INT>=26) v.vibrate(VibrationEffect.createOneShot(55,80)) else @Suppress("DEPRECATION") v.vibrate(55) } catch(_:Exception){} }
    private fun stopCapture() {
        tx=false; lastAck=0; lastPair=""
        if(!destroyed && Build.VERSION.SDK_INT>=29) startForeground(NOTIFY,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        surveyTicket=null; requestingSurvey=false; surveyProgress=rosterScanner?.stop() ?: surveyProgress
        prefs.edit().putBoolean("healthy",false).putBoolean("tx",false).apply()
        captureHandler.removeCallbacks(frameLoop)
        val old=reader; reader=null
        display?.release(); display=null
        val prior=projection; projection=null; prior?.stop()
        captureHandler.post { old?.close(); if(!tx) { buffer?.recycle(); buffer=null } }
        if(connected && !destroyed) socket?.send(JSONObject().put("type","mode").put("tx",false).put("rx",rx).toString())
    }
    override fun onConfigurationChanged(newConfig:android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if(!destroyed && (tx || rx)) showOverlay()
    }
    override fun onDestroy() { destroyed=true; connected=false; rx=false; prefs.edit().putBoolean("connected",false).putBoolean("rx",false).putString("status","대기").apply(); rosterScanner?.close(); rosterScanner=null; handler.removeCallbacksAndMessages(null); captureHandler.removeCallbacksAndMessages(null); stopCapture(); captureThread.quitSafely(); socket?.close(1000,"stop"); socket=null; overlayViews.forEach { try { overlay?.removeView(it) } catch(_:Exception){} }; super.onDestroy() }
    override fun onBind(intent:Intent?)=null
}

private object SettingsOverlay { fun allowed(context:Context)=android.provider.Settings.canDrawOverlays(context) }
