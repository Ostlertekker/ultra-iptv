package de.ostlertekker.ultraiptv

import de.ostlertekker.ultraiptv.core.network.M3uParser
import de.ostlertekker.ultraiptv.core.network.SafeLog
import de.ostlertekker.ultraiptv.core.network.XmltvParser
import de.ostlertekker.ultraiptv.core.network.XtreamUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regressionstests zu den im Audit behobenen Fehlern. */
class AuditRegressionTest {
    @Test fun xmltvOffsetWithColon() {
        // "+05:30" muss wie "+0530" behandelt werden (vorher gingen die Minuten verloren)
        assertEquals(XmltvParser.parseXmltvTime("20260101120000 +0530"), XmltvParser.parseXmltvTime("20260101120000 +05:30"))
        assertEquals(XmltvParser.parseXmltvTime("20260101120000 -0100"), XmltvParser.parseXmltvTime("20260101120000 -01:00"))
    }

    @Test fun xtreamServerFromFullApiLink() {
        assertEquals("http://host.example:8080", XtreamUrls.normalizeServer("http://host.example:8080/player_api.php?username=a&password=b"))
        assertEquals("http://host.example", XtreamUrls.normalizeServer("host.example/get.php?username=a&password=b&type=m3u"))
        assertEquals("https://h.example", XtreamUrls.normalizeServer("https://h.example/"))
    }

    @Test fun safeLogRedactsTokensAndTimeshift() {
        val s = SafeLog.redact("GET http://jf/Videos/1/stream?api_key=SECRET123&PlaySessionId=abc http://s/timeshift/user1/pw1/60/2026-01-01:12-00/5.ts Authorization: MediaBrowser Token=xyz X-Emby-Token: t0k")
        assertFalse(s, s.contains("SECRET123"))
        assertFalse(s, s.contains("user1") || s.contains("pw1"))
        assertFalse(s, s.contains("t0k"))
        assertTrue(s.contains("api_key=***"))
    }

    @Test fun fallbackGroupIsLanguageIndependent() {
        val r = M3uParser.parse(sequenceOf("#EXTM3U", "#EXTINF:-1,Sender", "http://x/1.ts"))
        assertEquals("Allgemein", r.entries.single().group)
    }
}
