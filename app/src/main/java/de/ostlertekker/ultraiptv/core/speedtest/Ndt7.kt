package de.ostlertekker.ultraiptv.core.speedtest

import de.ostlertekker.ultraiptv.core.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.util.concurrent.atomic.AtomicLong

/**
 * Speedtest-Client für Measurement Lab (M-Lab) nach dem offenen ndt7-Protokoll:
 * Server über die Locate API v2 (mit Zugangs-Token), Messung per WebSocket (Unterprotokoll net.measurementlab.ndt.v7).
 * M-Lab erlaubt die Einbindung auch in kommerzielle Apps; Voraussetzung ist die informierte Zustimmung der Nutzer.
 */
class Ndt7(private val http: OkHttpClient, private val version: String) {
    private val ua = "UltraIPTV/$version"

    data class Target(val down: String, val up: String, val label: String)

    /** Nächstgelegenen M-Lab-Server samt Zugangs-Token holen (Locate API v2). */
    fun locate(): Target {
        val url = "https://locate.measurementlab.net/v2/nearest/ndt/ndt7?client_name=ultra-iptv&client_version=" +
            java.net.URLEncoder.encode(version, "UTF-8")
        http.newCall(Request.Builder().url(url).header("User-Agent", ua).build()).execute().use { r ->
            // M-Lab begrenzt die Zahl der Messungen pro Tag; darüber kommt „204 No Content“
            if (r.code == 204) error(tr("M-Lab: Tageslimit für Messungen erreicht – bitte später erneut versuchen"))
            if (!r.isSuccessful) error("M-Lab HTTP ${r.code}")
            return parseLocate(r.body?.string() ?: error(tr("Leere Antwort")))
        }
    }

    companion object {
        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

        /** Antwort der Locate API v2 → Download-/Upload-Adresse (mit Token) und Anzeigename des Servers. */
        fun parseLocate(body: String): Target {
            val res = ((Json.parseToJsonElement(body) as? JsonObject)?.get("results") as? JsonArray)?.firstOrNull() as? JsonObject
                ?: error(tr("M-Lab: kein Messserver verfügbar"))
            val urls = res["urls"] as? JsonObject ?: error(tr("M-Lab: kein Messserver verfügbar"))
            val loc = res["location"] as? JsonObject
            val where = listOfNotNull(loc?.str("city"), loc?.str("country")).joinToString(", ")
            return Target(urls.str("wss:///ndt/v7/download") ?: error(tr("M-Lab: kein Messserver verfügbar")),
                urls.str("wss:///ndt/v7/upload") ?: error(tr("M-Lab: kein Messserver verfügbar")),
                "M-Lab" + if (where.isNotBlank()) " · $where" else "")
        }

        /** TCP-Messwerte aus einer Server-Meldung (Zeiten in µs → ms). */
        internal fun tcpOf(text: String): Tcp? = runCatching {
            val t = (Json.parseToJsonElement(text) as? JsonObject)?.get("TCPInfo") as? JsonObject ?: return null
            fun d(k: String) = (t[k] as? JsonPrimitive)?.doubleOrNull
            Tcp(d("MinRTT")?.div(1000), d("RTTVar")?.div(1000), d("BytesReceived")?.toLong(), d("ElapsedTime")?.toLong())
        }.getOrNull()
    }

    private fun ndtRequest(url: String) = Request.Builder().url(url)
        .header("Sec-WebSocket-Protocol", "net.measurementlab.ndt.v7").header("User-Agent", ua).build()

    /** TCP-Messwerte des Servers: kleinste Umlaufzeit (Ping) und Schwankung (Jitter) in ms, empfangene Bytes und Dauer. */
    class Tcp(val minRttMs: Double?, val rttVarMs: Double?, val bytesReceived: Long?, val elapsedUs: Long?)

    /** ndt7-Download: der Server sendet ca. 10 s lang; gezählt wird alles Empfangene ab Verbindungsaufbau. */
    suspend fun download(url: String, onLive: (Double) -> Unit, onTcp: (Double?, Double?) -> Unit): Double = withContext(Dispatchers.IO) {
        val bytes = AtomicLong(0)
        val startNs = AtomicLong(0)
        val endNs = AtomicLong(0)
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        val ws = http.newWebSocket(ndtRequest(url), object : okhttp3.WebSocketListener() {
            override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) { startNs.set(System.nanoTime()) }
            override fun onMessage(webSocket: okhttp3.WebSocket, bytes2: okio.ByteString) { bytes.addAndGet(bytes2.size.toLong()) }
            override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                bytes.addAndGet(text.length.toLong())
                tcpOf(text)?.let { onTcp(it.minRttMs, it.rttVarMs) }
            }
            override fun onClosing(webSocket: okhttp3.WebSocket, code: Int, reason: String) {
                endNs.compareAndSet(0, System.nanoTime()); webSocket.close(1000, null); done.complete(Unit)
            }
            override fun onClosed(webSocket: okhttp3.WebSocket, code: Int, reason: String) { endNs.compareAndSet(0, System.nanoTime()); done.complete(Unit) }
            override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {
                endNs.compareAndSet(0, System.nanoTime()); done.completeExceptionally(t)
            }
        })
        val ticker = launch {
            while (isActive) {
                delay(250)
                val s = startNs.get(); if (s == 0L) continue
                val el = (System.nanoTime() - s) / 1e9
                if (el > 0.3) onLive(bytes.get() * 8.0 / 1e6 / el)
            }
        }
        val err = try { kotlinx.coroutines.withTimeoutOrNull(16_000) { done.await() }; null } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { e }
        ticker.cancel(); ws.cancel()
        val s = startNs.get()
        // Abbruch am Ende der Messzeit ist bei ndt7 normal – nur ohne übertragene Daten ist es ein Fehler
        if (s == 0L || bytes.get() <= 0) throw (err ?: IllegalStateException(tr("keine Daten übertragen")))
        val e = endNs.get().takeIf { it > 0 } ?: System.nanoTime()
        bytes.get() * 8.0 / 1e6 / ((e - s) / 1e9).coerceAtLeast(0.001)
    }

    /** ndt7-Upload: 10 s lang Daten senden (Paketgröße wächst mit); Ergebnis bevorzugt aus den Empfangswerten des Servers. */
    suspend fun upload(url: String, onLive: (Double) -> Unit): Double = withContext(Dispatchers.IO) {
        val opened = kotlinx.coroutines.CompletableDeferred<Unit>()
        val closed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val serverMbps = java.util.concurrent.atomic.AtomicReference<Double?>(null)
        val ws = http.newWebSocket(ndtRequest(url), object : okhttp3.WebSocketListener() {
            override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) { opened.complete(Unit) }
            override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                tcpOf(text)?.let { t -> if (t.bytesReceived != null && t.elapsedUs != null && t.elapsedUs > 0) serverMbps.set(t.bytesReceived * 8.0 / t.elapsedUs) }
            }
            override fun onClosing(webSocket: okhttp3.WebSocket, code: Int, reason: String) { webSocket.close(1000, null); closed.complete(Unit) }
            override fun onClosed(webSocket: okhttp3.WebSocket, code: Int, reason: String) { closed.complete(Unit) }
            override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {
                opened.completeExceptionally(t); closed.complete(Unit)
            }
        })
        try {
            kotlinx.coroutines.withTimeout(10_000) { opened.await() }
            val maxMsg = 1 shl 20
            val pool = okio.ByteString.of(*ByteArray(maxMsg).also { java.util.Random().nextBytes(it) })
            var size = 1 shl 13
            var sent = 0L
            val start = System.nanoTime()
            var lastTick = 0L
            while (isActive) {
                val elMs = (System.nanoTime() - start) / 1_000_000
                if (elMs >= 10_000 || closed.isCompleted) break
                // Nur nachlegen, wenn die Warteschlange fast leer ist – sonst würde ungesendetes als gesendet zählen
                if (ws.queueSize() < 4L * size) {
                    if (!ws.send(if (size == maxMsg) pool else pool.substring(0, size))) break
                    sent += size
                    if (size < maxMsg && size <= sent / 16) size *= 2
                } else delay(2)
                if (elMs - lastTick >= 250) {
                    lastTick = elMs
                    val acked = sent - ws.queueSize()
                    if (elMs > 300) onLive(serverMbps.get() ?: (acked * 8.0 / 1e6 / (elMs / 1000.0)))
                }
            }
            val total = (System.nanoTime() - start) / 1e9
            val acked = sent - ws.queueSize()
            ws.close(1000, null)
            kotlinx.coroutines.withTimeoutOrNull(3_000) { closed.await() }
            if (acked <= 0) error(tr("keine Daten übertragen"))
            serverMbps.get() ?: (acked * 8.0 / 1e6 / total.coerceAtLeast(0.001))
        } finally { ws.cancel() }
    }
}
