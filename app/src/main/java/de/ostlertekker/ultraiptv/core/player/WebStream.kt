package de.ostlertekker.ultraiptv.core.player

/**
 * Ein im Browser erkannter, frei abrufbarer Videostream (HLS, DASH oder MP4), der im eigenen Player laufen soll.
 * Kopfzeilen (Referer, Origin, Cookie) übernimmt der Player, damit die Seite den Abruf wie aus dem Browser sieht.
 */
data class WebStream(val url: String, val title: String, val headers: Map<String, String>)

object WebStreams {
    const val PREFIX = "web:"
    /** Übergabe Browser → Player (nur ein Eintrag; der Player liest ihn beim Start). */
    @Volatile var pending: WebStream? = null

    private val MANIFEST = Regex("""\.(m3u8|mpd)$""")
    private val PROGRESSIVE = Regex("""\.(mp4|m4v)$""")
    /** Dienste, deren Videos nicht aus der Seite gelöst werden (Nutzungsbedingungen bzw. technische Sperren). */
    private val EXCLUDED = listOf("youtube.com", "googlevideo.com", "ytimg.com", "twitch.tv", "ttvnw.net", "jtvnw.net")

    /** Art des Abrufs: 2 = Manifest (HLS/DASH), 1 = MP4-Datei, 0 = kein Video. */
    fun kind(url: String, host: String): Int {
        if (EXCLUDED.any { host == it || host.endsWith(".$it") }) return 0
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            MANIFEST.containsMatchIn(path) -> 2
            PROGRESSIVE.containsMatchIn(path) -> 1
            else -> 0
        }
    }
}
