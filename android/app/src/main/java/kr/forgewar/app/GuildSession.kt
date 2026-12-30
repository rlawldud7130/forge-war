package kr.forgewar.app

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Everyone connects without a code. An officer code only upgrades the stored session. Call off the main thread. */
internal object GuildSession {
    class Refused(val code: Int, message: String) : IllegalStateException(message)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("forge", Context.MODE_PRIVATE)
    fun base(c: Context) = prefs(c).getString("server", null)?.trimEnd('/') ?: BuildConfig.DEFAULT_SERVER
    fun token(c: Context): String? = prefs(c).getString("token", null)
    fun commands(role: String?) = role == "officer" || role == "admin"

    private fun post(c: Context, path: String, body: JSONObject, token: String? = null): JSONObject {
        val request = Request.Builder().url(base(c) + path)
            .post(body.toString().toByteArray(Charsets.UTF_8).toRequestBody("application/json".toMediaType()))
        if (token != null) request.header("Authorization", "Bearer $token")
        GuildConnection.builder(c).callTimeout(10, TimeUnit.SECONDS).build().newCall(request.build()).execute().use { res ->
            val data = runCatching { JSONObject(res.body?.string().orEmpty()) }.getOrDefault(JSONObject())
            if (!res.isSuccessful) throw Refused(res.code, data.optString("detail").ifEmpty { "서버 응답 오류 (${res.code})" })
            return data
        }
    }

    private fun save(c: Context, data: JSONObject) {
        prefs(c).edit().putString("token", data.getString("token")).putString("role", data.getString("role")).apply()
    }

    /** A request in the current session. A session that ended is replaced once. */
    fun call(c: Context, path: String, body: JSONObject): JSONObject {
        val token = ensure(c)
        return try {
            post(c, path, body, token)
        } catch (e: Refused) {
            if (e.code != 401) throw e
            expire(c, token)
            post(c, path, body, ensure(c))
        }
    }

    /** The activity and the service may ask at the same time, but only one guest session is created. */
    @Synchronized
    fun ensure(c: Context): String {
        token(c)?.let { return it }
        save(c, post(c, "/api/guest", JSONObject()))
        return requireNotNull(token(c))
    }

    @Synchronized
    fun officer(c: Context, code: String) {
        val data = post(c, "/api/login", JSONObject().put("code", code))
        if (!commands(data.getString("role"))) {
            runCatching { post(c, "/api/logout", JSONObject(), data.getString("token")) }
            throw IllegalStateException("간부 코드가 아닙니다.")
        }
        val old = token(c)
        save(c, data)
        if (old != null) runCatching { post(c, "/api/logout", JSONObject(), old) }
    }

    /** Forget only the session that the server rejected, never one created since. Safe on the main thread. */
    fun expire(c: Context, rejected: String?) {
        if (rejected == null || token(c) == rejected) prefs(c).edit().remove("token").remove("role").apply()
    }

    @Synchronized
    fun leaveOfficer(c: Context) {
        val old = token(c)
        prefs(c).edit().remove("token").remove("role").apply()
        if (old != null) runCatching { post(c, "/api/logout", JSONObject(), old) }
        ensure(c)
    }
}
