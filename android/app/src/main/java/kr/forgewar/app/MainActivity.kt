package kr.forgewar.app

import android.app.*
import android.content.*
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.*
import okhttp3.*
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    companion object {
        const val WAR=0
        const val SCAN=1
        const val TABLE=2
        const val SETTINGS=3
    }
    private val prefs by lazy { getSharedPreferences("forge", MODE_PRIVATE) }
    private var trend:PresenceTrend.Panel?=null
    private val pages=arrayOfNulls<View>(4)
    private val tabs=ArrayList<LinearLayout>()
    private lateinit var holder:FrameLayout
    private var tab=WAR
    private var scanPage:ScanPage?=null
    private var table:TableView?=null
    private lateinit var status: TextView
    private lateinit var txButton: GameButton
    private lateinit var rxButton: GameButton
    private var tx = false
    private var rx = false
    private var board = false
    private lateinit var boardButton: GameButton
    private lateinit var updateButton: GameButton
    private val notificationRequest = 501
    private val installResult = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = AppUpdate.result(this@MainActivity, intent)
    }
    private val idleClient by lazy { GuildConnection.builder(this).callTimeout(6,TimeUnit.SECONDS).build() }
    @Volatile private var idleCheck:Call?=null
    private var checking=false
    private var nextCheck=0L
    private var idleCounts=""
    private val projectionRequest = 500
    private val scanRequest = 502
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.statusBarColor = Ui.SLATE
        @Suppress("DEPRECATION")
        window.navigationBarColor = Ui.SLATE
        // Never reuse a session from the older local-only test server on the guild service.
        val oldBase = prefs.getString("server", null)
        if (BuildConfig.DEFAULT_SERVER.startsWith("https://") &&
            (oldBase == "http://10.0.2.2:18765" || (oldBase == null && prefs.contains("token")))) {
            prefs.edit().remove("token").remove("role").remove("server").apply()
        }
        prefs.edit().remove("name").apply()
        val results = IntentFilter(AppUpdate.STATUS)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(installResult, results, RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(installResult, results)
        build()
        select(intent.getIntExtra("tab",savedInstanceState?.getInt("tab") ?: WAR))
    }

    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        if(intent.hasExtra("tab")) select(intent.getIntExtra("tab",WAR))
    }

    override fun onSaveInstanceState(outState:Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab",tab)
    }

    private fun dp(n:Float)=Ui.dp(this,n)

    /** Four pages above a bar with four tabs. Pages stay alive while another one is shown. */
    private fun build() {
        holder=FrameLayout(this).apply { setBackgroundColor(Ui.TEAL) }
        val bar=LinearLayout(this).apply { setPadding(dp(6f),dp(6f),dp(6f),dp(6f)) }
        listOf("점수" to R.drawable.g_swords,"재화 스캔" to R.drawable.g_scan,"재화표" to R.drawable.g_table,"설정" to R.drawable.g_gear).forEachIndexed { i,(label,icon) ->
            val item=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                gravity=Gravity.CENTER
                isClickable=true
                isFocusable=true
                contentDescription=label
                setPadding(0,dp(5f),0,dp(7f))
                addView(Ui.icon(this@MainActivity,icon,30f))
                addView(OutlineText(this@MainActivity).apply {
                    text=label
                    textSize=12f
                    outline=2.5f
                    gravity=Gravity.CENTER
                    setPadding(dp(3f),dp(2f),dp(3f),dp(1f))
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                setOnClickListener { select(i) }
            }
            tabs.add(item)
            bar.addView(item,LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f).apply { setMargins(dp(3f),0,dp(3f),0) })
        }
        val frame=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(Ui.SLATE)
            addView(holder,LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,0,1f))
            addView(View(context).apply { setBackgroundColor(Ui.INK) },LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,dp(3f)))
            addView(bar)
        }
        setContentView(frame)
        if(Build.VERSION.SDK_INT>=30) frame.setOnApplyWindowInsetsListener { view,insets ->
            val bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom)
            WindowInsets.CONSUMED
        }
        ui.removeCallbacksAndMessages(null)
        ui.post(object:Runnable { override fun run() {
            if(isFinishing || isDestroyed) return
            refreshStatus()
            scanPage?.refresh()
            ui.postDelayed(this,500)
        } })
    }

    private fun select(index:Int) {
        tab=index.coerceIn(WAR,SETTINGS)
        val page=pages[tab] ?: when(tab) {
            WAR -> warPage()
            SCAN -> ScanPage(this) { startScan() }.also { scanPage=it }.let { scroll("재화 스캔",it) }
            TABLE -> TableView(this,"/resources",::officerLogin).also { table=it }
            else -> settingsPage()
        }.also {
            pages[tab]=it
            holder.addView(it,FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT))
        }
        pages.forEach { it?.visibility=if(it===page) View.VISIBLE else View.GONE }
        tabs.forEachIndexed { i,item ->
            item.isSelected=i==tab
            item.background=if(i==tab) Ui.panel(this,Ui.BLUE,12f,3f) else null
        }
        if(tab==TABLE) table?.reload()
        if(tab!=SCAN) getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(holder.windowToken,0)
    }

    /** Officer rights and the server change what these pages show. */
    private fun rebuild() {
        for(i in listOf(WAR,SETTINGS)) {
            pages[i]?.let { holder.removeView(it) }
            pages[i]=null
        }
        // The hidden page owns views that the status loop updates.
        if(tab!=WAR) {
            val now=tab
            select(WAR)
            select(now)
        } else select(WAR)
        table?.reload()
    }

    private fun scroll(title:String,content:View):View {
        val head=OutlineText(this).apply {
            text=title
            textSize=22f
            outline=4f
            setBackgroundColor(Ui.SLATE)
            setPadding(dp(18f),dp(10f),dp(18f),dp(12f))
        }
        return LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            addView(head,Ui.row())
            addView(View(context).apply { setBackgroundColor(Ui.INK) },LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,dp(3f)))
            addView(ScrollView(context).apply {
                isFillViewport=true
                content.setPadding(dp(14f),dp(14f),dp(14f),dp(20f))
                addView(content)
            },LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,0,1f))
        }
    }

    private fun validServer(base:String):Boolean {
        val url=runCatching { java.net.URI(base) }.getOrNull() ?: return false
        return !url.host.isNullOrBlank() && url.rawUserInfo==null && url.query==null && url.fragment==null &&
            url.path.isNullOrEmpty() && (url.scheme=="https" || (BuildConfig.DEBUG && base==BuildConfig.DEFAULT_SERVER && base=="http://10.0.2.2:18765"))
    }

    private fun serverSettings() {
        val address=Ui.input(this,"https://서버주소").apply {
            setText(GuildSession.base(this@MainActivity))
        }
        val home=CheckBox(this).apply {
            text="NAS가 있는 집 Wi-Fi에서 우선 연결"
            typeface=Ui.font(context)
            setTextColor(Ui.INK)
            isChecked=prefs.getBoolean(GuildConnection.homeKey,false)
        }
        val form=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            addView(address)
            addView(home)
        }
        Ui.dialog(this,"서버 연결 설정",content=form,choices=arrayOf(Ui.Choice("저장") {
                val base=address.text.toString().trim().trimEnd('/')
                if(!validServer(base)) {
                    toast("서버의 HTTPS 주소를 확인해 주세요.")
                    return@Choice
                }
                val moved=base!=GuildSession.base(this)
                prefs.edit().putString("server",base).putBoolean(GuildConnection.homeKey,home.isChecked).apply()
                // A session belongs to one server and is never sent to another.
                if(moved) {
                    GuildSession.expire(this,null)
                    PresenceTrend.reset()
                }
                renewService()
                nextCheck=0L
                rebuild()
            },Ui.Choice("취소",Ui.SLATE_LIGHT)))
    }

    private fun toast(text:String) = Toast.makeText(this,text,Toast.LENGTH_LONG).show()

    private fun renewService() {
        if(BridgeService.tx || BridgeService.rx || BridgeService.board) startForegroundService(Intent(this,BridgeService::class.java).setAction(BridgeService.RENEW))
    }

    private fun officerLogin() {
        val code=Ui.input(this,"간부 코드").apply {
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod=android.text.method.PasswordTransformationMethod.getInstance()
            typeface=Ui.font(context)
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled=false
        }
        Ui.dialog(this,"간부 로그인","지시 버튼과 재화표 열 삭제를 쓸 수 있습니다.",code,Ui.Choice("로그인") {
            val value=code.text.toString().trim()
            if(value.isNotEmpty()) session("간부로 로그인했습니다.") { GuildSession.officer(this,value) }
        },Ui.Choice("취소",Ui.SLATE_LIGHT))
    }

    private fun session(done:String,work:() -> Unit) {
        Thread {
            val error=runCatching(work).exceptionOrNull()
            runOnUiThread {
                if(isFinishing || isDestroyed) return@runOnUiThread
                toast(when(error) { null ->
                    done
                    is java.io.IOException -> "연결할 수 없습니다. 네트워크를 확인해 주세요."
                    else -> error.message ?: "요청에 실패했습니다."
                })
                renewService()
                rebuild()
            }
        }.start()
    }

    private fun warPage():View {
        val gap=dp(10f)
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        updateButton=Ui.button(this,"",Ui.GOLD) { update() }.apply { visibility=View.GONE }
        box.addView(updateButton,Ui.row().apply { bottomMargin=gap })
        val card=Ui.card(this)
        card.addView(Ui.text(this,"연결 상태",13f,Ui.MUTED))
        status=Ui.text(this,"서버 연결을 준비하고 있습니다",19f)
        card.addView(status,Ui.row(top=dp(2f)))
        trend=PresenceTrend.Panel(this).also { card.addView(it) }
        box.addView(card,Ui.row())
        txButton=Ui.button(this,"점수 송신 시작") { toggleTx() }
        rxButton=Ui.button(this,"점수 수신 시작") {
            if(!rx && !Settings.canDrawOverlays(this)) {
                askOverlay()
                toast("수신 창을 띄우려면 권한을 허용해 주세요.")
            } else {
                rx=!rx
                updateService()
                refreshButtons()
            }
        }
        boardButton=Ui.button(this,"잠금화면 점수판 켜기") { toggleBoard() }
        for(one in listOf(txButton,rxButton,boardButton)) box.addView(one,Ui.row(top=gap))
        val help=Ui.card(this)
        help.addView(Ui.text(this,"점수 송신을 켜고 게임의 전쟁 화면을 열면 자동으로 전송됩니다. 적 길드 명단을 열고 끝까지 스크롤하면 온라인 인원을 셉니다. 송신 중에 화면을 잠그면 송신이 멈춥니다.",14f,Ui.MUTED).apply { setLineSpacing(0f,1.2f) })
        box.addView(help,Ui.row(top=dp(16f)))
        tx=BridgeService.tx
        rx=BridgeService.rx
        board=BridgeService.board
        refreshButtons()
        return scroll("전쟁 점수",box)
    }

    private fun settingsPage():View {
        val gap=dp(10f)
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        fun section(title:String,vararg views:View) {
            val card=Ui.card(this)
            card.addView(Ui.text(this,title,17f))
            for(one in views) card.addView(one,Ui.row(top=gap))
            box.addView(card,Ui.row(top=if(box.childCount==0) 0 else dp(12f)))
        }
        section("도움말",Ui.button(this,"움직이는 사용법 보기") { showGuide() })
        val officer=GuildSession.commands(prefs.getString("role",null))
        section("간부",Ui.button(this,if(officer) "간부 로그아웃" else "간부 로그인",if(officer) Ui.RED else Ui.BLUE) {
            if(officer) session("간부에서 로그아웃했습니다.") { GuildSession.leaveOfficer(this) } else officerLogin()
        })
        section("화면 위 창",Ui.button(this,"다른 앱 위에 표시 권한") { askOverlay() },OverlayOptions.controls(this) { updateService() })
        if(Build.VERSION.SDK_INT>=36 && !getSystemService(NotificationManager::class.java).canPostPromotedNotifications())
            section("잠금화면 점수판",Ui.button(this,"실시간 알림(Now Bar) 허용") {
                runCatching {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
                }.onFailure { toast("이 휴대폰에서는 설정 → 알림에서 실시간 알림을 켜 주세요.") }
            })
        section("서버",Ui.button(this,"서버 연결 설정",Ui.SLATE_LIGHT) { serverSettings() })
        box.addView(Ui.text(this,"버전 ${BuildConfig.VERSION_NAME}",13f,0xff06282c.toInt()).apply { gravity=Gravity.CENTER },Ui.row(top=dp(16f)))
        return scroll("설정",box)
    }

    private fun showGuide() {
        val dialog=Dialog(this,android.R.style.Theme_Material_Light_NoActionBar)
        val page=TableView(this,"/static/guide.html") {}
        val head=LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(18f),dp(8f),dp(12f),dp(10f))
            addView(OutlineText(context).apply {
                text="사용법"
                textSize=22f
                outline=4f
                setPadding(dp(4f),dp(2f),0,dp(2f))
            },LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f))
            addView(Ui.button(context,"닫기",Ui.SLATE_LIGHT) { dialog.dismiss() })
        }
        val frame=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(Ui.SLATE)
            addView(head,Ui.row())
            addView(View(context).apply { setBackgroundColor(Ui.INK) },LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,dp(3f)))
            addView(page,LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,0,1f))
        }
        dialog.setContentView(frame)
        if(Build.VERSION.SDK_INT>=30) frame.setOnApplyWindowInsetsListener { view,insets ->
            val bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom)
            WindowInsets.CONSUMED
        }
        @Suppress("DEPRECATION")
        dialog.window?.apply {
            statusBarColor=Ui.SLATE
            navigationBarColor=Ui.SLATE
        }
        dialog.setOnDismissListener { page.destroy() }
        page.reload()
        dialog.show()
    }

    override fun onResume() {
        super.onResume()
        table?.onResume()
    }

    override fun onPause() {
        table?.onPause()
        super.onPause()
    }

    private fun startScan() {
        if(ScanService.running) {
            startService(Intent(this,ScanService::class.java).setAction(ScanService.STOP))
            return
        }
        // Android gives an app one screen capture at a time.
        if(tx) {
            toast("점수 송신을 끈 뒤 스캔해 주세요.")
            return
        }
        if(!Settings.canDrawOverlays(this)) {
            askOverlay()
            toast("스캔 진행 창을 띄우려면 권한을 허용해 주세요.")
            return
        }
        @Suppress("DEPRECATION")
        startActivityForResult((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent(),scanRequest)
    }

    private fun toggleBoard() {
        if(board) {
            board=false
            updateService()
            refreshButtons()
            return
        }
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),notificationRequest)
            return
        }
        startBoard()
    }

    private fun startBoard() {
        if(!getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            toast("잠금화면 점수판을 쓰려면 알림을 허용해 주세요.")
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
            return
        }
        board=true
        updateService()
        refreshButtons()
        // Without this exemption some phones pause the connection while the screen is off.
        if(!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) runCatching {
            @Suppress("BatteryLife")
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,Uri.parse("package:$packageName")))
        }
    }

    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        // After a refusal this opens the notification settings, where it can still be allowed.
        if(requestCode==notificationRequest && grantResults.isNotEmpty()) startBoard()
    }

    private fun update() {
        when(AppUpdate.state) {
            AppUpdate.State.AVAILABLE, AppUpdate.State.FAILED -> AppUpdate.download(this)
            AppUpdate.State.READY -> {
                if(!AppUpdate.allowed(this)) {
                    toast("'이 출처 허용'을 켠 뒤 돌아와 다시 눌러 주세요.")
                    return
                }
                if(!tx && !rx && !board) AppUpdate.install(this)
                else Ui.dialog(this,"지금 업데이트할까요?","업데이트하는 동안 앱이 꺼지고 송신과 수신이 멈춥니다. 전쟁 중이면 끝난 뒤에 하세요.",
                    choices=arrayOf(Ui.Choice("업데이트") { AppUpdate.install(this) },Ui.Choice("나중에",Ui.SLATE_LIGHT)))
            }
            AppUpdate.State.INSTALLING -> AppUpdate.again()
            else -> {}
        }
    }

    private fun refreshUpdate() {
        AppUpdate.check(this)
        val name=AppUpdate.release?.name.orEmpty()
        val label=when(AppUpdate.state) {
            AppUpdate.State.NONE -> ""
            AppUpdate.State.AVAILABLE -> "새 버전 $name 받기 (${(AppUpdate.release?.size ?: 0)/1_000_000}MB)"
            AppUpdate.State.DOWNLOADING -> "새 버전 $name 받는 중 ${AppUpdate.percent}%"
            AppUpdate.State.READY -> "새 버전 $name 업데이트"
            AppUpdate.State.INSTALLING -> "$name 설치 중"
            AppUpdate.State.FAILED -> "${AppUpdate.error} · 다시 시도"
        }
        updateButton.visibility=if(label.isEmpty()) View.GONE else View.VISIBLE
        if(updateButton.text.toString()!=label) updateButton.text=label
    }

    private fun toggleTx() {
        if(tx) {
            tx=false
            updateService()
            refreshButtons()
            return
        }
        if(!Settings.canDrawOverlays(this)) {
            askOverlay()
            Toast.makeText(this,"상태와 명령 오버레이를 위해 권한을 허용해 주세요.",Toast.LENGTH_LONG).show()
            return
        }
        if(ScanService.running) {
            toast("재화 스캔을 끝낸 뒤 송신해 주세요.")
            return
        }
        val mgr=getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mgr.createScreenCaptureIntent(),projectionRequest)
    }

    private fun askOverlay() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }
    @Deprecated("Android projection consent callback")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==projectionRequest && resultCode==RESULT_OK && data!=null) {
            tx=true
            val i=Intent(this,BridgeService::class.java).setAction(BridgeService.START)
                .putExtra("projectionCode",resultCode)
                .putExtra("projectionData",data)
                .putExtra("rx",rx)
                .putExtra("board",board)
            startForegroundService(i)
            refreshButtons()
        }
        if(requestCode==scanRequest && resultCode==RESULT_OK && data!=null) {
            startForegroundService(Intent(this,ScanService::class.java).putExtra("projectionCode",resultCode).putExtra("projectionData",data))
            toast("게임을 열고 화면을 하나씩 열어 주세요.")
        }
    }

    private fun updateService() {
        if(tx) startForegroundService(Intent(this,BridgeService::class.java).setAction(BridgeService.MODE).putExtra("rx",rx).putExtra("board",board))
        else if(rx || board) startForegroundService(Intent(this,BridgeService::class.java).setAction(BridgeService.START).putExtra("rx",rx).putExtra("board",board))
        else stopService(Intent(this,BridgeService::class.java))
    }

    private fun refreshButtons() {
        if(::txButton.isInitialized) {
            txButton.text=if(tx) "점수 송신 중지" else "점수 송신 시작"
            rxButton.text=if(rx) "점수 수신 중지" else "점수 수신 시작"
            boardButton.text=if(board) "잠금화면 점수판 끄기" else "잠금화면 점수판 켜기"
            txButton.paint(if(tx) Ui.RED else Ui.BLUE)
            rxButton.paint(if(rx) Ui.RED else Ui.BLUE)
            boardButton.paint(if(board) Ui.RED else Ui.SLATE_LIGHT)
        }
    }
    // Keep an open dashboard visible to the team even before an overlay is started.
    private fun checkIdleLogin() {
        if (!hasWindowFocus() || checking || SystemClock.elapsedRealtime()<nextCheck) return
        val base=GuildSession.base(this)
        nextCheck=SystemClock.elapsedRealtime()+5000
        checking=true
        Thread {
            var expired=false
            var token:String?=null
            val counts=runCatching {
                token=GuildSession.ensure(this)
                val check=idleClient.newCall(Request.Builder().url("$base/api/me").header("Authorization","Bearer $token").build())
                idleCheck=check
                check.execute().use { response ->
                    expired=response.code==401
                    if(!response.isSuccessful) return@use ""
                    val data=JSONObject(response.body?.string().orEmpty())
                    "송신자 ${data.optInt("active")}"
                }
            }.getOrDefault("")
            ui.post {
                checking=false
                idleCheck=null
                if(expired) {
                    GuildSession.expire(this,token)
                    nextCheck=0L
                }
                idleCounts=counts.ifEmpty { if(expired) "" else "서버에 연결할 수 없습니다" }
            }
        }.start()
    }

    private fun refreshStatus() {
        if(!::status.isInitialized) return
        refreshUpdate()
        if(tx!=BridgeService.tx || rx!=BridgeService.rx || board!=BridgeService.board) {
            tx=BridgeService.tx
            rx=BridgeService.rx
            board=BridgeService.board
            refreshButtons()
        }
        trend?.refresh()
        val idle=!tx && !rx && !board
        if(idle) checkIdleLogin() else {
            idleCounts=""
            nextCheck=0L
        }
        val healthy=tx && prefs.getBoolean("healthy",false)
        val connected=!idle && prefs.getBoolean("connected",false)
        val s=when {
            idle -> "대기"
            !connected -> "연결 중"
            healthy -> "점수 전송 중"
            tx -> "점수 화면 대기"
            else -> "연결됨"
        }
        status.text=when {
            idle -> idleCounts.ifEmpty { s }
            !connected -> s
            else -> "$s\n송신자 ${prefs.getInt("active",0)} · ${prefs.getLong("delay",0)} ms"
        }
        status.setTextColor(if(idle) Ui.MUTED else if(healthy || (connected && !tx)) Ui.GREEN else if(connected) 0xff8a5a00.toInt() else Ui.DANGER)
    }

    override fun onDestroy() {
        idleCheck?.cancel()
        idleCheck=null
        unregisterReceiver(installResult)
        table?.destroy()
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
