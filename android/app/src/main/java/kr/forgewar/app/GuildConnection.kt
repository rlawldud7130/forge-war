package kr.forgewar.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** The optional home route changes only DNS. Keep the HTTPS URL, TLS hostname and certificate checks. */
internal object GuildConnection {
    private const val host = "jy7130.synology.me"
    const val homeKey = "preferHomeWifi"

    internal fun routes(name: String, homeWifi: Boolean, resolver: Dns = Dns.SYSTEM): List<InetAddress> {
        if (!homeWifi || !name.equals(host, ignoreCase = true)) return resolver.lookup(name)
        val local = InetAddress.getByAddress(host, byteArrayOf(192.toByte(),168.toByte(),55,131.toByte()))
        val public = try { resolver.lookup(name) } catch (_: UnknownHostException) { emptyList() }
        return (listOf(local) + public).distinct()
    }

    fun builder(context: Context): OkHttpClient.Builder {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("forge", Context.MODE_PRIVATE)
        return OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val home = prefs.getBoolean(homeKey, false) &&
                        prefs.getString("server", BuildConfig.DEFAULT_SERVER) == "https://$host:8444" &&
                        runCatching {
                            val cm = app.getSystemService(ConnectivityManager::class.java)
                            cm.getNetworkCapabilities(cm.activeNetwork)
                                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                        }.getOrDefault(false)
                    return routes(hostname, home)
                }
            })
    }
}
