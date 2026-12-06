package de.ostlertekker.ultraiptv

import de.ostlertekker.ultraiptv.feature.trailer.YouTubeId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Trailer-Quelle: Video-ID aus reiner ID oder YouTube-Link lesen, alles andere ablehnen. */
class YouTubeIdTest {
    @Test fun parsesIdsAndLinks() {
        assertEquals("dQw4w9WgXcQ", YouTubeId.parse("dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeId.parse(" https://www.youtube.com/watch?v=dQw4w9WgXcQ "))
        assertEquals("dQw4w9WgXcQ", YouTubeId.parse("https://www.youtube.com/watch?feature=share&v=dQw4w9WgXcQ&t=10"))
        assertEquals("dQw4w9WgXcQ", YouTubeId.parse("https://youtu.be/dQw4w9WgXcQ?si=abc"))
        assertEquals("dQw4w9WgXcQ", YouTubeId.parse("https://www.youtube.com/embed/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeId.parse("http://youtube.com/v/dQw4w9WgXcQ"))
    }
    @Test fun rejectsEverythingElse() {
        assertNull(YouTubeId.parse(null))
        assertNull(YouTubeId.parse(""))
        assertNull(YouTubeId.parse("kein Trailer"))
        assertNull(YouTubeId.parse("https://vimeo.com/123456789"))
        assertNull(YouTubeId.parse("abc"))
        assertNull(YouTubeId.parse("dQw4w9WgXcQ<script>"))
    }
}
