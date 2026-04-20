package org.nanolytica.sdk

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentLinkedDeque
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Nanolytica Android SDK - v0.1.0
 *
 * Usage:
 *
 *     Nanolytica.init(context, "your-site-uuid", Nanolytica.Options(
 *         userAgent = "MyApp/1.2.3 (Android 14; Pixel 8)"
 *     ))
 *     Nanolytica.pageview("/home")
 *     Nanolytica.track("signup", mapOf("plan" to "pro"), value = 49.99)
 */
object Nanolytica {
    const val VERSION = "0.1.0"
    private const val DEFAULT_ENDPOINT = "https://cloud.nanolytica.org"
    private const val RESERVED_PREFIX = "nanolytica_"
    private val NAME_RE = Regex("^[a-zA-Z0-9_-]+$")

    data class Options(
        val endpoint: String = DEFAULT_ENDPOINT,
        val userAgent: String = "NanolyticaAndroidSDK/$VERSION",
        val bufferSize: Int = 100,
    )

    sealed class Error : RuntimeException() {
        object NotInitialized : Error()
        object InvalidEventName : Error()
        object ReservedPrefix : Error()
        object TooManyProps : Error()
        object InvalidPropKey : Error()
        object InvalidPropValue : Error()
    }

    @Volatile private var siteId: String? = null
    @Volatile private var options: Options = Options()
    @Volatile private var optedOut = false
    @Volatile private var persistFile: File? = null

    private val queue = ConcurrentLinkedDeque<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job? = null

    fun init(context: Context, siteId: String, options: Options = Options()) {
        require(siteId.isNotEmpty()) { "siteId must be non-empty" }
        this.siteId = siteId
        this.options = options
        this.persistFile = File(context.filesDir, "nanolytica/queue.ndjson").apply {
            parentFile?.mkdirs()
        }
        restore()
        if (worker == null) {
            worker = scope.launch { runWorker() }
        }
    }

    fun setUserAgent(ua: String) {
        options = options.copy(userAgent = ua)
    }

    fun optOut() {
        optedOut = true
        queue.clear()
    }

    fun optIn() { optedOut = false }

    fun pageview(
        path: String,
        referrer: String? = null,
        screenSize: String? = null,
        utmSource: String? = null,
        utmMedium: String? = null,
        utmCampaign: String? = null,
        utmContent: String? = null,
        utmTerm: String? = null,
    ) {
        if (!ready()) return
        if (path.length > 2048) return
        val j = JSONObject().apply {
            put("site_id", siteId)
            put("path", path)
            put("user_agent", options.userAgent)
            referrer?.let    { put("referrer", it) }
            screenSize?.let  { put("screen_size", it) }
            utmSource?.let   { put("utm_source", it) }
            utmMedium?.let   { put("utm_medium", it) }
            utmCampaign?.let { put("utm_campaign", it) }
            utmContent?.let  { put("utm_content", it) }
            utmTerm?.let     { put("utm_term", it) }
        }
        enqueue(j.toString())
    }

    @Throws(Error::class)
    fun track(name: String, props: Map<String, String>? = null, value: Double? = null) {
        if (!ready()) return
        validateEventName(name)
        val sortedProps = validateProps(props)
        val j = JSONObject().apply {
            put("site_id", siteId)
            put("event_name", name)
            put("user_agent", options.userAgent)
            sortedProps?.let {
                val p = JSONObject()
                for ((k, v) in it) p.put(k, v)
                put("props", p)
            }
            value?.let { put("value", it) }
        }
        enqueue(j.toString())
    }

    suspend fun flush() {
        while (queue.isNotEmpty()) {
            signal.trySend(Unit)
            delay(50)
        }
    }

    fun persist() {
        val file = persistFile ?: return
        val snapshot = queue.toList()
        if (snapshot.isEmpty()) return
        try {
            file.writeText(snapshot.joinToString("\n"))
        } catch (_: Exception) { /* ignore */ }
    }

    // --- internals ---

    private fun ready(): Boolean {
        if (optedOut) return false
        if (siteId == null) throw Error.NotInitialized
        return true
    }

    private fun enqueue(body: String) {
        while (queue.size >= options.bufferSize) queue.pollFirst()
        queue.addLast(body)
        signal.trySend(Unit)
    }

    private fun restore() {
        val file = persistFile ?: return
        if (!file.exists()) return
        try {
            file.readText().lineSequence().filter { it.isNotEmpty() }.forEach { queue.addLast(it) }
            while (queue.size > options.bufferSize) queue.pollFirst()
            file.delete()
        } catch (_: Exception) { /* ignore */ }
    }

    private suspend fun runWorker() {
        while (true) {
            signal.receive()
            while (true) {
                val next = queue.peekFirst() ?: break
                val ok = send(next)
                if (ok) queue.pollFirst() else break
            }
        }
    }

    private suspend fun send(body: String): Boolean {
        val url = URL(options.endpoint.trimEnd('/') + "/api/collect")
        val backoffsMs = longArrayOf(0, 1000, 2000, 4000)
        for (wait in backoffsMs) {
            if (wait > 0) delay(wait)
            try {
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("User-Agent", options.userAgent)
                }
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val status = conn.responseCode
                conn.disconnect()
                if (status < 500) return true   // 2xx / 4xx: don't retry
            } catch (_: Exception) { /* retry */ }
        }
        return false
    }

    // --- validation (matches server) ---

    internal fun validateEventName(name: String) {
        if (name.isEmpty() || name.length > 64 || !NAME_RE.matches(name)) throw Error.InvalidEventName
        if (name.startsWith(RESERVED_PREFIX)) throw Error.ReservedPrefix
    }

    internal fun validateProps(props: Map<String, String>?): Map<String, String>? {
        if (props == null || props.isEmpty()) return null
        if (props.size > 10) throw Error.TooManyProps
        val sorted = LinkedHashMap<String, String>()
        for (k in props.keys.sorted()) {
            if (k.isEmpty() || k.length > 64 || !NAME_RE.matches(k)) throw Error.InvalidPropKey
            val v = props[k]!!
            if (v.length > 256) throw Error.InvalidPropValue
            sorted[k] = v
        }
        return sorted
    }
}
