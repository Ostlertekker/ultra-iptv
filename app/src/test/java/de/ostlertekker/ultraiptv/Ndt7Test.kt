package de.ostlertekker.ultraiptv

import de.ostlertekker.ultraiptv.core.speedtest.Ndt7
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Speedtest über M-Lab (ndt7): Antworten auswerten + eine echte Messung gegen die öffentlichen M-Lab-Server. */
class Ndt7Test {
    @Test fun parsesLocateAnswer() {
        val t = Ndt7.parseLocate("""{"results":[{"machine":"mlab1-fra05.mlab-oti.measurement-lab.org","location":{"city":"Frankfurt","country":"DE"},
            "urls":{"wss:///ndt/v7/download":"wss://x/ndt/v7/download?access_token=a","wss:///ndt/v7/upload":"wss://x/ndt/v7/upload?access_token=b"}}]}""")
        assertEquals("wss://x/ndt/v7/download?access_token=a", t.down)
        assertEquals("wss://x/ndt/v7/upload?access_token=b", t.up)
        assertEquals("M-Lab · Frankfurt, DE", t.label)
    }

    @Test fun parsesServerMeasurement() {
        val m = Ndt7.tcpOf("""{"TCPInfo":{"MinRTT":12345,"RTTVar":2500,"BytesReceived":5000000,"ElapsedTime":2000000}}""")!!
        assertEquals(12.345, m.minRttMs!!, 1e-9); assertEquals(2.5, m.rttVarMs!!, 1e-9)
        assertEquals(5_000_000L, m.bytesReceived); assertEquals(2_000_000L, m.elapsedUs)
        assertNull(Ndt7.tcpOf("""{"AppInfo":{"NumBytes":1}}"""))
        assertNull(Ndt7.tcpOf("kein json"))
    }

    /** Echte Messung (Download + Upload). Ohne Internet im Testlauf wird der Test übersprungen, nicht bestanden gemeldet. */
    @Test fun liveMeasurement() = runBlocking {
        val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
        val ndt = Ndt7(http, "test")
        val target = runCatching { ndt.locate() }.onFailure { println("M-Lab nicht erreichbar: $it") }.getOrNull()
        assumeTrue("M-Lab Locate nicht erreichbar", target != null)
        var rtt: Double? = null
        val down = ndt.download(target!!.down, onLive = {}, onTcp = { r, _ -> if (r != null) rtt = r })
        val up = ndt.upload(target.up) {}
        println("M-Lab ${target.label}: Download ${"%.1f".format(down)} Mbit/s, Upload ${"%.1f".format(up)} Mbit/s, Ping $rtt ms")
        assertTrue("Download > 0", down > 0); assertTrue("Upload > 0", up > 0)
        assertTrue("Ping gemeldet", rtt != null && rtt!! > 0)
    }
}
