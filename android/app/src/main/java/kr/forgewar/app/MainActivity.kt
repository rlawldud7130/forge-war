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
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("forge", MODE_PRIVATE) }
    private var trend:PresenceTrend.Panel?=null
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var txButton: Button
    private lateinit var rxButton: Button
    private var tx = false
    private var rx = false
    private var board = false
    private lateinit var boardButton: Button
    private lateinit var updateButton: Button
    private lateinit var gameButton: Button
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
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xff111827.toInt()
        window.navigationBarColor = 0xff111827.toInt()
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
        showDashboard()
    }

    private fun layout(title: String): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 30, 24, 20)
            setBackgroundColor(0xff101827.toInt())
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(0xff101827.toInt())
            isFillViewport=true
            if(Build.VERSION.SDK_INT>=30) setOnApplyWindowInsetsListener { view,insets ->
                val bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left,bars.top,bars.right,bars.bottom)
                insets
            }
            addView(box)
        })
        box.addView(TextView(this).apply {
            text = title
            textSize = 25f
            setTextColor(-1)
            setPadding(0,0,0,24)
        })
        return box
    }

    private fun input(hint: String, secret: Boolean = false): EditText = EditText(this).apply {
        this.hint = hint
        setHintTextColor(0xff9ca3af.toInt())
        setTextColor(-1)
        setSingleLine(true)
        inputType=android.text.InputType.TYPE_CLASS_TEXT
        if(secret) {
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod=android.text.method.PasswordTransformationMethod.getInstance()
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled=false
        }
        backgroundTintList = android.content.res.ColorStateList.valueOf(0xff60a5fa.toInt())
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
    }

    private fun validServer(base:String):Boolean {
        val url=runCatching { java.net.URI(base) }.getOrNull() ?: return false
        return !url.host.isNullOrBlank() && url.rawUserInfo==null && url.query==null && url.fragment==null &&
            url.path.isNullOrEmpty() && (url.scheme=="https" || (BuildConfig.DEBUG && base==BuildConfig.DEFAULT_SERVER && base=="http://10.0.2.2:18765"))
    }

    private fun serverSettings() {
        val address=input("https://서버주소").apply {
            setTextColor(0xff132035.toInt())
            setText(GuildSession.base(this@MainActivity))
        }
        val home=CheckBox(this).apply {
            text="NAS가 있는 집 Wi-Fi에서 우선 연결"
            isChecked=prefs.getBoolean(GuildConnection.homeKey,false)
        }
        val form=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(36,12,36,12)
            addView(address)
            addView(home)
        }
        AlertDialog.Builder(this).setTitle("서버 연결 설정").setView(form)
            .setNegativeButton("취소",null).setPositiveButton("저장") { _,_ ->
                val base=address.text.toString().trim().trimEnd('/')
                if(!validServer(base)) {
                    toast("서버의 HTTPS 주소를 확인해 주세요.")
                    return@setPositiveButton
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
                showDashboard()
            }.show()
    }

    private fun toast(text:String) = Toast.makeText(this,text,Toast.LENGTH_LONG).show()

    private fun renewService() {
        if(BridgeService.tx || BridgeService.rx || BridgeService.board) startForegroundService(Intent(this,BridgeService::class.java).setAction(BridgeService.RENEW))
    }

    private fun askOfficerCode() {
        val code=input("간부 코드",true).apply { setTextColor(0xff132035.toInt()) }
        val form=LinearLayout(this).apply {
            setPadding(36,12,36,12)
            addView(code,LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this).setTitle("간부 코드 입력").setView(form).setNegativeButton("취소",null)
            .setPositiveButton("확인") { _,_ ->
                val value=code.text.toString().trim()
                if(value.isNotEmpty()) session("간부로 전환했습니다.") { GuildSession.officer(this,value) }
            }.show()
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
                showDashboard()
            }
        }.start()
    }

    private fun showDashboard() {
        tx=BridgeService.tx
        rx=BridgeService.rx
        board=BridgeService.board
        root=layout("전쟁 점수")
        updateButton=button("") { update() }.apply {
            visibility=View.GONE
            setTextColor(-1)
            setBackgroundColor(0xff1273cc.toInt())
        }
        root.addView(updateButton)
        status=TextView(this).apply {
            text="서버 연결을 준비하고 있습니다"
            textSize=16f
            setTextColor(0xfffbbf24.toInt())
            setPadding(0,0,0,16)
        }
        root.addView(status)

        txButton=button("점수 송신 시작") { toggleTx() }
        rxButton=button("점수 수신 시작") {
            if(!rx && !Settings.canDrawOverlays(this)) {
                askOverlay()
                Toast.makeText(this,"수신 오버레이를 위해 권한을 허용해 주세요.",Toast.LENGTH_LONG).show()
            } else {
                rx=!rx
                updateService()
                refreshButtons()
                if(rx) offerGameLink()
            }
        }
        boardButton=button("잠금화면 점수판 켜기") { toggleBoard() }
        root.addView(txButton)
        root.addView(rxButton)
        gameButton=button("포지 바로가기 켜기") { setUpGameLink() }
        root.addView(gameButton)
        refreshGameLink()
        root.addView(boardButton)
        if(Build.VERSION.SDK_INT>=36 && !getSystemService(NotificationManager::class.java).canPostPromotedNotifications()) {
            root.addView(button("실시간 알림(Now Bar) 허용") {
                runCatching {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
                }.onFailure { toast("이 휴대폰에서는 설정 → 알림에서 실시간 알림을 켜 주세요.") }
            })
        }
        trend=PresenceTrend.Panel(this).also { root.addView(it) }
        root.addView(button("수신 오버레이 권한 설정") { askOverlay() })
        root.addView(OverlayOptions.controls(this) { updateService() })
        val officer=GuildSession.commands(prefs.getString("role",null))
        root.addView(button(if(officer) "간부 모드 해제" else "간부 코드 입력") {
            if(officer) session("간부 모드를 해제했습니다.") { GuildSession.leaveOfficer(this) } else askOfficerCode()
        })
        root.addView(button("서버 연결 설정") { serverSettings() })
        root.addView(TextView(this).apply {
            text="점수 송신을 켜고 게임의 전쟁 화면을 열면 자동으로 전송됩니다. 적 길드 명단을 열고 끝까지 스크롤하면 온라인 인원을 셉니다. 송신 중에 화면을 잠그면 송신이 멈춥니다.\n\n버전 ${BuildConfig.VERSION_NAME}"
            textSize=13f
            setTextColor(0xff9ca3af.toInt())
            setPadding(8,20,8,8)
        })
        refreshButtons()
        ui.removeCallbacksAndMessages(null)
        ui.post(object:Runnable { override fun run() {
            if(isFinishing || isDestroyed) return
            refreshStatus()
            ui.postDelayed(this,500)
        } })
    }

    private fun refreshGameLink() {
        gameButton.visibility=if(GameLink.allowed(this) && GameLink.find(this)!=null) View.GONE else View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        refreshGameLink()
    }

    /** Asked once. The button on the main screen stays until the shortcut works. */
    private fun offerGameLink() {
        if(prefs.getBoolean("gameLinkAsked",false) || gameButton.visibility!=View.VISIBLE) return
        prefs.edit().putBoolean("gameLinkAsked",true).apply()
        setUpGameLink()
    }

    private fun setUpGameLink() {
        if(GameLink.find(this)==null) {
            val apps=GameLink.launchers(this).map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }.sortedBy { it.first }
            AlertDialog.Builder(this).setTitle("포지마스터를 골라 주세요")
                .setItems(apps.map { it.first }.toTypedArray()) { _,i ->
                    GameLink.choose(this,apps[i].second)
                    refreshGameLink()
                    if(!GameLink.allowed(this)) askUsage()
                }.setNegativeButton("취소",null).show()
        } else if(!GameLink.allowed(this)) askUsage()
    }

    private fun askUsage() {
        AlertDialog.Builder(this).setTitle("포지 바로가기")
            .setMessage("포지마스터가 꺼져 있을 때 수신 창에 아이콘을 띄우려면, 다음 화면에서 Forge War의 사용 정보 접근을 켜 주세요. 포지마스터가 화면에 있는지만 확인하며 기록하거나 보내지 않습니다.")
            .setNegativeButton("나중에",null).setPositiveButton("설정 열기") { _,_ ->
                runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS,Uri.parse("package:$packageName"))) }
                    .onFailure { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
            }.show()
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
                else AlertDialog.Builder(this).setTitle("지금 업데이트할까요?")
                    .setMessage("업데이트하는 동안 앱이 꺼지고 송신과 수신이 멈춥니다. 전쟁 중이면 끝난 뒤에 하세요.")
                    .setNegativeButton("나중에",null).setPositiveButton("업데이트") { _,_ -> AppUpdate.install(this) }.show()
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
        status.setTextColor(if(idle) 0xffb4c6db.toInt() else if(healthy || (connected && !tx)) 0xff4ade80.toInt() else if(connected) 0xfffbbf24.toInt() else 0xfff87171.toInt())
    }

    override fun onDestroy() {
        idleCheck?.cancel()
        idleCheck=null
        unregisterReceiver(installResult)
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
