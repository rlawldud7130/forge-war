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
    companion object {
        const val START="kr.forgewar.START"
        const val MODE="kr.forgewar.MODE"
        const val RENEW="kr.forgewar.RENEW"
        const val BOARD_OFF="kr.forgewar.BOARD_OFF"
        const val CHANNEL="forge-war"
        const val NOTIFY=401
        // A projection grant belongs to the running service, never to a saved Activity.
        @Volatile var tx=false
            private set
        @Volatile var rx=false
            private set
        /** The lock screen board. It receives scores without needing the overlay window. */
        @Volatile var board=false
            private set
    }
    private val prefs by lazy { getSharedPreferences("forge", MODE_PRIVATE) }
    private val handler=Handler(Looper.getMainLooper())
    private val captureThread=HandlerThread("forge-war-capture").apply { start() }
    private val captureHandler=Handler(captureThread.looper)
    private val http by lazy {
        GuildConnection.builder(this).pingInterval(15,TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    }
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
    private var frame:android.graphics.Bitmap?=null
    private var frameResult:ScoreRecognizer.ScoreResult?=null
    @Volatile private var captureVisible=true
    private val power by lazy { getSystemService(POWER_SERVICE) as PowerManager }
    private val colorTick=object:Runnable {
        override fun run() {
            if(destroyed) return
            refreshHealth()
            handler.postDelayed(this,200)
        }
    }
    @Volatile private var rejectedAt=0L
    /** Overlay windows as left, top, right, bottom in screen pixels. They can hide digits from the capture. */
    @Volatile private var covered:List<IntArray> = emptyList()
    private fun refreshHealth() {
        val now=SystemClock.elapsedRealtime()
        covered=overlayViews.filter { it.isAttachedToWindow }.map { v ->
            IntArray(2).also(v::getLocationOnScreen).let { intArrayOf(it[0],it[1],it[0]+v.width,it[1]+v.height) }
        }
        val healthy=connected && tx && lastAck>0 && now-lastAck<=1000
        val hidden=screenW>0 && covered.any {
            it[0]<screenW*.82 && it[2]>screenW*.19 && it[1]<screenH*.165 && it[3]>screenH*.143
        }
        val (msg,color)=when {
            !connected -> "연결 끊김 · 다시 연결 중" to 0xffff6868.toInt()
            healthy -> "점수 전송 중" to 0xff4ade80.toInt()
            now-rejectedAt<1500 -> "점수 확인 중" to 0xffffd24d.toInt()
            hidden -> "이 창들이 점수를 가리지 않게 옮겨 주세요" to 0xffffd24d.toInt()
            else -> "점수 화면 대기" to 0xffffd24d.toInt()
        }
        statusView?.let { view ->
            val text=android.text.SpannableStringBuilder("● $msg")
            text.setSpan(ForegroundColorSpan(color),0,text.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val roster=rosterText()
            if(roster.isNotEmpty()) text.append("\n").append(roster)
            if(view.text.toString()!=text.toString()) view.text=text
        }
        if(prefs.getBoolean("healthy",false)!=healthy) prefs.edit().putBoolean("healthy",healthy).apply()
    }

    private fun rosterText():String {
        val p=rosterProgress
        if(!rosterOpen) {
            // Keep the result readable for a while after the list closes, also when nobody is online.
            if(rosterClosedAt==0L || SystemClock.elapsedRealtime()-rosterClosedAt>12000) return ""
            return when {
                p.state==RosterScanner.State.OWN_GUILD || p.seen==0 -> ""
                p.total==0 -> "적 온라인 ${p.online}명 · ${p.seen}명 확인\n총원을 읽지 못해 공유 안 됨"
                p.seen*5<p.total*4 -> "적 온라인 ${p.online}명 · ${p.seen}/${p.total}명 확인\n끝까지 스크롤해야 공유됩니다"
                else -> "적 온라인 ${p.online}명 · ${p.seen}/${p.total}명 확인"+if(rosterShared) " · 공유됨" else ""
            }
        }
        return when(p.state) {
            RosterScanner.State.OWN_GUILD -> "우리 길드 명단은 세지 않습니다"
            RosterScanner.State.COMPLETE -> "적 온라인 ${p.online}명 · ${p.total}명 모두 확인"+if(rosterShared) " · 공유됨" else ""
            RosterScanner.State.COUNTING -> "적 온라인 ${p.online}명 · ${p.seen}/${p.total}명 확인"
            else -> if(p.seen>0) "적 온라인 ${p.online}명 · ${p.seen}명 확인" else "적 명단 확인 중"
        }
    }
    @Volatile private var config=JSONObject()
        .put("confidence",0.80)
        .put("maxJump",50000)
        .put("fps",20)
        .put("left",org.json.JSONArray(listOf(0.1,0.1,0.3,0.2)))
        .put("right",org.json.JSONArray(listOf(0.6,0.1,0.3,0.2)))
    private var role="member"
    @Volatile private var connected=false
    private var currentWar=0
    private var guilds=listOf("","")
    private var rosterScanner:RosterScanner?=null
    @Volatile private var rosterProgress=RosterScanner.Progress(RosterScanner.State.IDLE,0,0,0)
    @Volatile private var rosterOpen=false
    @Volatile private var rosterShared=false
    private var rosterSent=""
    private var rosterSentAt=0L
    private var rosterSeenAt=0L
    @Volatile private var rosterClosedAt=0L
    private var warScreenAt=0L
    private val seqCounter=AtomicInteger(0)
    @Volatile private var offset=0L
    private var rtt=0L
    private var lastPing=0L
    private var lastPair=""
    private var lastReport=0L
    @Volatile private var lastScoreSeq=0
    @Volatile private var pendingCommandSeq=0
    private var lastScoreId=""
    private var lastCommandId=""
    @Volatile private var destroyed=false
    private var recognizer:ScoreRecognizer?=null
    private var screenW=0
    private var screenH=0
    private var density=1
    private val frameLoop=object:Runnable {
        override fun run() {
            if(!tx || destroyed) return
            val begin=SystemClock.elapsedRealtime()
            processFrame()
            val fps=config.optInt("fps",20).coerceIn(1,30)
            captureHandler.postDelayed(this,(1000L/fps-(SystemClock.elapsedRealtime()-begin)).coerceAtLeast(4))
        }
    }
    @Volatile private var gameWatch:GameLink.Watch?=null
    @Volatile private var gameIcon:android.graphics.drawable.Drawable?=null
    @Volatile private var gameAway=false
    private val gameLoop=object:Runnable {
        override fun run() {
            if(destroyed || !rx) return
            if(power.isInteractive) {
                // Permission or the chosen game can change while the overlay is open.
                val name=if(GameLink.allowed(this@BridgeService)) GameLink.find(this@BridgeService) else null
                if(name!=gameWatch?.game) {
                    gameWatch=name?.let { GameLink.Watch(this@BridgeService,it) }
                    gameIcon=name?.let { GameLink.icon(this@BridgeService,it) }
                }
                val away=runCatching { gameWatch?.check()==false }.getOrDefault(false)
                if(away!=gameAway) {
                    gameAway=away
                    handler.post { showGame() }
                }
            }
            captureHandler.postDelayed(this,1000)
        }
    }

    private fun showGame() {
        val icon=gameIcon.takeIf { gameAway }
        scoreView?.offerGame(icon) {
            val name=gameWatch?.game
            if(name==null || !GameLink.open(this,name)) notice("포지마스터를 열지 못했습니다")
        }
    }
    private var shownBoard:ScoreNotification.Board?=null
    private var shownAt=0L
    private var boardQueued=false
    private var wakeLock:PowerManager.WakeLock?=null
    private var alertedOrder=""
    private val pingLoop=object:Runnable {
        override fun run() {
            if(connected) {
                lastPing=System.currentTimeMillis()
                socket?.send(JSONObject().put("type","ping").put("at",lastPing).put("rtt",rtt).toString())
            }
            handler.postDelayed(this,2000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        handler.post(colorTick)
        createChannel()
        overlay=getSystemService(WINDOW_SERVICE) as WindowManager
        foreground(false)
    }

    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent==null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if(intent.action==MODE) {
            rx=intent.getBooleanExtra("rx",rx)
            setBoard(intent.getBooleanExtra("board",board))
            sendMode()
            showOverlay()
        } else if(intent.action==BOARD_OFF) {
            setBoard(false)
            sendMode()
            if(!tx && !rx) stopSelf()
        } else if(intent.action==RENEW) {
            // The stored session changed, for example after an officer code was accepted.
            val old=socket
            socket=null
            connected=false
            lastAck=0
            old?.close(1000,"renew")
            connect()
            if(!tx && !rx && !board) stopSelf()
        } else if(intent.action==START) {
            val newTx=intent.hasExtra("projectionData")
            if(tx && !newTx) stopCapture()
            tx=newTx
            rx=intent.getBooleanExtra("rx",true)
            setBoard(intent.getBooleanExtra("board",board))
            connect()
            if(tx) beginProjection(intent) else showOverlay()
            if(!tx && !rx && !board) stopSelf()
            sendMode()
        }
        prefs.edit().putBoolean("tx",tx).putBoolean("rx",rx).apply()
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if(Build.VERSION.SDK_INT>=26) {
            val c=NotificationChannel(CHANNEL,"Forge War 연결",NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(c)
        }
    }

    private fun sendMode() {
        if(connected) socket?.send(JSONObject().put("type","mode").put("tx",tx).put("rx",rx || board).toString())
    }

    private fun foreground(capturing:Boolean) {
        val type=when {
            capturing -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            // A live board has no six hour limit under this type.
            Build.VERSION.SDK_INT>=34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        if(Build.VERSION.SDK_INT>=29) startForeground(NOTIFY,notification(),type) else startForeground(NOTIFY,notification())
    }

    private fun setBoard(on:Boolean) {
        if(board==on) return
        board=on
        shownBoard=null
        if(on) {
            ScoreNotification.channel(this)
            // Scores keep arriving while the screen is off.
            wakeLock=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"forgewar:board").apply {
                setReferenceCounted(false)
                acquire()
            }
        } else {
            wakeLock?.release()
            wakeLock=null
        }
        if(!destroyed) (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFY,notification())
    }

    /** At most one change a second. A new order or a lost connection shows at once. */
    private fun refreshBoard() {
        if(!board || destroyed) return
        val next=ScoreNotification.board(lastState,connected)
        val shown=shownBoard
        if(next==shown) return
        val wait=if(shown==null || next.order!=shown.order) 0L else 1000-(SystemClock.elapsedRealtime()-shownAt)
        if(wait>0) {
            if(!boardQueued) {
                boardQueued=true
                handler.postDelayed({
                    boardQueued=false
                    refreshBoard()
                },wait)
            }
            return
        }
        shownAt=SystemClock.elapsedRealtime()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFY,notification())
    }

    /** Vibrates once for a fresh order. An order from before this phone connected stays silent. */
    private fun alertOrder(state:JSONObject) {
        val command=state.optJSONObject("command") ?: return
        val order=ScoreOverlay.Order.of(command)
        val at=command.optLong("at")
        val key="$order/$at"
        if(key==alertedOrder) return
        alertedOrder=key
        if((rx || board) && System.currentTimeMillis()+offset-at<10000) ScoreNotification.vibrate(this,order)
    }

    private fun notification():Notification = if(board)
        ScoreNotification.build(this,ScoreNotification.board(lastState,connected).also { shownBoard=it })
    else Notification.Builder(this,CHANNEL)
        .setContentTitle("Forge War")
        .setContentText("점수 공유 연결 유지 중")
        .setSmallIcon(R.drawable.ic_score)
        .setOngoing(true)
        .build()
    private var joining=false

    /** Runs on the main thread. A missing session is created in the background first. */
    private fun connect() {
        if(destroyed || socket!=null || joining) return
        val token=GuildSession.token(this)
        if(token==null) {
            joining=true
            Thread {
                val ok=runCatching { GuildSession.ensure(this) }.isSuccess
                handler.post {
                    joining=false
                    if(!destroyed) {
                        if(ok) connect() else handler.postDelayed({ connect() },2500)
                    }
                }
            }.start()
            return
        }
        val base=GuildSession.base(this)
        role=prefs.getString("role","member") ?: "member"
        val url=base.replaceFirst("https://","wss://").replaceFirst("http://","ws://")+"/ws"
        socket=http.newWebSocket(Request.Builder().url(url).build(),object:WebSocketListener() {
            override fun onOpen(webSocket:WebSocket,response:Response) {
                seqCounter.set(0)
                lastScoreSeq=0
                pendingCommandSeq=0
                webSocket.send(JSONObject()
                    .put("type","auth")
                    .put("token",token)
                    .put("tx",tx)
                    .put("rx",rx || board)
                    .toString())
            }
            override fun onMessage(webSocket:WebSocket,text:String) {
                handler.post {
                    if(socket===webSocket && !destroyed) handle(JSONObject(text))
                }
            }
            override fun onMessage(webSocket:WebSocket,bytes:ByteString) {}
            override fun onClosing(webSocket:WebSocket,code:Int,reason:String) { webSocket.close(code,null) }
            override fun onClosed(webSocket:WebSocket,code:Int,reason:String) {
                if(destroyed || socket!==webSocket) return
                if(code==4401) GuildSession.expire(this@BridgeService,token)
                disconnect()
            }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) { if(socket===webSocket) disconnect() }
        })
    }

    private fun disconnect() {
        if(destroyed || (!connected && socket==null)) return
        connected=false
        socket=null
        lastAck=0
        handler.post {
            lastState?.let { updateOverlayText(JSONObject(it.toString()).put("live",false)) }
            refreshBoard()
        }
        prefs.edit().putBoolean("connected",false).putBoolean("healthy",false).putString("status","서버 연결 끊김").apply()
        handler.postDelayed({ if(!destroyed) connect() },1500)
    }

    private fun handle(o:JSONObject) {
        when(o.optString("type")) {
            "hello" -> {
                PresenceTrend.history(o.optJSONArray("onlineHistory"))
                offset=o.optLong("serverAt")-System.currentTimeMillis()
                connected=true
                role=o.optString("role",role)
                prefs.edit().putBoolean("connected",true).putString("status","연결됨").putString("role",role).apply()
                config=o.optJSONObject("config") ?: config
                recognizer=ScoreRecognizer(config)
                handler.removeCallbacks(pingLoop)
                handler.post(pingLoop)
                sendMode()
                showOverlay()
                refreshBoard()
            }
            "role" -> {
                role=o.optString("role",role)
                prefs.edit().putString("role",role).apply()
                showOverlay()
            }
            "config" -> {
                config=o.optJSONObject("config") ?: config
                recognizer?.updateConfig(config)
            }
            "pong" -> {
                val now=System.currentTimeMillis()
                rtt=max(0,now-lastPing)
                offset=o.optLong("serverAt")-(lastPing+now)/2
            }
            "ack" -> {
                val ackSeq=o.optInt("seq")
                if(o.optBoolean("ok") && ackSeq==lastScoreSeq && lastPair.isNotEmpty() && tx) {
                    lastAck=SystemClock.elapsedRealtime()
                    refreshHealth()
                }
                if(ackSeq==pendingCommandSeq) {
                    pendingCommandSeq=0
                    if(o.optBoolean("ok")) buzz() else notice("지시 실패: "+o.optString("reason","서버가 거부했습니다"))
                }
                if(!o.optBoolean("ok") && ackSeq==lastScoreSeq) {
                    lastAck=0
                    rejectedAt=SystemClock.elapsedRealtime()
                    refreshHealth()
                }
            }
            "state" -> {
                val score=o.optJSONObject("score")
                val command=o.optJSONObject("command")
                lastState=o
                PresenceTrend.update(o)
                currentWar=o.optInt("war",currentWar)
                o.optJSONArray("guilds")?.let { if(it.length()>=2) guilds=listOf(it.optString(0),it.optString(1)) }
                prefs.edit()
                    .putInt("active",o.optInt("active"))
                    .putInt("teamOnline",o.optInt("teamOnline",-1))
                    .putLong("delay",score?.optLong("delayMs") ?: 0)
                    .apply()
                refreshBoard()
                alertOrder(o)
                if(rx) {
                    handler.post {
                        updateOverlayText(o)
                        score?.let { render("score",it.optString("id")) }
                        command?.let { render("command",it.optString("id")) }
                    }
                }
            }
            "roster" -> {
                rosterShared=o.optBoolean("ok")
                refreshHealth()
            }
            "error" -> if(pendingCommandSeq!=0) {
                pendingCommandSeq=0
                notice("지시 실패: 서버가 이 지시를 모릅니다. 서버를 1.5로 업데이트해야 합니다.")
            } else prefs.edit().putBoolean("healthy",false).putString("status",o.optString("reason","서버 오류")).apply()
        }
    }

    private fun render(kind:String,id:String) {
        if(id.isBlank()) return
        val last=if(kind=="score") lastScoreId else lastCommandId
        if(last==id) return
        if(kind=="score") lastScoreId=id else lastCommandId=id
        socket?.send(JSONObject()
            .put("type","render")
            .put("kind",kind)
            .put("id",id)
            .put("at",System.currentTimeMillis()+offset)
            .put("client","android")
            .toString())
    }

    private fun sendCommand(action:String) {
        if(!connected || !GuildSession.commands(role)) return
        val seq=seqCounter.incrementAndGet()
        pendingCommandSeq=seq
        val now=System.currentTimeMillis()+offset
        socket?.send(JSONObject()
            .put("type","command")
            .put("seq",seq)
            .put("action",action)
            .put("sentAt",now)
            .toString())
    }

    /** Runs on the capture thread. An open opponent list is counted without any button. */
    private fun scanRoster(bitmap:android.graphics.Bitmap) {
        val now=SystemClock.elapsedRealtime()
        if(now-lastScan<90) return
        lastScan=now
        val panel=if(now-warScreenAt<3000) RosterScanner.findPanel(bitmap) else null
        if(panel==null) {
            if(rosterOpen && now-rosterSeenAt>1200) {
                val p=rosterProgress
                if(p.state==RosterScanner.State.COUNTING && p.seen*5>=p.total*4) shareRoster(p,now)
                rosterClosedAt=now
                rosterOpen=false
                rosterScanner?.reset()
            }
            return
        }
        val scanner=rosterScanner ?: RosterScanner.create().also { rosterScanner=it }
        if(!rosterOpen) {
            scanner.reset()
            rosterShared=false
            rosterSent=""
            rosterOpen=true
        }
        rosterSeenAt=now
        val own=guilds[0].takeIf { it.isNotBlank() && it!="우리 길드" } ?: OWN_GUILD
        val p=scanner.process(bitmap,panel,own,covered)
        rosterProgress=p
        if(p.state==RosterScanner.State.COMPLETE) shareRoster(p,now)
    }

    private fun shareRoster(p:RosterScanner.Progress,now:Long) {
        val key="${p.seen}/${p.total}/${p.online}"
        if(!connected || currentWar<=0 || key==rosterSent && rosterShared || now-rosterSentAt<3200) return
        rosterSent=key
        rosterSentAt=now
        socket?.send(JSONObject()
            .put("type","roster")
            .put("war",currentWar)
            .put("online",p.online)
            .put("total",p.total)
            .put("seen",p.seen)
            .put("completedAt",System.currentTimeMillis()+offset)
            .toString())
    }

    private fun beginProjection(i:Intent) {
        try {
            val code=i.getIntExtra("projectionCode",Activity.RESULT_CANCELED)
            val data=i.getParcelableExtra<Intent>("projectionData") ?: return
            foreground(true)
            val manager=getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val activeProjection=manager.getMediaProjection(code,data) ?: throw IllegalStateException("화면 캡처 승인 실패")
            projection=activeProjection
            activeProjection.registerCallback(object:MediaProjection.Callback(){ override fun onStop(){
                    handler.post {
                        if(projection===activeProjection && !destroyed) {
                            stopCapture()
                            showOverlay()
                            if(!rx && !board) stopSelf()
                        }
                    }
                }
                override fun onCapturedContentVisibilityChanged(isVisible:Boolean) { captureVisible=isVisible }
            },captureHandler)
            // Metrics without the system bars would shrink the mirrored screen and move the score.
            density=resources.displayMetrics.densityDpi
            if(Build.VERSION.SDK_INT>=30) requireNotNull(overlay).maximumWindowMetrics.bounds.let {
                screenW=it.width()
                screenH=it.height()
            }
            else android.util.DisplayMetrics().also {
                @Suppress("DEPRECATION") requireNotNull(overlay).defaultDisplay.getRealMetrics(it)
            }.let {
                screenW=it.widthPixels
                screenH=it.heightPixels
            }
            captureVisible=true
            reader=ImageReader.newInstance(screenW,screenH,PixelFormat.RGBA_8888,2)
            display=projection?.createVirtualDisplay("ForgeWarCapture",screenW,screenH,density,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,reader?.surface,null,captureHandler)
            recognizer=ScoreRecognizer(config)
            showOverlay()
            captureHandler.removeCallbacks(frameLoop)
            captureHandler.post(frameLoop)
        } catch(e:Exception) {
        prefs.edit().putBoolean("healthy",false).putString("status","화면 캡처 시작 실패: ${e.message}").apply()
        stopCapture()
        showOverlay()
        }
    }

    /** Android delivers a frame only when the screen changes, so an unchanged screen reuses the last one. */
    private fun processFrame() {
        val captureStarted=System.currentTimeMillis()
        val captureElapsed=SystemClock.elapsedRealtime()
        val image=runCatching { reader?.acquireLatestImage() }.getOrNull()
        try {
            if(image!=null) {
                val plane=image.planes[0]
                val paddedW=plane.rowStride/plane.pixelStride
                val padded=buffer?.takeIf { it.width==paddedW && it.height==image.height } ?:
                    android.graphics.Bitmap.createBitmap(paddedW,image.height,android.graphics.Bitmap.Config.ARGB_8888).also {
                        buffer?.recycle()
                        buffer=it
                    }
                padded.copyPixelsFromBuffer(plane.buffer)
                if(frame!==padded) frame?.takeIf { it!==buffer && !it.isRecycled }?.recycle()
                frame=if(paddedW==image.width) padded
                    else android.graphics.Bitmap.createBitmap(padded,0,0,image.width,image.height)
                frameResult=null
            }
        } catch(_:Exception) {
        frame=null
        lastAck=0
        } finally { image?.close() }
        val bitmap=frame ?: return
        val captureMs=SystemClock.elapsedRealtime()-captureElapsed
        if(!captureVisible || !power.isInteractive) {
            loseScore()
            return
        }
        try {
            val readerForFrame=recognizer
            val result=frameResult ?: readerForFrame?.process(bitmap)?.also { frameResult=it }
            if(result?.screenDetected==true) {
                warScreenAt=SystemClock.elapsedRealtime()
                submitScore(result,captureStarted,captureMs)
            } else if(readerForFrame?.confirmingDigits!=true) loseScore()
            scanRoster(bitmap)
        } catch(_:Exception) { lastAck=0 }
    }

    private fun loseScore() {
        if(lastPair.isEmpty()) return
        lastAck=0
        lastPair=""
        socket?.send(JSONObject().put("type","lost").toString())
    }

    private fun submitScore(result:ScoreRecognizer.ScoreResult,captureStarted:Long,captureMs:Long) {
            val pair="${result.left}:${result.right}"
            val heartbeatMs=config.optLong("unchangedHeartbeatMs",200).coerceIn(100,2000)
            if(connected && (pair!=lastPair || SystemClock.elapsedRealtime()-lastReport>=heartbeatMs)) {
                lastPair=pair
                lastReport=SystemClock.elapsedRealtime()
                val seq=seqCounter.incrementAndGet()
                lastScoreSeq=seq
                val sent=socket?.send(JSONObject()
                    .put("type","score")
                    .put("seq",seq)
                    .put("left",result.left)
                    .put("right",result.right)
                    .put("confidence",result.confidence)
                    .put("capturedAt",captureStarted+offset)
                    .put("ocrMs",result.processingMs)
                    .put("captureMs",captureMs)
                    .toString()) ?: false
                if(!sent) {
                    lastAck=0
                    prefs.edit().putBoolean("healthy",false).putString("status","연결 오류").apply()
                }
            }
    }
    private var scoreView:ScoreOverlay?=null
    private var scoreParams:WindowManager.LayoutParams?=null
    private var statusView:TextView?=null

    private fun showOverlay() {
        if(!SettingsOverlay.allowed(this)) return
        overlayViews.forEach { try { overlay?.removeView(it) } catch(_:Exception){} }
        overlayViews.clear()
        scoreView=null
        statusView=null
        if(!rx && !tx) return
        fun add(v:android.view.View,params:WindowManager.LayoutParams) {
            try {
                overlay?.addView(v,params)
                overlayViews.add(v)
            } catch(_:Exception){}
        }
        if(tx) {
            val status=TextView(this).apply {
                setTextColor(-1)
                textSize=12f
                typeface=Typeface.DEFAULT_BOLD
                val d=resources.displayMetrics.density
                setPadding((8*d).toInt(),(4*d).toInt(),(8*d).toInt(),(4*d).toInt())
                maxWidth=if(rx) (resources.displayMetrics.widthPixels-OverlayOptions.scoreWidth(this@BridgeService)-6*d).toInt().coerceAtLeast((110*d).toInt())
                    else (resources.displayMetrics.widthPixels*.6).toInt()
                setBackgroundColor(0xee09111e.toInt())
            }
            statusView=status
            val params=WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply { alpha=.8f }
            OverlayOptions.draggable(status,status,params,requireNotNull(overlay),"status")
            add(status,params)
        }
        if(rx) {
            val score=ScoreOverlay(this)
            scoreView=score
            showGame()
            captureHandler.removeCallbacks(gameLoop)
            captureHandler.post(gameLoop)
            val params=WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT)
            scoreParams=params
            OverlayOptions.score(this,params,score)
            OverlayOptions.draggable(score,score,params,requireNotNull(overlay),"score")
            add(score,params)
        }
        if(rx) lastState?.let { updateOverlayText(it) }
        refreshHealth()
        if(tx && GuildSession.commands(role)) {
            val controls=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                setBackgroundColor(0xcc111827.toInt())
            }
            val info=TextView(this).apply {
                setTextColor(-1)
                textSize=12f
                setPadding(8,2,8,2)
                text="간부 지시  ·  여기를 잡고 옮기기"
            }
            controls.addView(info)
            val row=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
            row.addView(Button(this).apply {
                text="평시"
                setTextColor(-1)
                setBackgroundColor(0xff475569.toInt())
                setOnClickListener { sendCommand("clear") }
            },LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f))
            row.addView(Button(this).apply {
                text="발사 대기"
                setBackgroundColor(0xffffc107.toInt())
                setOnClickListener { sendCommand("hold") }
            },LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f))
            row.addView(Button(this).apply {
                text="발사"
                setTextColor(-1)
                setBackgroundColor(0xffdc2626.toInt())
                setOnClickListener { sendCommand("fire") }
            },LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f))
            controls.addView(row)
            val params=WindowManager.LayoutParams(
                ((screenW.takeIf{it>0} ?: resources.displayMetrics.widthPixels)*0.72f).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            OverlayOptions.command(this,params)
            info.minimumHeight=(resources.displayMetrics.density*26).toInt()
            info.gravity=Gravity.CENTER
            OverlayOptions.draggable(controls,info,params,requireNotNull(overlay),"command")
            add(controls,params)
        }
    }

    private fun updateOverlayText(o:JSONObject) {
        refreshHealth()
        val view=scoreView ?: return
        val before=view.order
        view.show(o,connected,System.currentTimeMillis()+offset,tx)
        val params=scoreParams ?: return
        // An active order must be unmistakable, so the chosen transparency applies only without one.
        if(before!=view.order) {
            params.alpha=if(view.order==ScoreOverlay.Order.NONE) OverlayOptions.opacity(this) else .97f
            if(view.isAttachedToWindow) runCatching { overlay?.updateViewLayout(view,params) }
        }
    }

    private fun notice(text:String) = android.widget.Toast.makeText(this,text,android.widget.Toast.LENGTH_LONG).show()

    private fun buzz() {
        try {
            val v=getSystemService(VIBRATOR_SERVICE) as Vibrator
            if(Build.VERSION.SDK_INT>=26) v.vibrate(VibrationEffect.createOneShot(55,80)) else @Suppress("DEPRECATION") v.vibrate(55)
        } catch(_:Exception){}
    }

    private fun stopCapture() {
        tx=false
        lastAck=0
        lastPair=""
        if(!destroyed) foreground(false)
        prefs.edit().putBoolean("healthy",false).putBoolean("tx",false).apply()
        captureHandler.removeCallbacks(frameLoop)
        val old=reader
        reader=null
        display?.release()
        display=null
        val prior=projection
        projection=null
        prior?.stop()
        captureHandler.post {
            old?.close()
            rosterOpen=false
            rosterScanner?.reset()
            if(!tx) {
                frame?.takeIf { it!==buffer }?.recycle()
                frame=null
                frameResult=null
                buffer?.recycle()
                buffer=null
                warScreenAt=0L
            }
        }
        if(!destroyed) sendMode()
    }

    override fun onConfigurationChanged(newConfig:android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if(!destroyed && (tx || rx)) showOverlay()
    }

    override fun onDestroy() {
        destroyed=true
        connected=false
        rx=false
        setBoard(false)
        prefs.edit().putBoolean("connected",false).putBoolean("rx",false).apply()
        handler.removeCallbacksAndMessages(null)
        captureHandler.removeCallbacksAndMessages(null)
        stopCapture()
        captureHandler.post {
            rosterScanner?.close()
            rosterScanner=null
        }
        captureThread.quitSafely()
        socket?.close(1000,"stop")
        socket=null
        overlayViews.forEach { try { overlay?.removeView(it) } catch(_:Exception){} }
        super.onDestroy()
    }

    /** Android limits some background services. Leaving in time avoids a crash. */
    override fun onTimeout(startId:Int,fgsType:Int) { stopSelf() }

    override fun onBind(intent:Intent?)=null
}

private const val OWN_GUILD="[KRE] ELITE KOR"
private object SettingsOverlay { fun allowed(context:Context)=android.provider.Settings.canDrawOverlays(context) }
