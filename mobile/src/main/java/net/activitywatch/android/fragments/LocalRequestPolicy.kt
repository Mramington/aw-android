package net.activitywatch.android.fragments

import java.net.URI

internal fun isAllowedLocalRequest(url: String, serverPort: Int): Boolean {
    val uri = try { URI(url) } catch (_: Exception) { return false }
    return uri.scheme == "http" && uri.rawUserInfo == null && uri.port == serverPort &&
        uri.host?.lowercase() in setOf("localhost", "127.0.0.1", "[::1]", "::1")
}
