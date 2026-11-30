package net.activitywatch.android.watcher

import android.accessibilityservice.AccessibilityService
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import net.activitywatch.android.RustInterface
import org.json.JSONObject

private fun extractTextByViewId(event: AccessibilityEvent, viewId: String): String? {
    event.source?.let { source ->
        val nodes = source.findAccessibilityNodeInfosByViewId(viewId)
        try {
            return processExtractedText(nodes.firstOrNull()?.text?.toString())
        } finally {
            nodes.forEach { it.recycle() }
            source.recycle()
        }
    }
    return null
}

class WebWatcher : AccessibilityService() {

    // The toolbar is a sibling of the content area, so we search from the window root.
    // findAccessibilityNodeInfosByViewId requires "package:id/name" format and silently
    // rejects bare testTag names, so we traverse manually.
    private fun extractFirefoxUrl(event: AccessibilityEvent): String? {
        val root = rootInActiveWindow ?: return null
        try {
            val found = findNode(root) { it.viewIdResourceName == "ADDRESSBAR_URL_BOX" }
            val result = parseFirefoxAddressBarContentDescription(found?.contentDescription?.toString())
            if (found !== root) found?.recycle()
            return result
        } finally {
            root.recycle()
        }
    }

    private val TAG = "WebWatcher"
    private val bucket_id = "aw-watcher-android-web"
    private var lastYandexDiagnostic = 0L

    @Volatile private var ri : RustInterface? = null
    private var lastWindowId: Int? = null
    private val sessionTracker = BrowserSessionTracker()

    // heartbeat() blocks on the datastore worker for as long as it is busy. Calling it from
    // onAccessibilityEvent ran it on the service's main thread, the same pattern that caused
    // the createBucketHelper ANRs (aw-android#261). One thread keeps events in order.
    // The queue is bounded so a long datastore stall can't grow it without limit; past
    // MAX_PENDING_WRITES new events are dropped (and logged) rather than blocking this thread.
    private val writer = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        LinkedBlockingQueue(MAX_PENDING_WRITES),
        { r -> Thread(r, "WebWatcher-writer") },
        { _, executor ->
            if (!executor.isShutdown) Log.w(TAG, "Datastore stalled; dropping a browser event")
        },
    )

    // Applies stripProtocol uniformly to whatever extractor matched, so the logged url is
    // formatted identically no matter which browser/view-variant produced it.
    private fun extractUrl(packageName: String, event: AccessibilityEvent): String? = when (packageName) {
        "com.android.chrome" -> extractTextByViewId(event, "com.android.chrome:id/url_bar")
        "org.mozilla.firefox" ->
            // Compose toolbar (current)
            extractFirefoxUrl(event)
                // View-based toolbar (older Firefox versions)
                ?: extractTextByViewId(event, "org.mozilla.firefox:id/url_bar_title")
                ?: extractTextByViewId(event, "org.mozilla.firefox:id/mozac_browser_toolbar_url_view")
        "com.sec.android.app.sbrowser" ->
            extractTextByViewId(event, "com.sec.android.app.sbrowser:id/location_bar_edit_text")
                ?: extractTextByViewId(event, "com.sec.android.app.sbrowser:id/custom_tab_toolbar_url_bar_text")
        "com.opera.browser" ->
            extractTextByViewId(event, "com.opera.browser:id/url_field")
                ?: extractTextByViewId(event, "com.opera.browser:id/address_field")
        "com.microsoft.emmx" -> extractTextByViewId(event, "com.microsoft.emmx:id/url_bar")
        else -> null
    }?.let(stripProtocol)

    private fun extractYandexPage(packageName: String): YandexPage {
        val root = rootInActiveWindow ?: return YandexPage(null, null, "no_root")
        try {
            if (root.packageName?.toString() != packageName) return YandexPage(null, null, "window_changed")
            val nodes = mutableListOf<YandexNode>()
            val wanted = YANDEX_URL_IDS.toSet() + YANDEX_PRIVATE_IDS + YANDEX_EDIT_IDS + "bro_omnibox_collapsed_title"
            var truncated = false
            forEachNode(root, onLimit = { truncated = true }) { node, _ ->
                val id = node.viewIdResourceName.orEmpty()
                if (id.startsWith("$packageName:id/") && id.substringAfter(":id/") in wanted) {
                    nodes.add(YandexNode(id, node.text?.toString(), node.isVisibleToUser, node.isEditable && node.isFocused))
                }
            }
            // An incomplete tree may have hidden a private-mode marker; skip this sample.
            if (truncated) return YandexPage(null, null, "tree_limit")
            return parseYandexPage(packageName, nodes)
        } finally { root.recycle() }
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Creating WebWatcher")
        // createBucketHelper() blocks on the datastore worker. Doing that on the
        // accessibility service's main thread produced "Executing service
        // WebWatcher" ANRs whenever the worker was busy (aw-android#261), so
        // initialize off the main thread; events arriving earlier are dropped by
        // the null-safe ri?. calls, same as MediaWatcher.
        thread(name = "WebWatcher-init") {
            try {
                ri = RustInterface(applicationContext).also { it.createBucketHelper(bucket_id, "web.tab.current") }
            } catch (ex: Throwable) {
                // Catch Throwable (not just Exception) because System.loadLibrary() throws
                // UnsatisfiedLinkError (an Error subclass) when the native library is missing.
                Log.e(TAG, "Failed to initialize RustInterface: ${ex.message}")
            }
        }
    }

    // TODO: This method is called very often, which might affect performance. Future optimizations needed.
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (shouldIgnoreEvent(event)) {
            return
        }

        val packageName = event.packageName?.toString()
        val isKnownBrowser = packageName != null && packageName in KNOWN_BROWSER_PACKAGES

        val windowChanged = windowChanged(event.windowId)
        lastWindowId = event.windowId

        if (!isKnownBrowser) {
            // for some browsers like Firefox event.packageName can be null (no extractor matched)
            // but we are still on the same window
            if (windowChanged) {
                Log.i(TAG, "Window changed away from a tracked browser (new package: $packageName); ending session")
                handleUrl(null, newBrowser = null)
            }

            return
        }

        if (packageName in YANDEX_PACKAGES) {
            val page = try {
                extractYandexPage(packageName!!)
            } catch (_: Exception) {
                // Nodes may become stale while the active window changes. Never log node text.
                YandexPage(null, null, "unavailable")
            }
            // A missing address, editing, or a private marker ends the previous public session.
            handleUrl(page.url, if (page.url != null) packageName else null)
            page.title?.let { handleWindowTitle(it) }
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastYandexDiagnostic >= 60_000L) {
                Log.i(TAG, "Yandex extraction: status=${page.status}, hasUrl=${page.url != null}, hasTitle=${page.title != null}")
                lastYandexDiagnostic = now
            }
            return
        }

        try {
            event.source?.let { source ->
                try {
                    val browser = packageName!!
                    val newUrl = extractUrl(browser, event)

                    if (newUrl == null) {
                        logMissingAddress()
                    } else {
                        handleUrl(newUrl, newBrowser = browser)
                    }
                    findWebView(source)?.let { webView ->
                        handleWindowTitle(webView.text.toString())
                        if (webView !== source) webView.recycle()
                    }
                } finally {
                    source.recycle()
                }
            }
        } catch(ex : Exception) {
            Log.e(TAG, ex.message ?: ex.toString())
        }
    }

    private fun windowChanged(windowId: Int): Boolean = windowId != lastWindowId

    private fun shouldIgnoreEvent(event: AccessibilityEvent) =
        event.packageName == "com.android.systemui"

    // TODO(maintainer): this never finds a match for Firefox, so its page title is never
    // captured (logged events show title:""). Confirmed live on-device (2026-07-01, Fenix,
    // GeckoView content): dumping the full accessibility tree of rootInActiveWindow while a
    // real page was loaded showed `browserLayout` has exactly 3 children - a ComposeView
    // (whose only child had zero further descendants), an unexplained childless node with a
    // null className, and the toolbar (composable_toolbar, which is where ADDRESSBAR_URL_BOX
    // lives - see extractFirefoxUrl above). The page content is not a descendant of this
    // window's root at all, so no restructuring of findWebView's search root will find it.
    // GeckoView most likely exposes its content as a *separate* accessibility window rather
    // than as nodes within this one. Fixing this needs AccessibilityService#getWindows() to
    // be enumerated to find the window that hosts GeckoView's content (if any - it's also
    // possible the title isn't exposed as an accessibility node at all, e.g. only via a
    // window title property), which is a bigger change than this function's shape allows for.
    private fun findWebView(info: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        findNode(info) { it.className == "android.webkit.WebView" && it.text != null }

    private fun logMissingAddress() {
        // Never dump accessibility text, addresses, or page contents into system logs.
        Log.d(TAG, "Address unavailable for a supported browser")
    }

    private fun handleUrl(newUrl : String?, newBrowser: String?) {
        newUrl?.let { Log.d(TAG, "Browser address extracted") }
        sessionTracker.handleUrl(newUrl, newBrowser)?.let { logBrowserEvent(it) }
    }

    private fun handleWindowTitle(newWindowTitle: String) {
        if (sessionTracker.handleWindowTitle(newWindowTitle)) {
            Log.d(TAG, "Browser title extracted")
        }
    }

    private fun logBrowserEvent(session: CompletedBrowserSession) {
        val data = JSONObject()
            .put("url", session.url)
            .put("browser", session.browser)
            .put("title", session.title)
            .put("audible", false) // TODO
            .put("incognito", false) // TODO

        Log.i(TAG, "Browser event queued: hasUrl=${session.url.isNotEmpty()}, hasTitle=${session.title.isNotEmpty()}")
        writer.execute {
            ri?.heartbeatHelper(bucket_id, session.start, session.duration.seconds.toDouble(), data, 1.0)
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        // Lets already-queued events finish writing.
        writer.shutdown()
        super.onDestroy()
    }

    companion object {
        // Each queued write is one completed page visit, so this covers a long stall.
        private const val MAX_PENDING_WRITES = 256

        internal val KNOWN_BROWSER_PACKAGES = setOf(
            "com.android.chrome",
            "com.yandex.searchapp",
            "com.yandex.browser",
            "org.mozilla.firefox",
            "com.sec.android.app.sbrowser",
            "com.opera.browser",
            "com.microsoft.emmx"
        )
    }
}
