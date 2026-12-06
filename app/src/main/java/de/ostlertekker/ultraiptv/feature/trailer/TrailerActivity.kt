package de.ostlertekker.ultraiptv.feature.trailer

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import dagger.hilt.android.AndroidEntryPoint
import de.ostlertekker.ultraiptv.core.i18n.tr
import de.ostlertekker.ultraiptv.core.player.PlayerEngine
import javax.inject.Inject

/**
 * Trailer über den offiziellen eingebetteten YouTube-Player (IFrame-Player-API), im eigenen Vollbild der App.
 *
 * Regeln der YouTube-API-Dienste (Required Minimum Functionality) werden eingehalten:
 * - die App weist sich per Referer aus (https://<App-ID>, gesetzt über die baseUrl der lokalen Seite),
 * - der Player ist bildschirmfüllend (weit über 200 × 200 px), nichts liegt über dem Player oder seinen Bedienelementen,
 * - Autoplay erst, wenn der Player vollständig sichtbar ist; nur ein Player gleichzeitig,
 * - keine Werbeblockade und keine Veränderung des Players – Steuerung nur über die dokumentierte Player-API.
 * Abgespielt wird nur eine bekannte Video-ID (vom Anbieter bzw. aus den Jellyfin-Metadaten); eine Suche gibt es nicht.
 */
@AndroidEntryPoint
class TrailerActivity : ComponentActivity() {
    @Inject lateinit var engine: PlayerEngine
    private lateinit var web: WebView
    private lateinit var root: FrameLayout

    companion object {
        private const val EXTRA_ID = "video_id"

        /** Öffnet den Trailer, wenn aus [source] (Video-ID oder YouTube-Link) eine gültige ID gelesen werden kann. */
        fun open(context: Context, source: String?): Boolean {
            val id = YouTubeId.parse(source) ?: return false
            context.startActivity(Intent(context, TrailerActivity::class.java).putExtra(EXTRA_ID, id))
            return true
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = YouTubeId.parse(intent.getStringExtra(EXTRA_ID)) ?: return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Laufendes IPTV anhalten – sonst spielen zwei Quellen gleichzeitig
        runCatching { engine.setMini(null); engine.stop() }

        web = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = object : WebViewClient() {
                // Alles bleibt in der App: die Seite selbst wird nie verlassen (der Player im iframe lädt normal)
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame
            }
            webChromeClient = WebChromeClient()
            addJavascriptInterface(Bridge(), "UltraTrailer")
        }
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        // baseUrl = Referer: https://<App-ID> (Vorgabe von YouTube für WebView-Apps)
        web.loadDataWithBaseURL("https://$packageName/", page(id), "text/html", "utf-8", null)
        web.requestFocus()
    }

    /** Fehler des Players (z. B. Einbetten vom Rechteinhaber gesperrt): Player schließen und Hinweis anzeigen. */
    private inner class Bridge {
        @JavascriptInterface fun error(code: Int) = runOnUiThread {
            val msg = when (code) {
                101, 150, 153 -> tr("Der Rechteinhaber erlaubt das Abspielen dieses Trailers außerhalb von YouTube nicht.")
                100 -> tr("Dieser Trailer ist nicht mehr verfügbar.")
                else -> tr("Der Trailer konnte nicht abgespielt werden.")
            }
            root.removeAllViews()
            web.destroy()
            root.addView(TextView(this@TrailerActivity).apply {
                text = msg + "\n\n" + tr("Zurück: schließen")
                setTextColor(Color.WHITE); textSize = 20f; gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        @JavascriptInterface fun ended() = runOnUiThread { finish() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || !::web.isInitialized || web.parent == null) return super.dispatchKeyEvent(event)
        val js = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "toggle()"
            KeyEvent.KEYCODE_MEDIA_PLAY -> "p&&p.playVideo()"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "p&&p.pauseVideo()"
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> "seek(-10)"
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "seek(10)"
            else -> null
        } ?: return super.dispatchKeyEvent(event)
        web.evaluateJavascript(js, null)
        return true
    }

    override fun onPause() {
        super.onPause()
        if (::web.isInitialized && web.parent != null) web.evaluateJavascript("p&&p.pauseVideo&&p.pauseVideo()", null)
    }

    override fun onDestroy() {
        if (::web.isInitialized) runCatching { web.destroy() }
        super.onDestroy()
    }

    private fun page(id: String) = """
<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{width:100%;height:100%}</style></head>
<body><div id="p"></div>
<script>
var p=null;
function onYouTubeIframeAPIReady(){
  p=new YT.Player('p',{width:'100%',height:'100%',videoId:'$id',
    playerVars:{autoplay:1,playsinline:1,rel:0,origin:'https://$packageName'},
    events:{
      onReady:function(e){e.target.playVideo();},
      onError:function(e){UltraTrailer.error(e.data);},
      onStateChange:function(e){if(e.data===0)UltraTrailer.ended();}
    }});
}
function toggle(){if(!p||!p.getPlayerState)return;if(p.getPlayerState()===1)p.pauseVideo();else p.playVideo();}
function seek(s){if(!p||!p.getCurrentTime)return;p.seekTo(Math.max(0,p.getCurrentTime()+s),true);}
</script>
<script src="https://www.youtube.com/iframe_api"></script>
</body></html>
""".trimIndent()
}

/** Liest eine YouTube-Video-ID aus einer reinen ID oder einem YouTube-Link. */
object YouTubeId {
    private val ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val IN_URL = Regex("""(?:youtube(?:-nocookie)?\.com/(?:watch\?(?:.*&)?v=|embed/|shorts/|v/|live/)|youtu\.be/)([A-Za-z0-9_-]{11})""")
    fun parse(s: String?): String? {
        val t = s?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (ID.matches(t)) return t
        return IN_URL.find(t)?.groupValues?.get(1)
    }
}
