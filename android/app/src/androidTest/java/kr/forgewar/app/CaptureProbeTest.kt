package kr.forgewar.app

import android.graphics.BitmapFactory
import android.os.Bundle
import android.net.LocalServerSocket
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Optional local emulator check. Frames enter through a temporary pipe and stay in memory. */
@RunWith(AndroidJUnit4::class)
class CaptureProbeTest {
    @Test(timeout=60000) fun inspectProvidedFrames() {
        val id=InstrumentationRegistry.getArguments().getString("forgePipe").orEmpty()
        assumeTrue(id.matches(Regex("[a-f0-9]{16}")))
        val test=InstrumentationRegistry.getInstrumentation()
        val frames=LocalServerSocket("fw-$id").use { server ->
            server.accept().use { peer ->
                peer.soTimeout=10000
                peer.outputStream.write(id.toByteArray())
                peer.outputStream.flush()
                val stream=DataInputStream(peer.inputStream)
                List(3) {
                    val size=stream.readInt()
                    require(size in 1..10000000)
                    val bytes=ByteArray(size)
                    stream.readFully(bytes)
                    requireNotNull(BitmapFactory.decodeByteArray(bytes,0,size))
                }
            }
        }
        fun report(value:String) = test.sendStatus(2,Bundle().apply { putString("probe",value) })
        val recognizer=ScoreRecognizer(JSONObject())
        val started=android.os.SystemClock.elapsedRealtime()
        recognizer.process(frames[0])
        val initial=android.os.SystemClock.elapsedRealtime()-started
        val result=recognizer.process(frames[0])
        report("score=${result?.left}/${result?.right} initial=${initial}ms repeat=${result?.processingMs}ms")
        assertEquals(46353673L,result?.left)
        assertEquals(50165517L,result?.right)
        assertTrue(result?.screenDetected==true)
        for (index in 1..2) {
            repeat(3) { recognizer.process(frames[index]) }
            val score=recognizer.process(frames[index])
            report("overlay=$index left=${score?.left} right=${score?.right} confidence=${score?.confidence}")
            assertEquals(if(index==1) 59047496L else 59047884L, score?.left)
            assertEquals(59189956L, score?.right)
            RosterScanner.create().use { scanner ->
                scanner.start("yomp'd [YOMP]","[KRE] ELITE KOR")
                repeat(3) {
                    val latch=CountDownLatch(1)
                    scanner.process(frames[index]) { latch.countDown() }
                    assertTrue(latch.await(20,TimeUnit.SECONDS))
                    test.waitForIdleSync()
                }
                val p=scanner.progress()
                report("screen=$index state=${p.state} members=${p.seen}/${p.total} online=${p.online} elapsed=${p.processingMs}ms")
                assertEquals(50,p.total)
                assertEquals(6,p.seen)
                assertEquals(1,p.online)
                assertNotEquals(RosterScanner.State.COMPLETE,p.state)
            }
        }
        frames.forEach { it.recycle() }
    }
}
