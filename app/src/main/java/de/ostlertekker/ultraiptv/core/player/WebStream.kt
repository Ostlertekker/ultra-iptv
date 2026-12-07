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
    /** Am Inhaltstyp erkannte Manifeste (Adresse ohne Endung): URL → "hls"/"dash". */
    val typeHints = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** "hls", "dash" oder null – auch für Adressen wie „…/master.m3u8/token“ oder „?format=mpd“. */
    fun manifestType(url: String): String? {
        typeHints[url]?.let { return it }
        val l = url.lowercase()
        return when {
            Regex("""\.m3u8|format=m3u8""").containsMatchIn(l) -> "hls"
            Regex("""\.mpd|format=mpd|manifest\(format=mpd""").containsMatchIn(l) -> "dash"
            else -> null
        }
    }

    val EXCLUDED = listOf("youtube.com", "googlevideo.com", "ytimg.com", "twitch.tv", "ttvnw.net", "jtvnw.net")

    /** Manifest-Hinweise irgendwo in der Adresse (z. B. „…/master.m3u8/…“, „?format=m3u8“, „manifest(format=mpd-…)“). */
    private val MANIFEST_ANYWHERE = Regex("""\.m3u8|\.mpd|format=m3u8|format=mpd|manifest\(format=""")

    /** Art des Abrufs: 2 = Manifest (HLS/DASH), 1 = MP4-Datei, 0 = kein Video. */
    fun kind(url: String, host: String): Int {
        if (EXCLUDED.any { host == it || host.endsWith(".$it") }) return 0
        val lower = url.lowercase()
        val path = lower.substringBefore('?').substringBefore('#')
        return when {
            MANIFEST.containsMatchIn(path) || MANIFEST_ANYWHERE.containsMatchIn(lower) -> 2
            PROGRESSIVE.containsMatchIn(path) -> 1
            else -> 0
        }
    }

    /** Sieht nach Video-Teilstück oder -Manifest aus (nur für die Anzeige in der Video-Info). */
    fun looksLikeMedia(url: String): Boolean {
        val p = url.lowercase().substringBefore('?')
        return MANIFEST_ANYWHERE.containsMatchIn(url.lowercase()) || Regex("""\.(ts|m4s|m4v|mp4|aac|cmfv|cmfa|m4a)$""").containsMatchIn(p)
    }
}
