package de.ostlertekker.ultraiptv.feature.web

import de.ostlertekker.ultraiptv.core.i18n.tr
import de.ostlertekker.ultraiptv.core.i18n.trf

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import de.ostlertekker.ultraiptv.feature.web.adblock.FilterEngine.Type as AdType
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import dagger.hilt.android.AndroidEntryPoint
import de.ostlertekker.ultraiptv.core.player.PlayerEngine
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import de.ostlertekker.ultraiptv.openPlayer

/**
 * Eingebauter Webbrowser für die Fernbedienung: Mauszeiger per Pfeiltasten (OK = Klick, am Rand wird gescrollt),
 * Adressleiste mit Suche, Startseite mit Lesezeichen und Verlauf, Vollbild-Videos, Zoom und abschaltbarer Werbeblocker.
 * Alles bleibt in der App; Downloads und App-Links sind gesperrt.
 */
@AndroidEntryPoint
class BrowserActivity : ComponentActivity() {
    @Inject lateinit var engine: PlayerEngine
    @Inject lateinit var adblocker: de.ostlertekker.ultraiptv.feature.web.adblock.AdblockManager
    @Inject lateinit var settingsRepo: de.ostlertekker.ultraiptv.core.data.SettingsRepository
    /** Bildwiederholrate an Videos anpassen (wie im Player): Einstellung, ursprünglicher Modus, zuletzt gemeldete Video-Bildrate. */
    @Volatile private var matchFps = true
    private var originalModeId = 0
    private var videoFps = 0f
    /** Ein Video füllt mindestens 80 % der Seite (Seiten-eigenes „Vollbild“ ohne echtes Vollbild). */
    private var bigVideo = false
    /** Video-Info (Menü-Taste): Auflösung, Bildrate, verworfene Bilder, Anzeigemodus. */
    private var infoView: TextView? = null
    private var lastStats: JSONObject? = null
    /** Host und Ausnahmen der gerade angezeigten Seite (für Drittanbieter-Erkennung und Seiten-Ausnahmen). */
    @Volatile private var pageHost: String? = null
    @Volatile private var pageFlags: de.ostlertekker.ultraiptv.feature.web.adblock.FilterEngine.PageFlags? = null
    @Volatile private var adOn = true
    private var docStartHandler: androidx.webkit.ScriptHandler? = null

    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, BrowserActivity::class.java))
        private const val START = "https://ultra.start/"
        private const val SEARCH = "https://duckduckgo.com/?q="
        /**
         * Misst die Bildrate laufender Videos über requestVideoFrameCallback (Abstand der Medienzeit zwischen Bildern, Median)
         * und meldet sie auf eine Standardrate gerundet; 0, wenn kein Video mehr läuft.
         */
        private val FPS_SCRIPT = """
(function(){ if (window.__ultraFps) return; window.__ultraFps = 1;
  // Kopierschutz (EME/DRM) erkennen: solche Videos werden nicht an den eigenen Player übergeben
  // Nur eine echte Lizenzanfrage zählt – viele Player fragen EME bloß ab, ohne geschützte Inhalte zu spielen
  try{ if(window.MediaKeySession&&MediaKeySession.prototype.generateRequest){ var gr=MediaKeySession.prototype.generateRequest;
    MediaKeySession.prototype.generateRequest=function(){ try{UltraFps.drm();}catch(e){} return gr.apply(this,arguments); }; } }catch(e){}
  // Rückfallebene zur Netzwerkerkennung: geladene Manifeste und direkte Videodateien aus der Ressourcenliste der Seite melden
  var sentSrc={};
  function streamOut(u){ if(!u||sentSrc[u]||!/^https?:/i.test(u)) return; var p=u.split('?')[0].split('#')[0].toLowerCase();
    if(/\.(m3u8|mpd|mp4|m4v|ts|m4s)$/.test(p)||/\.m3u8|\.mpd|format=m3u8|format=mpd|manifest\(format=/i.test(u)){ sentSrc[u]=1; try{UltraFps.stream(u);}catch(e){} } }
  // fetch/XHR der Seite: Manifeste auch ohne Dateiendung am Inhaltstyp erkennen (application/vnd.apple.mpegurl, dash+xml)
  function ctOut(u,ct){ try{ if(!u||sentSrc[u]) return; ct=(ct||'').toLowerCase(); streamOut(u);
    if(!sentSrc[u]&&/mpegurl|dash\+xml/.test(ct)){ sentSrc[u]=1; UltraFps.stream2(u,ct); } }catch(e){} }
  try{ if(window.fetch){ var of=window.fetch; window.fetch=function(i,o){ var u; try{ u=new URL(typeof i==='string'?i:(i&&i.url)||String(i), location.href).href; }catch(e){}
    var pr=of.apply(this,arguments); try{ pr.then(function(r){ ctOut(r&&r.url||u, r&&r.headers&&r.headers.get('content-type')); },function(){}); }catch(e){} return pr; }; } }catch(e){}
  try{ var xo=XMLHttpRequest.prototype.open; XMLHttpRequest.prototype.open=function(m,u){ try{ var x=this, a=new URL(u, location.href).href;
    x.addEventListener('readystatechange',function(){ if(x.readyState===2){ try{ ctOut(x.responseURL||a, x.getResponseHeader('content-type')); }catch(e){} } }); }catch(e){}
    return xo.apply(this,arguments); }; }catch(e){}
  // Ressourcenliste ist standardmäßig auf 250 Einträge begrenzt – auf großen Seiten kommt das Video sonst nie an
  try{ performance.setResourceTimingBufferSize(20000); }catch(e){}
  try{ new PerformanceObserver(function(l){ l.getEntries().forEach(function(e){ streamOut(e.name); }); }).observe({type:'resource', buffered:true}); }catch(e){}
  setInterval(function(){ try{ var es=performance.getEntriesByType('resource'); for(var i=0;i<es.length;i++) streamOut(es[i].name);
    var vs=document.querySelectorAll('video'); for(var j=0;j<vs.length;j++) streamOut(vs[j].currentSrc); }catch(e){} }, 2500);
  var RATES=[23.976,24,25,29.97,30,48,50,59.94,60], last=-1, watching=new WeakSet();
  function snap(f){ var b=0,d=1e9; for(var i=0;i<RATES.length;i++){var x=Math.abs(RATES[i]-f)/RATES[i]; if(x<d){d=x;b=RATES[i];}} return d<0.03?b:0; }
  function send(f){ if(f!==last){ last=f; try{ UltraFps.report(f); }catch(e){} } }
  function watch(v){ if(watching.has(v)||!v.requestVideoFrameCallback) return; watching.add(v);
    var prev=null, d=[];
    function cb(now, m){ if(prev!==null){ var dt=m.mediaTime-prev; if(dt>0.005&&dt<0.2) d.push(dt); }
      prev=m.mediaTime;
      if(d.length>=40){ var s=d.slice().sort(function(a,b){return a-b;}); var f=snap(1/s[Math.floor(s.length/2)]); if(f) send(f); d=[]; }
      if(!v.paused&&!v.ended) v.requestVideoFrameCallback(cb); else { prev=null; d=[]; watching.delete(v); }
    }
    v.requestVideoFrameCallback(cb);
  }
  document.addEventListener('playing', function(e){ if(e.target&&e.target.tagName==='VIDEO') watch(e.target); }, true);
  function idle(){ var vs=document.querySelectorAll('video'), any=false; for(var i=0;i<vs.length;i++){ if(!vs[i].paused&&!vs[i].ended) any=true; } if(!any) send(0); }
  document.addEventListener('pause', function(){ setTimeout(idle, 4000); }, true);
  document.addEventListener('ended', function(){ setTimeout(idle, 1000); }, true);
  // Alle 2 s: Kennzahlen des größten laufenden Videos (für „großes Video“ und die Video-Info per Menü-Taste)
  setInterval(function(){
    var vs=document.querySelectorAll('video'), best=null, ba=0;
    for(var i=0;i<vs.length;i++){ var v=vs[i]; if(v.paused||v.ended) continue; var r=v.getBoundingClientRect(), a=Math.max(0,r.width)*Math.max(0,r.height); if(a>ba){ba=a;best=v;} }
    if(!best) return;
    var q=best.getVideoPlaybackQuality?best.getVideoPlaybackQuality():null, vp=Math.max(1,innerWidth*innerHeight);
    try{ UltraFps.stats(JSON.stringify({w:best.videoWidth,h:best.videoHeight,big:ba/vp>=0.8,fps:last,
      dropped:q?q.droppedVideoFrames:-1,total:q?q.totalVideoFrames:-1,dpr:devicePixelRatio||1})); }catch(e){}
  }, 2000);
})();
""".trimIndent()
        /** Dateiendungen von Video-/Audio-Teilstücken (HLS/DASH), die nicht gefiltert werden. */
        private val MEDIA_SEGMENTS = setOf("ts", "m4s", "m4a", "m4v", "aac", "mp4", "cmfv", "cmfa", "webm", "mp3")
        private val DEFAULTS = listOf(
            tr("ARD Mediathek") to "https://www.ardmediathek.de/",
            "ZDF" to "https://www.zdf.de/",
            "Arte" to "https://www.arte.tv/de/",
            "Tagesschau" to "https://www.tagesschau.de/",
            "Wikipedia" to "https://de.wikipedia.org/",
            "Twitch" to "https://www.twitch.tv/",
            "SoundCloud" to "https://soundcloud.com/",
        )
    }

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var bar: LinearLayout
    private lateinit var url: EditText
    private lateinit var star: TextView
    private lateinit var adBtn: TextView
    /** „Im ULTRA-Player“: erscheint, sobald die Seite einen frei abrufbaren Videostream lädt. */
    private lateinit var playerBtn: TextView
    /** Erkannter Stream der aktuellen Seite (Manifest bevorzugt) und ob die Seite Kopierschutz (DRM) nutzt. */
    @Volatile private var streamUrl: String? = null
    @Volatile private var streamKind = 0
    @Volatile private var pageDrm = false
    private var streamHinted = false
    private lateinit var cursor: CursorView
    private var fullView: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null
    private var backDownAt = 0L
    private val prefs by lazy { getSharedPreferences("browser", MODE_PRIVATE) }
    private val dp get() = resources.displayMetrics.density

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Laufendes IPTV anhalten – sonst spielen zwei Quellen gleichzeitig
        runCatching { engine.setMini(null); engine.stop() }

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bar = buildBar()
        web = buildWeb()
        column.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (52 * dp).toInt()))
        column.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Zeiger als kleine Ansicht, die nur verschoben wird: eine bildschirmfüllende Ebene über dem Webinhalt
        // zwingt das System, jedes Videobild zusätzlich zusammenzusetzen (Ruckeln bei Videos)
        cursor = CursorView(this)
        root.addView(cursor, FrameLayout.LayoutParams(cursor.sizePx, cursor.sizePx))
        setContentView(root)
        root.post { cursor.x0 = root.width / 2f; cursor.y0 = root.height / 2f; cursor.invalidate() }

        // Werbeblocker: Filterlisten laden/aktualisieren (einmal pro App-Lauf) und die Seitenskripte aktuell halten
        adOn = adblock()
        adblocker.start()
        runCatching {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT))
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(web, de.ostlertekker.ultraiptv.feature.web.adblock.AdblockScripts.ANTI_ADBLOCK, setOf("*"))
        }
        lifecycleScope.launch { adblocker.engine.collect { e -> registerGenericCss(e) } }
        // Bildrate laufender Videos messen (z. B. 50 fps bei ZDF/ARD) und im Vollbild den passenden Anzeigemodus wählen –
        // 50-fps-Video auf einem 60-Hz-Bild ruckelt sonst gleichmäßig („Mikroruckler“)
        originalModeId = window.attributes.preferredDisplayModeId
        lifecycleScope.launch { matchFps = runCatching { settingsRepo.current().matchFrameRate }.getOrDefault(true) }
        web.addJavascriptInterface(FpsBridge(), "UltraFps")
        // Manche Seiten laden Videos über einen Service Worker – auch diese Abrufe auf Videostreams prüfen
        runCatching {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.SERVICE_WORKER_BASIC_USAGE) &&
                androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST))
                androidx.webkit.ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(object : androidx.webkit.ServiceWorkerClientCompat() {
                    override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                        runCatching { offerStream(request.url) }
                        return null
                    }
                })
        }
        runCatching {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT))
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(web, FPS_SCRIPT, setOf("*"))
        }
        if (savedInstanceState != null) web.restoreState(savedInstanceState) else showStart()
        Toast.makeText(this, tr("Pfeiltasten: Zeiger · OK: Klick · Zurück lang: ULTRA IPTV"), Toast.LENGTH_LONG).show()
    }

    // ------------------------------------------------------------------ Aufbau

    private fun pill(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text; setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER
        setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
        background = GradientDrawable().apply { cornerRadius = 50 * dp; setStroke((1 * dp).toInt(), Color.argb(140, 255, 255, 255)) }
        setOnClickListener { onClick() }
    }

    private fun buildBar(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Color.rgb(14, 16, 19))
        setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
        fun add(v: View, weight: Float = 0f) = addView(v, LinearLayout.LayoutParams(if (weight > 0) 0 else ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.MATCH_PARENT, weight).apply { marginEnd = (8 * dp).toInt() })
        add(pill("←") { if (web.canGoBack()) web.goBack() })
        add(pill("→") { if (web.canGoForward()) web.goForward() })
        add(pill("⟳") { web.reload() })
        add(pill("⌂") { showStart() })
        url = EditText(this@BrowserActivity).apply {
            setSingleLine(); textSize = 15f; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            hint = tr("Adresse oder Suchbegriff")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding((16 * dp).toInt(), 0, (16 * dp).toInt(), 0)
            background = GradientDrawable().apply { cornerRadius = 50 * dp; setColor(Color.argb(40, 255, 255, 255)) }
            setOnEditorActionListener { _, _, _ -> go(text.toString()); true }
            setOnFocusChangeListener { _, has -> if (has) { selectAll(); showKeyboard(this) } }
        }
        add(url, 1f)
        star = pill("☆") { toggleBookmark() }; add(star)
        playerBtn = pill(tr("▶ Im ULTRA-Player")) { openInPlayer() }.apply {
            visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = 50 * dp; setColor(Color.rgb(41, 121, 255)) }
        }
        add(playerBtn)
        add(pill("A−") { zoom(-10) })
        add(pill("A+") { zoom(10) })
        adBtn = pill("") {
            prefs.edit().putBoolean("adblock", !adblock()).apply(); adOn = adblock(); updateAdBtn()
            registerGenericCss(adblocker.engine.value)
            Toast.makeText(this@BrowserActivity, if (adOn) trf("Werbeblocker an · {0}", adblocker.status) else tr("Werbeblocker aus"), Toast.LENGTH_SHORT).show()
            web.reload()
        }
        add(adBtn)
        updateAdBtn()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWeb(): WebView = WebView(this).apply {
        setBackgroundColor(Color.BLACK)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.textZoom = prefs.getInt("zoom", 100)
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        // Leistung: kein Vorab-Zeichnen unsichtbarer Bereiche (bremst Videos auf schwächeren Geräten), Renderer mit hoher Priorität
        settings.offscreenPreRaster = false
        if (android.os.Build.VERSION.SDK_INT >= 26) setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
        // Desktop-ähnliche Ansicht wie auf großen Bildschirmen (viele Seiten zeigen sonst die Handy-Version)
        settings.userAgentString = settings.userAgentString.replace("; wv", "").replace("Mobile ", "")
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        setDownloadListener { _, _, _, _, _ -> Toast.makeText(this@BrowserActivity, tr("Downloads sind im Browser deaktiviert"), Toast.LENGTH_SHORT).show() }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.scheme == "ultra") { handleUltra(u); return true }
                if (u.host?.endsWith("accounts.google.com") == true) {
                    Toast.makeText(this@BrowserActivity, tr("Google erlaubt die Anmeldung nicht in eingebetteten Browsern"), Toast.LENGTH_LONG).show(); return true
                }
                if (u.scheme != "http" && u.scheme != "https") return true   // keine App-Links (intent:// usw.)
                // Werbe-Weiterleitungen und Schadseiten gar nicht erst laden
                if (request.isForMainFrame && blockNavigation(u.toString(), request.isRedirect, request.hasGesture())) return true
                return false
            }
            override fun onPageStarted(view: WebView, u: String?, favicon: android.graphics.Bitmap?) {
                streamUrl = null; streamKind = 0; pageDrm = false; streamHinted = false; lastMediaHint = null; reqSeen = 0; updatePlayerButtons()
                showUrl(u)
                val host = runCatching { android.net.Uri.parse(u).host?.lowercase() }.getOrNull()
                pageHost = host
                pageFlags = if (host != null && u != null) runCatching { adblocker.engine.value?.pageFlags(u, host) }.getOrNull() else null
            }
            override fun onPageCommitVisible(view: WebView, u: String?) { injectCosmetics(view) }
            override fun onPageFinished(view: WebView, u: String?) {
                injectCosmetics(view)
                showUrl(u); CookieManager.getInstance().flush()
                if (u != null && !u.startsWith(START) && u.startsWith("http")) addHistory(view.title ?: u, u)
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                runCatching { detectStream(request) }
                return runCatching { interceptAd(request) }.getOrNull()   // ein Fehler im Filter darf nie die Seite blockieren
            }
        }
        // Pop-ups/Pop-unders: nur nach echtem Klick, und nie zu Werbe-/Schadseiten; erlaubte Fenster öffnen im selben Browser
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = false
        webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message): Boolean {
                if (!isUserGesture && adOn) { toastOnce(tr("Pop-up blockiert")); return false }
                val catcher = WebView(this@BrowserActivity)
                catcher.webViewClient = object : WebViewClient() {
                    private var done = false
                    private fun take(v: WebView, target: String?) {
                        if (done || target == null || target == "about:blank") return
                        done = true; v.stopLoading(); v.post { runCatching { v.destroy() } }
                        if (adOn && runCatching { adblocker.engine.value?.let { e ->
                                val h = android.net.Uri.parse(target).host?.lowercase() ?: ""
                                e.shouldBlock(target, h, de.ostlertekker.ultraiptv.feature.web.adblock.FilterEngine.Type.POPUP, pageHost) ||
                                    e.shouldBlock(target, h, de.ostlertekker.ultraiptv.feature.web.adblock.FilterEngine.Type.OTHER, pageHost)
                            } ?: BrowserAdBlock.isAd(android.net.Uri.parse(target)) }.getOrDefault(false)) toastOnce(tr("Werbe-Pop-up blockiert"))
                        else web.loadUrl(target)
                    }
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean { take(v, r.url.toString()); return true }
                    override fun onPageStarted(v: WebView, u: String?, f: android.graphics.Bitmap?) { take(v, u) }
                }
                (resultMsg.obj as? WebView.WebViewTransport)?.webView = catcher
                resultMsg.sendToTarget()
                return true
            }
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                fullView?.let { onHideCustomView() }
                fullView = view; fullCallback = callback
                root.addView(view, root.indexOfChild(cursor), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                bar.visibility = View.GONE
                cursor.visibility = View.GONE   // erscheint wieder bei der nächsten Pfeiltaste
                applyVideoFps(videoFps)
                updatePlayerButtons()
            }
            override fun onHideCustomView() {
                applyVideoFps(0f)
                fullView?.let { root.removeView(it) }
                fullView = null; fullCallback?.onCustomViewHidden(); fullCallback = null
                bar.visibility = View.VISIBLE
                updatePlayerButtons()
            }
            override fun onReceivedTitle(view: WebView, title: String?) {}
        }
    }

    // ------------------------------------------------------------------ Seiten

    private fun go(input: String) {
        val t = input.trim()
        if (t.isEmpty()) return
        val target = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            !t.contains(' ') && t.contains('.') -> "https://$t"
            else -> SEARCH + android.net.Uri.encode(t)
        }
        hideKeyboard(); url.clearFocus(); web.requestFocus()
        web.loadUrl(target)
    }

    private fun showUrl(u: String?) {
        if (url.hasFocus()) return
        url.setText(if (u == null || u.startsWith(START)) "" else u)
        star.text = if (u != null && bookmarks().any { it.second == u }) "★" else "☆"
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun showStart() {
        val tiles = bookmarks().joinToString("") { (title, u) ->
            // Symbol direkt von der jeweiligen Seite (kein fremder Symbol-Dienst): erst /favicon.ico, sonst /apple-touch-icon.png
            val origin = runCatching { android.net.Uri.parse(u).let { x -> if (x.host.isNullOrBlank()) "" else "${x.scheme ?: "https"}://${x.host}" } }.getOrDefault("")
            """<div class="t"><a href="${esc(u)}"><img src="${esc(origin)}/favicon.ico" onerror="if(!this.dataset.f){this.dataset.f=1;this.src='${esc(origin)}/apple-touch-icon.png'}else{this.style.display='none'}">
               <span>${esc(title)}</span></a><a class="x" href="ultra://remove?u=${android.net.Uri.encode(u)}">✕</a></div>"""
        }
        val hist = history().take(8).joinToString("") { (title, u) -> """<a class="h" href="${esc(u)}">${esc(title)}</a>""" }
        val html = """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"><style>
            body{background:#000;color:#fff;font-family:sans-serif;margin:0;padding:48px 64px}
            h1{font-size:30px;margin:0 0 24px} h2{font-size:18px;color:#aaa;margin:36px 0 12px}
            form{display:flex;gap:12px;margin-bottom:24px} input{flex:1;font-size:22px;padding:14px 22px;border-radius:40px;border:1px solid #666;background:#111;color:#fff}
            button{font-size:20px;padding:0 28px;border-radius:40px;border:1px solid #fff;background:transparent;color:#fff}
            .g{display:flex;flex-wrap:wrap;gap:18px} .t{position:relative}
            .t a:first-child{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:10px;width:180px;height:110px;border:1px solid #444;border-radius:16px;color:#fff;text-decoration:none;font-size:17px}
            .t img{width:32px;height:32px} .x{position:absolute;top:4px;right:10px;color:#777;text-decoration:none;font-size:14px}
            .h{display:block;color:#9cf;font-size:17px;padding:6px 0;text-decoration:none;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
            </style></head><body><h1>Browser</h1>
            <form action="https://duckduckgo.com/" method="get"><input name="q" placeholder="Suchen oder Adresse eingeben"><button>Suchen</button></form>
            <h2>Lesezeichen</h2><div class="g">$tiles</div>${if (hist.isNotEmpty()) "<h2>Zuletzt besucht</h2>$hist" else ""}
            </body></html>"""
        web.loadDataWithBaseURL(START, html, "text/html", "utf-8", START)
    }

    private fun handleUltra(u: android.net.Uri) {
        if (u.host == "remove") {
            val target = u.getQueryParameter("u") ?: return
            saveBookmarks(bookmarks().filterNot { it.second == target })
            showStart()
        }
    }

    // ------------------------------------------------------------------ Lesezeichen, Verlauf, Einstellungen

    private fun readList(key: String, default: List<Pair<String, String>>): List<Pair<String, String>> {
        val raw = prefs.getString(key, null) ?: return default
        return runCatching {
            val a = JSONArray(raw); (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getString("t") to o.getString("u") } }
        }.getOrDefault(default)
    }

    private fun writeList(key: String, list: List<Pair<String, String>>) {
        val a = JSONArray(); list.forEach { (t, u) -> a.put(JSONObject().put("t", t).put("u", u)) }
        prefs.edit().putString(key, a.toString()).apply()
    }

    private fun bookmarks() = readList("bookmarks", DEFAULTS)
    private fun saveBookmarks(l: List<Pair<String, String>>) = writeList("bookmarks", l)
    private fun history() = readList("history", emptyList())
    private fun addHistory(title: String, u: String) = writeList("history", (listOf(title to u) + history().filterNot { it.second == u }).take(50))

    private fun toggleBookmark() {
        val u = web.url ?: return
        if (u.startsWith(START)) return
        val list = bookmarks()
        if (list.any { it.second == u }) {
            saveBookmarks(list.filterNot { it.second == u }); star.text = "☆"
            Toast.makeText(this, tr("Lesezeichen entfernt"), Toast.LENGTH_SHORT).show()
        } else {
            saveBookmarks(list + ((web.title?.takeIf { it.isNotBlank() } ?: u) to u)); star.text = "★"
            Toast.makeText(this, tr("Lesezeichen gespeichert"), Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------ Werbeblocker

    private var lastToast = 0L
    private fun toastOnce(msg: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastToast > 4000) { lastToast = now; runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() } }
    }

    /** Netzwerkfilter (läuft im Hintergrund-Thread der WebView). */
    private fun interceptAd(request: WebResourceRequest): WebResourceResponse? {
        if (!adOn || request.isForMainFrame) return null
        if (pageFlags?.allowAll == true) return null
        val u = request.url
        val scheme = u.scheme ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = u.host?.lowercase() ?: return null
        // Video-/Audio-Teilstücke laufen ungefiltert durch: das hält die Wiedergabe flüssig, Werbung wird schon an den Werbe-Servern gesperrt
        val ext = (u.lastPathSegment ?: "").substringAfterLast('.', "").lowercase()
        if (ext in MEDIA_SEGMENTS && !BrowserAdBlock.isAd(u)) return null
        val url = u.toString()
        val e = adblocker.engine.value
        val blocked = if (e != null) e.shouldBlock(url, host, typeOf(request, url), pageHost) else BrowserAdBlock.isAd(u)
        if (!blocked) return null
        // Bekannte Werbe-/Statistikskripte durch harmlose Platzhalter ersetzen, damit Seiten (und Videoplayer) weiterlaufen
        de.ostlertekker.ultraiptv.feature.web.adblock.AdblockScripts.surrogate(host, u.path ?: "")?.let { js ->
            return WebResourceResponse("application/javascript", "utf-8", 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"),
                java.io.ByteArrayInputStream(js.toByteArray()))
        }
        return WebResourceResponse("text/plain", "utf-8", 204, tr("No Content"), mapOf("Access-Control-Allow-Origin" to "*"),
            java.io.ByteArrayInputStream(ByteArray(0)))
    }

    /** Ressourcentyp aus Anfrage ableiten (WebView meldet ihn nicht direkt). */
    private fun typeOf(r: WebResourceRequest, url: String): de.ostlertekker.ultraiptv.feature.web.adblock.FilterEngine.Type {
        val path = (r.url.path ?: "").lowercase()
        val accept = (r.requestHeaders["Accept"] ?: r.requestHeaders["accept"] ?: "").lowercase()
        val ext = path.substringAfterLast('.', "")
        return when {
            r.requestHeaders.keys.any { it.equals("X-Requested-With", true) } && r.requestHeaders.values.any { it == "XMLHttpRequest" } -> AdType.XHR
            ext == "js" || ext == "mjs" -> AdType.SCRIPT
            ext == "css" || accept.startsWith("text/css") -> AdType.STYLESHEET
            ext in setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif", "bmp") || accept.startsWith("image/") -> AdType.IMAGE
            ext in setOf("woff", "woff2", "ttf", "otf", "eot") -> AdType.FONT
            ext in setOf("mp4", "webm", "m3u8", "mpd", "ts", "m4s", "mp3", "aac", "ogg", "m4a") || accept.startsWith("video/") || accept.startsWith("audio/") -> AdType.MEDIA
            accept.startsWith("text/html") -> AdType.SUBDOCUMENT
            accept.contains("javascript") -> AdType.SCRIPT
            url.startsWith("ws") -> AdType.WEBSOCKET
            else -> AdType.OTHER
        }
    }

    /** Hauptfenster: Schadseiten immer sperren; Werbe-Weiterleitungen (ohne Klick oder per Umleitung) ebenfalls. */
    private fun blockNavigation(target: String, isRedirect: Boolean, gesture: Boolean): Boolean {
        if (!adOn) return false
        val e = adblocker.engine.value ?: return false
        val host = runCatching { android.net.Uri.parse(target).host?.lowercase() }.getOrNull() ?: return false
        val bad = runCatching {
            e.shouldBlock(target, host, AdType.DOCUMENT, pageHost) ||
                ((isRedirect || !gesture) && host != pageHost && e.shouldBlock(target, host, AdType.POPUP, pageHost))
        }.getOrDefault(false)
        if (bad) toastOnce(tr("Werbe- bzw. Schadseite blockiert"))
        return bad
    }

    /** Allgemeine Werbeflächen-Regeln als Skript, das in jede Seite schon vor dem Laden eingesetzt wird. */
    private fun registerGenericCss(e: de.ostlertekker.ultraiptv.feature.web.adblock.FilterEngine?) {
        runCatching { docStartHandler?.remove() }
        docStartHandler = null
        if (e == null || !adOn) return
        if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) return
        docStartHandler = runCatching {
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(web, de.ostlertekker.ultraiptv.feature.web.adblock.AdblockScripts.genericCssScript(e.genericCss), setOf("*"))
        }.onFailure { android.util.Log.w("UltraAdblock", "Skript nicht eingesetzt: ${it.message}") }.getOrNull()
    }

    /** Seitenspezifische Werbeflächen ausblenden (und Ausnahmen der Seite beachten). */
    private fun injectCosmetics(view: WebView) {
        if (!adOn) return
        val host = pageHost ?: return
        val e = adblocker.engine.value ?: return
        val flags = pageFlags
        val js = runCatching {
            val noGeneric = flags?.allowAll == true || flags?.noElemHide == true || flags?.noGenericHide == true
            val exceptions = e.genericExceptionsFor(host)
            val specific = if (flags?.allowAll == true || flags?.noElemHide == true) "" else e.specificCss(host)
            // Ohne Dokumentstart-Skript (alte WebView): allgemeine Regeln hier nachreichen
            val fallback = if (docStartHandler == null && !noGeneric) e.genericCss.joinToString("\n") else ""
            de.ostlertekker.ultraiptv.feature.web.adblock.AdblockScripts.cosmeticScript(specific + "\n" + fallback, noGeneric || exceptions.isNotEmpty(),
                if (!noGeneric && exceptions.isNotEmpty()) e.genericCss.joinToString("\n") else "", exceptions)
        }.getOrNull() ?: return
        view.evaluateJavascript(js, null)
    }

    private fun adblock() = prefs.getBoolean("adblock", true)
    private fun updateAdBtn() { adBtn.text = if (adblock()) tr("Werbeblocker an") else tr("Werbeblocker aus") }

    private fun zoom(delta: Int) {
        val z = (web.settings.textZoom + delta).coerceIn(60, 250)
        web.settings.textZoom = z; prefs.edit().putInt("zoom", z).apply()
        Toast.makeText(this, trf("Schriftgröße {0} %", z), Toast.LENGTH_SHORT).show()
    }

    private fun showKeyboard(v: View) {
        v.post { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(v, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
    }

    // ------------------------------------------------------------------ Zeiger

    private fun click() {
        val x = cursor.x0; val y = cursor.y0
        val t = SystemClock.uptimeMillis()
        fun ev(action: Int, time: Long) = MotionEvent.obtain(t, time, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        val down = ev(MotionEvent.ACTION_DOWN, t); val up = ev(MotionEvent.ACTION_UP, t + 60)
        root.dispatchTouchEvent(down); root.dispatchTouchEvent(up)
        down.recycle(); up.recycle()
        // Eingabefeld der Seite angeklickt → Tastatur öffnen
        if (!url.hasFocus()) web.postDelayed({
            web.evaluateJavascript("(function(){var e=document.activeElement;return !!e&&(e.tagName==='INPUT'||e.tagName==='TEXTAREA'||e.isContentEditable);})()") { r ->
                if (r == "true") showKeyboard(web)
            }
        }, 250)
    }

    private fun hover() {
        val loc = IntArray(2); web.getLocationInWindow(loc)
        val rl = IntArray(2); root.getLocationInWindow(rl)
        val x = cursor.x0 - (loc[0] - rl[0]); val y = cursor.y0 - (loc[1] - rl[1])
        if (y < 0) return
        val e = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_HOVER_MOVE, x, y, 0)
        e.source = InputDevice.SOURCE_MOUSE
        web.dispatchGenericMotionEvent(e); e.recycle()
    }

    /** Scrollt das scrollbare Element unter dem Zeiger (oder die ganze Seite). */
    private fun scroll(dy: Int, dx: Int = 0, done: ((Boolean) -> Unit)? = null) {
        val loc = IntArray(2); web.getLocationInWindow(loc)
        val rl = IntArray(2); root.getLocationInWindow(rl)
        val x = cursor.x0 - (loc[0] - rl[0]); val y = (cursor.y0 - (loc[1] - rl[1])).coerceAtLeast(1f)
        web.evaluateJavascript("""(function(x,y,dx,dy){var r=window.devicePixelRatio||1;x/=r;y/=r;dx/=r;dy/=r;
            var e=document.elementFromPoint(x,y);
            while(e&&e!==document.body&&e!==document.documentElement){var s=getComputedStyle(e);
              if((dy&&/(auto|scroll)/.test(s.overflowY)&&e.scrollHeight>e.clientHeight)||(dx&&/(auto|scroll)/.test(s.overflowX)&&e.scrollWidth>e.clientWidth)){
                var a=e.scrollTop,b=e.scrollLeft;e.scrollBy({left:dx,top:dy,behavior:'instant'});if(e.scrollTop!==a||e.scrollLeft!==b)return true;}
              e=e.parentElement;}
            var a=window.scrollY,b=window.scrollX;window.scrollBy({left:dx,top:dy,behavior:'instant'});return window.scrollY!==a||window.scrollX!==b;})($x,$y,$dx,$dy)""") { r -> done?.invoke(r == "true") }
    }

    private fun moveCursor(code: Int, repeat: Int) {
        // Schneller Zeiger: zügiger Start, beschleunigt beim Halten deutlich
        val step = (12 + repeat * 6).coerceAtMost(80) * dp / 2f
        val w = root.width.toFloat(); val h = root.height.toFloat(); val edge = 8 * dp
        cursor.visibility = View.VISIBLE
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (cursor.x0 <= edge) scroll(0, -step.toInt() * 3) else cursor.x0 = (cursor.x0 - step).coerceAtLeast(0f)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (cursor.x0 >= w - edge) scroll(0, step.toInt() * 3) else cursor.x0 = (cursor.x0 + step).coerceAtMost(w - 1)
            KeyEvent.KEYCODE_DPAD_UP -> {
                val webTop = if (bar.visibility == View.VISIBLE) bar.height.toFloat() else 0f
                when {
                    // In der Seite: höchstens bis an den oberen Seitenrand (nicht in einem Schritt darüber hinweg in die Adressleiste)
                    cursor.y0 > webTop + edge -> cursor.y0 = (cursor.y0 - step).coerceAtLeast(webTop + 1f)
                    // Am oberen Rand: nach oben scrollen; ist die Seite schon ganz oben, geht der Zeiger in die Adressleiste
                    cursor.y0 > webTop - 1 -> scroll(-step.toInt() * 3) { moved ->
                        if (!moved) { cursor.y0 = (webTop - 1f - step / 2).coerceAtLeast(0f); cursor.invalidate() }
                    }
                    else -> cursor.y0 = (cursor.y0 - step).coerceAtLeast(0f)
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (cursor.y0 >= h - edge) scroll(step.toInt() * 3) else cursor.y0 = (cursor.y0 + step).coerceAtMost(h - 1)
        }
        cursor.invalidate()
        // Hover nur alle 80 ms an die Seite melden – spart Neuberechnungen der Webseite beim schnellen Bewegen
        val now = SystemClock.uptimeMillis()
        if (now - lastHover > 80) { lastHover = now; hover() }
        else if (!hoverPending) { hoverPending = true; web.postDelayed({ hoverPending = false; lastHover = SystemClock.uptimeMillis(); hover() }, 90) }
    }
    private var lastHover = 0L
    private var hoverPending = false

    // ------------------------------------------------------------------ Tasten

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        // Video-Info: Info-Taste immer, Menü-Taste während ein Video groß/im Vollbild läuft (sonst öffnet Menü die Adressleiste)
        val infoKey = code == KeyEvent.KEYCODE_INFO || (code == KeyEvent.KEYCODE_MENU && (fullView != null || bigVideo || infoView != null))
        if (infoKey) { if (event.action == KeyEvent.ACTION_UP) toggleInfo(); return true }
        // Zurück: kurz = Seite zurück / Vollbild verlassen, lang (≥ 0,7 s) = zurück zu ULTRA IPTV
        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) backDownAt = SystemClock.uptimeMillis()
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0 && SystemClock.uptimeMillis() - backDownAt > 700) { finish(); return true }
            if (event.action == KeyEvent.ACTION_UP) {
                when {
                    SystemClock.uptimeMillis() - backDownAt > 700 -> finish()
                    url.hasFocus() -> { hideKeyboard(); url.clearFocus(); web.requestFocus(); showUrl(web.url) }
                    fullView != null -> web.webChromeClient?.onHideCustomView()
                    web.canGoBack() -> web.goBack()
                    else -> finish()
                }
            }
            return true
        }
        // In der Adressleiste tippt die Tastatur – Pfeiltasten bewegen dort den Textcursor
        if (url.hasFocus()) return super.dispatchKeyEvent(event)
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) moveCursor(code, event.repeatCount)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                if (event.action == KeyEvent.ACTION_UP) click()
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (event.action == KeyEvent.ACTION_DOWN) scroll((web.height * 0.8f).toInt()); return true
            }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (event.action == KeyEvent.ACTION_DOWN) scroll(-(web.height * 0.8f).toInt()); return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (event.action == KeyEvent.ACTION_UP) url.requestFocus()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); web.saveState(outState) }
    override fun onPause() { super.onPause(); CookieManager.getInstance().flush(); web.onPause(); applyVideoFps(0f) }

    /** Videostream der Seite merken (HLS/DASH-Manifest bevorzugt, sonst MP4-Datei); Werbe-Server ausgenommen. */
    @Volatile private var reqSeen = 0
    private fun detectStream(r: WebResourceRequest) {
        if (r.isForMainFrame) return
        reqSeen++
        offerStream(r.url)
    }

    @Volatile private var lastMediaHint: String? = null

    private fun offerStream(u: android.net.Uri) {
        if (u.scheme != "http" && u.scheme != "https") return
        val host = u.host?.lowercase() ?: return
        if (de.ostlertekker.ultraiptv.core.player.WebStreams.looksLikeMedia(u.toString()))
            lastMediaHint = host + "/…" + (u.path ?: "").takeLast(40)
        val k = de.ostlertekker.ultraiptv.core.player.WebStreams.kind(u.toString(), host)
        if (k == 0 || k < streamKind || (k == streamKind && streamUrl != null)) return
        if (BrowserAdBlock.isAd(u) || runCatching { adblocker.engine.value?.shouldBlock(u.toString(), host,
                de.ostlertekker.ultraiptv.feature.web.adblock.FilterEngine.Type.MEDIA, pageHost) == true }.getOrDefault(false)) return
        streamUrl = u.toString(); streamKind = k
        runOnUiThread {
            if (pageDrm) return@runOnUiThread
            updatePlayerButtons()
            if (!streamHinted) { streamHinted = true; toastOnce(tr("Video erkannt – „▶ Im ULTRA-Player“ oben spielt es flüssiger ab")) }
        }
    }

    /** Knopf in der Leiste bzw. schwebend oben links im Video-Vollbild (dort ist die Leiste ausgeblendet). */
    private var floatBtn: TextView? = null
    private fun updatePlayerButtons() {
        val show = streamUrl != null && !pageDrm
        playerBtn.visibility = if (show && fullView == null) View.VISIBLE else View.GONE
        if (show && fullView != null) {
            if (floatBtn == null) {
                val b = pill(tr("▶ Im ULTRA-Player")) { openInPlayer() }.apply {
                    background = GradientDrawable().apply { cornerRadius = 50 * dp; setColor(Color.rgb(41, 121, 255)) }
                }
                root.addView(b, root.indexOfChild(cursor), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (44 * dp).toInt(), Gravity.TOP or Gravity.START)
                    .apply { setMargins((20 * dp).toInt(), (20 * dp).toInt(), 0, 0) })
                floatBtn = b
            }
        } else floatBtn?.let { root.removeView(it); floatBtn = null }
    }

    /** Erkanntes Video im eigenen Player öffnen (mit Referer/Cookie der Seite); das Seitenvideo wird angehalten. */
    private fun openInPlayer() {
        val s = streamUrl ?: return
        if (pageDrm) { Toast.makeText(this, tr("Dieses Video ist kopiergeschützt und läuft nur im Browser"), Toast.LENGTH_LONG).show(); return }
        val page = web.url ?: ""
        val origin = runCatching { android.net.Uri.parse(page).let { "${it.scheme}://${it.host}" } }.getOrDefault("")
        val headers = buildMap {
            if (page.startsWith("http")) put("Referer", page)
            if (origin.startsWith("http")) put("Origin", origin)
            CookieManager.getInstance().getCookie(s)?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
        }
        fullView?.let { web.webChromeClient?.onHideCustomView() }
        web.evaluateJavascript("document.querySelectorAll('video').forEach(function(v){try{v.pause()}catch(e){}})", null)
        de.ostlertekker.ultraiptv.core.player.WebStreams.pending =
            de.ostlertekker.ultraiptv.core.player.WebStream(s, web.title?.takeIf { it.isNotBlank() } ?: tr("Video aus dem Browser"), headers)
        openPlayer(de.ostlertekker.ultraiptv.core.model.ContentKind.MOVIE, de.ostlertekker.ultraiptv.core.player.WebStreams.PREFIX + System.currentTimeMillis())
    }

    /** Meldungen des Bildraten-Skripts (aus allen Frames der Seite). */
    private inner class FpsBridge {
        @android.webkit.JavascriptInterface fun report(fps: Float) = runOnUiThread {
            videoFps = fps
            if (fps <= 1f) bigVideo = false
            if (fullView != null || bigVideo || fps <= 1f) applyVideoFps(fps)
        }
        @android.webkit.JavascriptInterface fun drm() = runOnUiThread {
            if (!pageDrm) toastOnce(tr("Dieses Video ist kopiergeschützt und läuft nur im Browser"))
            pageDrm = true; updatePlayerButtons(); updateInfo()
        }
        /** Manifest, das nur am Inhaltstyp erkannt wurde (Adresse ohne .m3u8/.mpd). */
        @android.webkit.JavascriptInterface fun stream2(u: String, ct: String) {
            val uri = runCatching { android.net.Uri.parse(u) }.getOrNull() ?: return
            val host = uri.host?.lowercase() ?: return
            if (de.ostlertekker.ultraiptv.core.player.WebStreams.kind(u, host) == 0 && !de.ostlertekker.ultraiptv.core.player.WebStreams.EXCLUDED.any { host == it || host.endsWith(".$it") }) {
                lastMediaHint = host + "/…" + (uri.path ?: "").takeLast(40)
                de.ostlertekker.ultraiptv.core.player.WebStreams.typeHints[u] = if (ct.contains("dash")) "dash" else "hls"
                if (streamKind < 2 && !BrowserAdBlock.isAd(uri)) { streamUrl = u; streamKind = 2
                    runOnUiThread { if (!pageDrm) { updatePlayerButtons()
                        if (!streamHinted) { streamHinted = true; toastOnce(tr("Video erkannt – „▶ Im ULTRA-Player“ oben spielt es flüssiger ab")) } } } }
            } else offerStream(uri)
        }
        @android.webkit.JavascriptInterface fun stream(u: String) {
            val uri = runCatching { android.net.Uri.parse(u) }.getOrNull() ?: return
            offerStream(uri)
        }
        @android.webkit.JavascriptInterface fun stats(json: String) = runOnUiThread {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return@runOnUiThread
            lastStats = o
            val big = o.optBoolean("big")
            if (big != bigVideo) { bigVideo = big; if (fullView == null) applyVideoFps(if (big) videoFps else 0f) }
            updateInfo()
        }
    }

    /** Anzeigemodus mit passender Bildwiederholrate wählen (nur bei exakt passendem Modus); 0 = ursprünglichen Modus wiederherstellen. */
    /** Letzte Entscheidung der Bildraten-Anpassung (für die Video-Info). */
    private var fpsDecision = ""

    private fun applyVideoFps(fps: Float) {
        runCatching {
            val attrs = window.attributes
            val target = if (fps <= 1f || !matchFps) {
                fpsDecision = if (!matchFps) tr("Anpassung in den Einstellungen aus") else tr("kein Video – Standardmodus")
                originalModeId
            } else {
                val display = window.decorView.display ?: run { fpsDecision = tr("Anzeige nicht ermittelbar"); return }
                val cur = display.mode
                val modes = display.supportedModes.map { de.ostlertekker.ultraiptv.core.player.DisplayModeInfo(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
                val pick = de.ostlertekker.ultraiptv.core.player.UltraQualityEngine.pickDisplayMode(modes,
                    de.ostlertekker.ultraiptv.core.player.DisplayModeInfo(cur.modeId, cur.physicalWidth, cur.physicalHeight, cur.refreshRate), fps)
                if (pick == null) { fpsDecision = trf("kein passender Modus für {0} fps", "%.3f".format(fps)); return }
                fpsDecision = trf("{0} Hz angefordert", "%.2f".format(pick.refreshRate))
                pick.id
            }
            if (attrs.preferredDisplayModeId != target) { attrs.preferredDisplayModeId = target; window.attributes = attrs }
        }
        updateInfo()
    }
    override fun onResume() { super.onResume(); web.onResume(); if (fullView != null || bigVideo) applyVideoFps(videoFps) }

    /** Video-Info ein/aus (Menü-Taste): kleine Anzeige oben rechts, keine bildschirmfüllende Ebene. */
    private fun toggleInfo() {
        infoView?.let { root.removeView(it); infoView = null; return }
        val t = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f; setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply { cornerRadius = 10 * dp; setColor(Color.argb(190, 0, 0, 0)) }
        }
        root.addView(t, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
            .apply { setMargins(0, (60 * dp).toInt(), (16 * dp).toInt(), 0) })
        infoView = t
        updateInfo()
    }

    private fun updateInfo() {
        val t = infoView ?: return
        val o = lastStats
        val mode = window.decorView.display?.mode
        val lines = mutableListOf<String>()
        if (o == null) lines += tr("Kein laufendes Video")
        else {
            lines += trf("Video: {0}×{1}", o.optInt("w"), o.optInt("h"))
            lines += trf("Bildrate: {0}", if (videoFps > 1f) "%.3f fps".format(videoFps) else tr("wird gemessen …"))
            val total = o.optInt("total", -1); val dropped = o.optInt("dropped", -1)
            if (total > 0) lines += trf("Verworfene Bilder: {0} von {1}", dropped, total)
        }
        lines += trf("Anzeige: {0}", mode?.let { "${it.physicalWidth}×${it.physicalHeight} @ ${"%.2f".format(it.refreshRate)} Hz" } ?: "?")
        val rates = window.decorView.display?.let { d -> d.supportedModes.filter { m -> m.physicalWidth == d.mode.physicalWidth && m.physicalHeight == d.mode.physicalHeight }
            .map { "%.2f".format(it.refreshRate) }.distinct() }.orEmpty()
        lines += trf("Mögliche Bildraten: {0}", if (rates.isEmpty()) "?" else rates.joinToString(" / ") + " Hz")
        if (fpsDecision.isNotBlank()) lines += trf("Umschaltung: {0}", fpsDecision)
        lines += trf("Stream für ULTRA-Player: {0} · Kopierschutz: {1}",
            when (streamKind) { 2 -> "HLS/DASH"; 1 -> "MP4"; else -> tr("nicht gefunden") }, if (pageDrm) tr("ja") else tr("nein"))
        lines += trf("Letzter Videoabruf: {0}", lastMediaHint ?: tr("keiner"))
        lines += trf("Abrufe der Seite gesehen: {0}", reqSeen)
        lines += trf("Vollbild: {0} · großes Video: {1} · Anpassung: {2}",
            if (fullView != null) tr("ja") else tr("nein"), if (bigVideo) tr("ja") else tr("nein"), if (matchFps) tr("an") else tr("aus"))
        t.text = lines.joinToString("\n")
    }
    override fun onDestroy() {
        runCatching { (web.parent as? ViewGroup)?.removeView(web); web.stopLoading(); web.destroy() }
        super.onDestroy()
    }

    /** Mauszeiger (Pfeil mit Schatten). */
    private class CursorView(context: Context) : View(context) {
        private val d = context.resources.displayMetrics.density
        val sizePx = (34 * d).toInt()
        /** Spitze des Zeigers in Bildschirmkoordinaten; bewegt die Ansicht selbst. */
        var x0 = 0f
            set(v) { field = v; translationX = v; visibility = VISIBLE }
        var y0 = 0f
            set(v) { field = v; translationY = v; visibility = VISIBLE }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(90, 0, 0, 0); style = Paint.Style.FILL }
        private val path = Path()
        override fun onDraw(c: Canvas) {
            val s = d * 1.3f
            path.reset()
            val x0 = 1f; val y0 = 1f   // Zeichnung relativ zur kleinen Ansicht
            path.moveTo(x0, y0); path.lineTo(x0, y0 + 18 * s); path.lineTo(x0 + 4.5f * s, y0 + 14 * s)
            path.lineTo(x0 + 8 * s, y0 + 21 * s); path.lineTo(x0 + 11 * s, y0 + 19.5f * s); path.lineTo(x0 + 7.5f * s, y0 + 12.8f * s)
            path.lineTo(x0 + 13 * s, y0 + 12.8f * s); path.close()
            c.save(); c.translate(2 * d, 2 * d); c.drawPath(path, shadow); c.restore()
            c.drawPath(path, fill); c.drawPath(path, stroke)
        }
    }
}

/** Werbe-/Tracking-Server für den Browser (allgemeine Liste). */
internal object BrowserAdBlock {
    private val hosts = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "googletagservices.com", "adservice.google.com",
        "google-analytics.com", "googletagmanager.com", "adnxs.com", "criteo.com", "criteo.net", "taboola.com", "outbrain.com",
        "amazon-adsystem.com", "pubmatic.com", "rubiconproject.com", "openx.net", "adform.net", "smartadserver.com",
        "yieldlab.net", "scorecardresearch.com", "moatads.com", "casalemedia.com", "teads.tv", "media.net", "quantserve.com",
        "adsrvr.org", "bidswitch.net", "3lift.com", "sharethrough.com", "zemanta.com", "hotjar.com",
    )
    fun isAd(url: android.net.Uri): Boolean {
        val h = url.host ?: return false
        return hosts.any { h == it || h.endsWith(".$it") }
    }
}
