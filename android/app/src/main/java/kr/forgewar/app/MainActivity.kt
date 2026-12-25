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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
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
    private val idleClient by lazy { GuildConnection.builder(this).callTimeout(6,TimeUnit.SECONDS).build() }
    private var idleCheck:Call?=null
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
        if (prefs.getString("token", null) == null) showLogin() else showDashboard()
    }

    private fun layout(title: String): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 30, 24, 20); setBackgroundColor(0xff101827.toInt()) }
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
        box.addView(TextView(this).apply { text = title; textSize = 25f; setTextColor(-1); setPadding(0,0,0,24) })
        return box
    }
    private fun input(hint: String, secret: Boolean = false): EditText = EditText(this).apply {
        this.hint = hint; setHintTextColor(0xff9ca3af.toInt()); setTextColor(-1)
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
    private fun button(label: String, onClick: () -> Unit) = Button(this).apply { text = label; setOnClickListener { onClick() } }
    private fun validServer(base:String):Boolean {
        val url=runCatching { java.net.URI(base) }.getOrNull() ?: return false
        return !url.host.isNullOrBlank() && url.rawUserInfo==null && url.query==null && url.fragment==null &&
            url.path.isNullOrEmpty() && (url.scheme=="https" || (BuildConfig.DEBUG && base==BuildConfig.DEFAULT_SERVER && base=="http://10.0.2.2:18765"))
    }
    private fun showLogin() {
        ui.removeCallbacksAndMessages(null)
        idleCheck?.cancel(); idleCheck=null; idleCounts=""; nextCheck=0L
        val box = layout("점수 공유")
        box.addView(button("서버 연결 설정") {
            val address=input("https://서버주소").apply {
                setTextColor(0xff132035.toInt())
                setText(prefs.getString("server",BuildConfig.DEFAULT_SERVER))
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
                    if(validServer(base)) prefs.edit().putString("server",base)
                        .putBoolean(GuildConnection.homeKey,home.isChecked).apply()
                    else Toast.makeText(this,"서버의 HTTPS 주소를 확인해 주세요.",Toast.LENGTH_LONG).show()
                }.show()
        })
        val name=input("닉네임 (선택)").apply { setText(prefs.getString("name","길드원")) }; val code=input("길드 접속 코드",true)
        listOf(name,code).forEach(box::addView)

        fun go() {
            val base = prefs.getString("server",BuildConfig.DEFAULT_SERVER).orEmpty().trimEnd('/')
            if (!validServer(base)) { Toast.makeText(this,"서버의 HTTPS 주소를 확인해 주세요.",Toast.LENGTH_LONG).show(); return }
            val displayName=name.text.toString().trim()
            val json = JSONObject().put("name", displayName).put("code",code.text.toString().trim())
            val client = GuildConnection.builder(this).callTimeout(10,TimeUnit.SECONDS).build()
            val req = Request.Builder().url(base + "/api/login").post(json.toString().toByteArray(Charsets.UTF_8).toRequestBody("application/json".toMediaType())).build()
            Thread {
                try {
                    client.newCall(req).execute().use { res ->
                        val body = res.body?.string().orEmpty(); if(!res.isSuccessful) throw IllegalStateException(JSONObject(body).optString("detail","로그인에 실패했습니다."))
                        val data=JSONObject(body); prefs.edit().putString("server",base).putString("token",data.getString("token")).putString("name",data.getString("name")).putString("role",data.getString("role")).apply()
                        runOnUiThread { showDashboard() }
                    }
                } catch(e:Exception) { runOnUiThread { Toast.makeText(this, if(e is java.io.IOException) "연결할 수 없습니다. 모바일 데이터나 서버 연결 설정을 확인하세요." else e.message ?: "접속에 실패했습니다.",Toast.LENGTH_LONG).show() } }
            }.start()
        }
        box.addView(button("접속") { go() })
    }
    private fun showDashboard() {
        tx=BridgeService.tx; rx=BridgeService.rx
        root=layout("전쟁 점수")
        status=TextView(this).apply { text="서버 연결을 준비하고 있습니다"; textSize=16f; setTextColor(0xfffbbf24.toInt()); setPadding(0,0,0,16) }; root.addView(status)

        txButton=button("점수 송신 시작") { toggleTx() }; rxButton=button("점수 수신 시작") { if(!rx && !Settings.canDrawOverlays(this)) { askOverlay(); Toast.makeText(this,"수신 오버레이를 위해 권한을 허용해 주세요.",Toast.LENGTH_LONG).show() } else { rx=!rx; updateService(); refreshButtons() } }
        root.addView(txButton); root.addView(rxButton)
        trend=PresenceTrend.Panel(this).also { root.addView(it) }
        root.addView(button("수신 오버레이 권한 설정") { askOverlay() })
        root.addView(OverlayOptions.controls(this) { updateService() })
        root.addView(button("로그아웃") { stopService(Intent(this,BridgeService::class.java)); logOut(); showLogin() })
        refreshButtons()
        ui.removeCallbacksAndMessages(null)
        ui.post(object:Runnable { override fun run() {
            if(isFinishing || isDestroyed) return
            if(prefs.getString("token",null)==null) { showLogin(); return }
            refreshStatus()
            ui.postDelayed(this,500)
        } })
    }
    private fun logOut() {
        val base=prefs.getString("server",BuildConfig.DEFAULT_SERVER) ?: return
        val token=prefs.getString("token",null)
        prefs.edit().remove("token").putBoolean("rx",false).putBoolean("tx",false).apply()
        PresenceTrend.reset()
        if(token!=null && validServer(base)) Thread {
            runCatching {
                val req=Request.Builder().url("$base/api/logout").header("Authorization","Bearer $token")
                    .post("{}".toRequestBody("application/json".toMediaType())).build()
                GuildConnection.builder(this).build().newCall(req).execute().close()
            }
        }.start()
    }
    private fun toggleTx() {
        if(tx) { tx=false; updateService(); refreshButtons(); return }
        if(!Settings.canDrawOverlays(this)) { askOverlay(); Toast.makeText(this,"상태와 명령 오버레이를 위해 권한을 허용해 주세요.",Toast.LENGTH_LONG).show(); return }
        val mgr=getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mgr.createScreenCaptureIntent(),projectionRequest)
    }
    private fun askOverlay() { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
    @Deprecated("Android projection consent callback")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) { super.onActivityResult(requestCode,resultCode,data); if(requestCode==projectionRequest && resultCode==RESULT_OK && data!=null) { tx=true; val i=Intent(this,BridgeService::class.java).setAction(BridgeService.START).putExtra("projectionCode",resultCode).putExtra("projectionData",data).putExtra("rx",rx); startForegroundService(i); refreshButtons() } }
    private fun updateService() {
        if(tx) startForegroundService(Intent(this,BridgeService::class.java).setAction(BridgeService.MODE).putExtra("rx",rx))
        else if(rx) startForegroundService(Intent(this,BridgeService::class.java).setAction(BridgeService.START).putExtra("rx",true))
        else stopService(Intent(this,BridgeService::class.java))
    }
    private fun refreshButtons() { if(::txButton.isInitialized) { txButton.text=if(tx) "점수 송신 중지" else "점수 송신 시작"; rxButton.text=if(rx) "점수 수신 중지" else "점수 수신 시작" } }
    // Keep an open dashboard visible to the team even before an overlay is started.
    private fun checkIdleLogin() {
        if (!hasWindowFocus() || idleCheck!=null || SystemClock.elapsedRealtime()<nextCheck) return
        val token=prefs.getString("token",null) ?: return
        val base=prefs.getString("server",BuildConfig.DEFAULT_SERVER) ?: return
        nextCheck=SystemClock.elapsedRealtime()+5000
        val req=Request.Builder().url("$base/api/me").header("Authorization","Bearer $token").build()
        val check=idleClient.newCall(req)
        idleCheck=check
        Thread {
            var expired=false
            val counts=runCatching {
                check.execute().use { response ->
                    expired=response.code==401
                    if(!response.isSuccessful) return@use ""
                    val data=JSONObject(response.body?.string().orEmpty())
                    if(data.has("teamOnline")) "송신자 ${data.optInt("active")} · 우리 팀 온라인 ${data.optInt("teamOnline")}" else ""
                }
            }.getOrDefault("")
            ui.post {
                if(idleCheck===check) {
                    idleCheck=null
                    if(prefs.getString("token",null)==token && !BridgeService.tx && !BridgeService.rx) {
                        if(expired) prefs.edit().remove("token").apply()
                        idleCounts=counts
                    }
                }
            }
        }.start()
    }
    private fun refreshStatus() {
        if(tx!=BridgeService.tx || rx!=BridgeService.rx) {
            tx=BridgeService.tx; rx=BridgeService.rx
            refreshButtons()
        }
        trend?.refresh()
        if(!tx && !rx) checkIdleLogin() else { idleCounts=""; nextCheck=0L }
        val healthy=tx && prefs.getBoolean("healthy",false)
        val connected=(tx || rx) && prefs.getBoolean("connected",false)
        val s=when {
            !tx && !rx -> "대기"
            !connected -> "연결 중"
            healthy -> "정상 송신 중"
            tx -> "점수 화면 인식 대기"
            else -> "연결됨"
        }
        val team=prefs.getInt("teamOnline",-1)
        status.text=when {
            !tx && !rx -> idleCounts.ifEmpty { s }
            !connected -> s
            else -> "$s\n송신자 ${prefs.getInt("active",0)} · 우리 팀 온라인 ${if(team>=0) team else "—"} · ${prefs.getLong("delay",0)} ms"
        }
        status.setTextColor(if(!tx && !rx) 0xffb4c6db.toInt() else if(healthy || (connected && !tx)) 0xff4ade80.toInt() else if(connected) 0xfffbbf24.toInt() else 0xfff87171.toInt())
    }
    override fun onDestroy() { idleCheck?.cancel(); idleCheck=null; ui.removeCallbacksAndMessages(null); super.onDestroy() }
}
