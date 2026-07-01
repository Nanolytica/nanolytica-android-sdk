package org.nanolytica.sdk

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.ArrayDeque
import kotlinx.coroutines.withTimeoutOrNull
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

    private val queue = ArrayDeque<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job? = null
    @Volatile private var generation = 0
    @Volatile private var inFlight = false
    @Volatile private var failed = false
    @Volatile private var connection: HttpURLConnection? = null

    fun init(context: Context, siteId: String, options: Options = Options()) {
        configure(siteId, options, File(context.filesDir, "nanolytica/queue.ndjson"))
    }

    @Synchronized internal fun configure(siteId: String, options: Options, file: File) {
        require(Regex("^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$").matches(siteId)) { "siteId must be a UUID" }
        require(options.bufferSize > 0) { "bufferSize must be positive" }
        require(options.userAgent.toByteArray(Charsets.UTF_8).size <= 512) { "userAgent exceeds 512 bytes" }
        val url = URL(options.endpoint)
        require(url.protocol in listOf("http", "https") && url.host.isNotEmpty() && url.userInfo == null && url.query == null && url.ref == null) { "invalid endpoint" }
        generation++
        connection?.disconnect()
        queue.clear()
        this.siteId = siteId
        this.options = options.copy(endpoint = options.endpoint.trimEnd('/'))
        persistFile = file.apply { parentFile?.mkdirs() }
        restore()
        if (worker?.isActive != true) worker = scope.launch { runWorker() }
        signal.trySend(Unit)
    }

    @Synchronized
    fun setUserAgent(ua: String) {
        require(ua.toByteArray(Charsets.UTF_8).size <= 512)
        options = options.copy(userAgent = ua)
    }

    @Synchronized fun optOut() {
        optedOut = true
        generation++
        connection?.disconnect()
        queue.clear()
        persist()
    }

    @Synchronized fun optIn() { optedOut = false }

    @Synchronized fun pageview(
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
        if (path.toByteArray(Charsets.UTF_8).size > 2048 || path.any { it.code < 32 || it.code == 127 }) return
        if ((referrer?.toByteArray(Charsets.UTF_8)?.size ?: 0) > 2048) return
        if (!screenSize.isNullOrEmpty() && !Regex("^[0-9]{1,5}x[0-9]{1,5}$").matches(screenSize)) return
        if (listOf(utmSource, utmMedium, utmCampaign, utmContent, utmTerm).any { (it?.toByteArray(Charsets.UTF_8)?.size ?: 0) > 256 }) return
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
    @Synchronized fun track(name: String, props: Map<String, String>? = null, value: Double? = null) {
        if (!ready()) return
        require(value == null || value.isFinite()) { "value must be finite" }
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

    suspend fun flush(timeoutMillis: Long = 15_000): Boolean {
        synchronized(this) { failed = false; signal.trySend(Unit) }
        return withTimeoutOrNull(timeoutMillis) {
            while (true) {
                val state = synchronized(this@Nanolytica) {
                    if (queue.isEmpty() && !inFlight) 1 else if (failed && !inFlight) -1 else 0
                }
                if (state != 0) return@withTimeoutOrNull state == 1
                delay(25)
            }
            @Suppress("UNREACHABLE_CODE") false
        } ?: false
    }

    @Synchronized fun persist() {
        val file = persistFile ?: return
        if (queue.isEmpty() || optedOut) { file.delete(); return }
        try {
            val saved = JSONObject().put("site_id", siteId).put("endpoint", options.endpoint)
                .put("events", org.json.JSONArray(queue.toList()))
            val temp = File(file.path + ".tmp")
            temp.writeText(saved.toString())
            if (!temp.renameTo(file)) temp.delete()
        } catch (_: Exception) { /* Storage is optional. */ }
    }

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
        try {
            if (!optedOut && file.exists()) {
                val saved = JSONObject(file.readText())
                if (saved.optString("site_id") == siteId && saved.optString("endpoint") == options.endpoint) {
                    val events = saved.getJSONArray("events")
                    for (i in maxOf(0, events.length() - options.bufferSize) until events.length()) {
                        val body = events.getString(i)
                        if (JSONObject(body).optString("site_id") == siteId) queue.addLast(body)
                    }
                }
            }
        } catch (_: Exception) { /* Discard invalid saved data. */ }
        finally { file.delete() }
    }

    private data class Pending(val body: String, val options: Options, val generation: Int)

    private suspend fun runWorker() {
        while (true) {
            signal.receive()
            while (true) {
                val next = synchronized(this) {
                    if (optedOut || queue.isEmpty()) null else {
                        inFlight = true
                        failed = false
                        Pending(queue.removeFirst(), options, generation)
                    }
                } ?: break
                val ok = send(next)
                synchronized(this) {
                    inFlight = false
                    if (next.generation == generation && !optedOut) {
                        failed = !ok
                        if (!ok) {
                            queue.addFirst(next.body)
                            while (queue.size > options.bufferSize) queue.pollLast()
                        }
                        if (persistFile?.exists() == true) persist()
                    }
                }
                if (!ok) break
            }
        }
    }

    private suspend fun send(pending: Pending): Boolean {
        val url = URL(pending.options.endpoint + "/api/collect")
        for (wait in longArrayOf(0, 1000, 2000, 4000)) {
            if (wait > 0) delay(wait)
            var conn: HttpURLConnection? = null
            try {
                synchronized(this) {
                    if (optedOut || pending.generation != generation) return true
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 10_000
                        requestMethod = "POST"
                        instanceFollowRedirects = false
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("User-Agent", pending.options.userAgent)
                    }
                    connection = conn
                }
                val active = conn!!
                active.outputStream.use { it.write(pending.body.toByteArray(Charsets.UTF_8)) }
                val status = active.responseCode
                if (status < 500 && status != 408 && status != 429) return true
            } catch (_: Exception) { /* Retry transient failures. */ }
            finally {
                conn?.disconnect()
                synchronized(this) { if (connection === conn) connection = null }
            }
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
            if (v.toByteArray(Charsets.UTF_8).size > 256) throw Error.InvalidPropValue
            sorted[k] = v
        }
        return sorted
    }
}
