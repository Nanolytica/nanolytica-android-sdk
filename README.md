# Nanolytica Android SDK

Kotlin client for [Nanolytica Cloud](https://cloud.nanolytica.org) analytics. Tracks pageviews and custom events from Android phones, tablets, TV apps, and other Android devices. Uses coroutines for async delivery; no OkHttp dependency.

## Requirements

- Android minSdk **24** (Android 7.0+)
- Kotlin 1.9+
- Android Gradle Plugin 8.x
- `kotlinx-coroutines-android` (already declared as a dependency)
- `INTERNET` permission — automatically merged from the SDK's `AndroidManifest.xml`

## Dashboard setup

1. Sign in at [cloud.nanolytica.org](https://cloud.nanolytica.org) and click **Add site**.
2. Choose **Native App** → **Mobile App** as the site type (enables App Versions display instead of browser names).
3. Copy the site UUID from the Setup tab — it looks like `3f4a1b2c-...`.

## Install

Clone https://github.com/Nanolytica/nanolytica-android-sdk and include the source in your Android project's settings.gradle.kts:

```kotlin
include(":nanolytica")
project(":nanolytica").projectDir = file("../nanolytica-android-sdk")
```

Then add `implementation(project(":nanolytica"))` to the app module. Use Java 17 and Android SDK 34, and align the Android/Kotlin plugin versions with your root build. The SDK supports Android API 24+. Maven publication is a separate release step; source checkout does not mean the package is on Maven Central.

## Initialization

Call `init` once from `Application.onCreate`. It is safe to call again — subsequent calls update the siteId and options.

```kotlin
import android.app.Application
import android.os.Build
import org.nanolytica.sdk.Nanolytica
import org.nanolytica.sdk.ActivityAutoPageview

class MyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Nanolytica.init(
            context = this,
            siteId  = "3f4a1b2c-...",
            options = Nanolytica.Options(
                endpoint  = "https://cloud.nanolytica.org",
                userAgent = "MyApp/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE}; ${Build.MODEL})",
                bufferSize = 100
            )
        )
    }
}
```

Register `MyApp` in `AndroidManifest.xml`:

```xml
<application android:name=".MyApp" ...>
```

### Options reference

| Field | Type | Default | Description |
|---|---|---|---|
| `endpoint` | `String` | `https://cloud.nanolytica.org` | Base URL of your Nanolytica instance |
| `userAgent` | `String` | `NanolyticaAndroidSDK/0.1.0` | Sent with every request; used for App Versions |
| `bufferSize` | `Int` | `100` | Max in-memory queue depth; oldest dropped when full |

## Recording pageviews

### Manual

```kotlin
Nanolytica.pageview("/home")

Nanolytica.pageview(
    path       = "/product/42",
    referrer   = "https://example.com",
    screenSize = screenSizeString(resources),
    utmSource  = "email",
    utmCampaign = "summer-sale"
)
```

### Getting screen size

```kotlin
import android.content.res.Resources

fun screenSizeString(resources: Resources): String {
    val dm = resources.displayMetrics
    return "${dm.widthPixels}x${dm.heightPixels}"
}
```

### Automatic pageview tracking — Activities

Register the included `ActivityAutoPageview` callback once in `Application.onCreate`:

```kotlin
registerActivityLifecycleCallbacks(ActivityAutoPageview())
```

This fires `pageview("/" + activity::class.java.simpleName)` on every `Activity.onResume`. Override per-Activity if you need custom paths:

```kotlin
class ProductActivity : AppCompatActivity() {
    override fun onResume() {
        super.onResume()
        Nanolytica.pageview("/product/${intent.getStringExtra("id")}")
    }
}
```

### Automatic pageview tracking — Fragments

```kotlin
class HomeFragment : Fragment() {
    override fun onResume() {
        super.onResume()
        Nanolytica.pageview("/home")
    }
}
```

### Automatic pageview tracking — Jetpack Compose

```kotlin
import androidx.compose.runtime.LaunchedEffect

@Composable
fun HomeScreen() {
    LaunchedEffect(Unit) {
        Nanolytica.pageview("/home")
    }
    // ... content
}

// Or a reusable utility
@Composable
fun TrackScreen(path: String, content: @Composable () -> Unit) {
    LaunchedEffect(path) { Nanolytica.pageview(path) }
    content()
}

// Usage
TrackScreen("/home") { HomeContent() }
```

## Custom events

```kotlin
// Simple event
Nanolytica.track("app_open")

// Event with props
Nanolytica.track("signup", mapOf("plan" to "pro", "source" to "pricing"))

// Event with revenue (summed in the Goals view)
Nanolytica.track("purchase", mapOf("plan" to "pro"), value = 49.99)
```

`track` throws `Nanolytica.Error` on validation failure — wrap in try/catch where needed:

```kotlin
try {
    Nanolytica.track("checkout", mapOf("item" to "widget"), value = 9.99)
} catch (e: Nanolytica.Error.InvalidEventName) {
    // log or ignore
}
```

## UTM campaign tracking

Extract UTM params from an intent URI on deep link or install referrer:

```kotlin
override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val uri = intent?.data ?: return
    Nanolytica.pageview("/home",
        utmSource   = uri.getQueryParameter("utm_source"),
        utmMedium   = uri.getQueryParameter("utm_medium"),
        utmCampaign = uri.getQueryParameter("utm_campaign"),
        utmContent  = uri.getQueryParameter("utm_content"),
        utmTerm     = uri.getQueryParameter("utm_term")
    )
}
```

For install referrer, use Google Play Referrer API and extract UTM parameters from the referrer string on first launch.

UTM data appears in the **Sources** tab of your dashboard.

## User-Agent format

The server parses `User-Agent` to populate the **App Versions** column. Use the canonical form:

```
AppName/X.Y.Z (Platform N; Device)
```

Example:

```kotlin
"MyApp/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE}; ${Build.MODEL})"
// "MyApp/2.1.0 (Android 14; Pixel 8)" → "MyApp 2.1.0" in the dashboard
```

Anything before the first space (with `/` → space) becomes the version string.

## Offline persistence

`persist()` writes the queue to `context.filesDir/nanolytica/queue.ndjson`. Next `init()` restores and drains it automatically — events survive process kills.

```kotlin
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner

class MyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Nanolytica.init(this, "site-uuid")

        ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                Nanolytica.persist()
            }
        })
    }
}
```

## Privacy and opt-out

```kotlin
// User declines analytics
Nanolytica.optOut()   // clears queue, stops all sends

// User grants consent later
Nanolytica.optIn()
Nanolytica.pageview("/home")  // resumes normally
```

Typical GDPR pattern:

```kotlin
fun applyConsentPreference(granted: Boolean) {
    if (granted) {
        Nanolytica.optIn()
    } else {
        Nanolytica.optOut()
        context.filesDir.resolve("nanolytica/queue.ndjson").delete()
    }
}
```

## Self-hosted instance

```kotlin
Nanolytica.init(context, "site-uuid", Nanolytica.Options(
    endpoint = "https://analytics.your-domain.com"
))
```

## Full API reference

### `Nanolytica.init(context: Context, siteId: String, options: Options)`

Initializes the client and starts the coroutine worker. Restores any persisted queue. Throws `IllegalArgumentException` if `siteId` is empty.

### `Nanolytica.pageview(path, referrer?, screenSize?, utmSource?, utmMedium?, utmCampaign?, utmContent?, utmTerm?)`

Records a pageview. All parameters except `path` are optional. No-op if `optOut()` was called.

| Parameter | Type | Description |
|---|---|---|
| `path` | `String` | Screen path, e.g. `/home` (≤ 2048 UTF-8 bytes) |
| `referrer` | `String?` | Previous URL |
| `screenSize` | `String?` | `WIDTHxHEIGHT`, e.g. `"1080x1920"` |
| `utmSource` | `String?` | UTM source |
| `utmMedium` | `String?` | UTM medium |
| `utmCampaign` | `String?` | UTM campaign |
| `utmContent` | `String?` | UTM content |
| `utmTerm` | `String?` | UTM term |

### `@Throws Nanolytica.track(name, props?, value?)`

Records a custom event. Throws `Nanolytica.Error` subclass on validation failure:

| Subclass | Condition |
|---|---|
| `Error.InvalidEventName` | Name empty, >64 UTF-8 bytes, or bad UTF-8 bytes |
| `Error.ReservedPrefix` | Name starts with `nanolytica_` |
| `Error.TooManyProps` | More than 10 props |
| `Error.InvalidPropKey` | Key empty, >64 UTF-8 bytes, or bad UTF-8 bytes |
| `Error.InvalidPropValue` | Value >256 UTF-8 bytes |

### `suspend Nanolytica.flush()`

Suspends until the in-memory queue is empty. Call from a coroutine:

```kotlin
lifecycleScope.launch {
    Nanolytica.flush()
}
```

### `Nanolytica.persist()`

Writes the queue to disk synchronously. Call from `ON_STOP` lifecycle event.

### `Nanolytica.setUserAgent(ua: String)`

Replaces the User-Agent for subsequent requests.

### `Nanolytica.optOut()` / `optIn()`

Toggles analytics globally.

## Validation rules

All validation runs locally before any network call:

| Field | Rule |
|---|---|
| `site_id` | Non-empty string |
| `path` | ≤ 2048 UTF-8 bytes |
| `referrer` | ≤ 2048 UTF-8 bytes |
| `event_name` | 1–64 UTF-8 bytes, `^[a-zA-Z0-9_-]+$`, not starting with `nanolytica_` |
| `props` keys | 1–64 UTF-8 bytes, `^[a-zA-Z0-9_-]+$` |
| `props` values | ≤ 256 UTF-8 bytes |
| `props` count | ≤ 10 pairs |

## Transport behavior

- Events queue in a `ConcurrentLinkedDeque`; a coroutine worker drains them one at a time.
- 408, 429, 5xx and network errors retry with 1 s / 2 s / 4 s backoff. Other 4xx errors drop the event.
- Full queue (size = `bufferSize`) drops the oldest to make room.
- Uses `HttpURLConnection` — no OkHttp runtime dependency.
- `INTERNET` permission is automatically merged from the library manifest.

## ProGuard / R8

No additional rules needed — `consumer-rules.pro` is bundled with the AAR and applied automatically.

## Troubleshooting

**Events not appearing in the dashboard**
- Verify the site UUID is correct and the site type is **Native App**.
- Ensure `init` is called before any `pageview`/`track` call.
- Check server logs for a 400 response — the body contains the validation error.

**App Versions shows "Other"**
- UA must be `AppName/X.Y.Z (...)`. Confirm the site is **Native App** type.

**Offline events not replaying**
- `persist()` must be called before the process is killed. Register a `ProcessLifecycleOwner` `ON_STOP` observer at launch.

**`init` throws**
- Check the UUID, positive buffer size, HTTP(S) endpoint and user-agent length.

**Rate limit (429)**
- Default server limit is 1000 events/min per site. Reduce call frequency or raise the server-side limit.

**`flush` must be called from a coroutine**
- It's a `suspend` function. Wrap with `lifecycleScope.launch { Nanolytica.flush() }` in an Activity/Fragment, or `GlobalScope.launch` in a one-shot scenario.

## Testing

Requires Android Gradle Plugin and the Android SDK:

```bash
gradle testDebugUnitTest
```

Unit tests (in `src/test/`) run on the JVM without an emulator.

## License

MIT

`flush(timeoutMillis = 15000)` waits for pending and in-flight send attempts and returns false on timeout or incomplete delivery. It does not confirm database insertion. Persisted queues are checked against the configured site and endpoint. Reinitialization clears pending memory events. Opt-out removes pending and saved events and stops further retries; requests already received cannot be recalled. No engagement or Web Vitals are measured automatically. Persisted events receive their server arrival time when replayed.
