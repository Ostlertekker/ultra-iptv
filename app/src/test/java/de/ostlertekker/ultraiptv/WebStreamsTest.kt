package de.ostlertekker.ultraiptv

import de.ostlertekker.ultraiptv.core.player.WebStreams
import org.junit.Assert.assertEquals
import org.junit.Test

/** Browser → eigener Player: welche Abrufe als Videostream gelten. */
class WebStreamsTest {
    @Test fun manifestsAndFiles() {
        assertEquals(2, WebStreams.kind("https://zdfvod.akamaized.net/i/master.m3u8?x=1", "zdfvod.akamaized.net"))
        assertEquals(2, WebStreams.kind("https://cdn.example.org/a/manifest.mpd", "cdn.example.org"))
        assertEquals(1, WebStreams.kind("https://cdn.example.org/clip.mp4#t=3", "cdn.example.org"))
        assertEquals(0, WebStreams.kind("https://cdn.example.org/seg/0001.ts", "cdn.example.org"))
        assertEquals(0, WebStreams.kind("https://cdn.example.org/player.js", "cdn.example.org"))
        assertEquals(2, WebStreams.kind("https://cdn.example.org/v/master.m3u8/token/abc", "cdn.example.org"))
        assertEquals(2, WebStreams.kind("https://cdn.example.org/play?id=1&format=m3u8", "cdn.example.org"))
        assertEquals(2, WebStreams.kind("https://cdn.example.org/a.ism/manifest(format=mpd-time-cmaf)", "cdn.example.org"))
    }
    @Test fun excludedServices() {
        assertEquals(0, WebStreams.kind("https://usher.ttvnw.net/api/channel/hls/x.m3u8", "usher.ttvnw.net"))
        assertEquals(0, WebStreams.kind("https://rr1---sn.googlevideo.com/videoplayback/x.mp4", "rr1---sn.googlevideo.com"))
        assertEquals(0, WebStreams.kind("https://www.youtube.com/a.m3u8", "www.youtube.com"))
    }

    @org.junit.Test fun manifestTypeErkennung() {
        org.junit.Assert.assertEquals("hls", WebStreams.manifestType("https://a.akamaized.net/x/master.m3u8/t=1"))
        org.junit.Assert.assertEquals("dash", WebStreams.manifestType("https://c.net/v.ism/manifest(format=mpd-time-csf)"))
        org.junit.Assert.assertNull(WebStreams.manifestType("https://c.net/video/abc"))
        WebStreams.typeHints["https://c.net/video/abc"] = "hls"
        org.junit.Assert.assertEquals("hls", WebStreams.manifestType("https://c.net/video/abc"))
    }
}
