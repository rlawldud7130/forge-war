package kr.forgewar.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException

@RunWith(AndroidJUnit4::class)
class GuildConnectionTest {
    @Test fun wifiOverrideIsOptInAndLimitedToGuild() {
        val address=InetAddress.getByAddress(byteArrayOf(192.toByte(),0,2,1))
        val resolver=object:Dns {
            override fun lookup(hostname:String) = listOf(address)
        }
        val host="jy7130.synology.me"
        assertEquals(listOf(address),GuildConnection.routes(host,false,resolver))
        assertEquals(listOf(address),GuildConnection.routes("other.example",true,resolver))
        val routes=GuildConnection.routes(host,true,resolver)
        assertEquals("192.168.55.131",routes.first().hostAddress)
        assertEquals(address,routes.last())
        val unavailable=object:Dns {
            override fun lookup(hostname:String):List<InetAddress> = throw UnknownHostException()
        }
        assertEquals(1,GuildConnection.routes(host,true,unavailable).size)
    }
}
