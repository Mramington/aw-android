package net.activitywatch.android.watcher

import java.net.URI

internal val YANDEX_PACKAGES = setOf("com.yandex.searchapp", "com.yandex.browser")
internal val YANDEX_URL_IDS = listOf("bro_omnibar_address_url_view", "bro_common_omnibox_collapsed_text")
internal val YANDEX_PRIVATE_IDS = setOf("bro_incognito_logo_button", "bnt_incognito_logo_button")
internal val YANDEX_EDIT_IDS = setOf("bro_common_omnibox_edit_text", "bro_omnibox_active_bar_field")
internal data class YandexNode(val id: String, val text: String?, val visible: Boolean = true, val editing: Boolean = false)
internal data class YandexPage(val url: String?, val title: String?, val status: String)

// Only native toolbar IDs from the installed APKs are considered. No page-body fallback.
internal fun parseYandexPage(pkg: String, nodes: List<YandexNode>): YandexPage {
    if (pkg !in YANDEX_PACKAGES) return YandexPage(null, null, "unsupported")
    val visible = nodes.filter { it.visible && it.id.startsWith("$pkg:id/") }
    fun name(n: YandexNode) = n.id.substringAfter(":id/")
    if (visible.any { name(it) in YANDEX_PRIVATE_IDS }) return YandexPage(null, null, "private")
    if (visible.any { name(it) in YANDEX_EDIT_IDS && it.editing }) return YandexPage(null, null, "editing")
    val url = YANDEX_URL_IDS.asSequence().flatMap { id -> visible.asSequence().filter { name(it) == id } }
        .mapNotNull { parseYandexUrl(it.text) }.firstOrNull()
        ?: return YandexPage(null, null, "no_url")
    // Yandex sometimes renders the address as a title: do not duplicate that as a page title.
    val title = visible.firstOrNull { name(it) == "bro_omnibox_collapsed_title" }?.text?.trim()
        ?.takeIf { it.isNotEmpty() && parseYandexUrl(it) == null }
    return YandexPage(url, title, "ready")
}

internal fun parseYandexUrl(raw: String?): String? {
    val s = raw?.trim()?.takeIf { it.isNotEmpty() && it.none { c -> c.isWhitespace() || c.isISOControl() } } ?: return null
    val candidate = if (s.startsWith("http://", true) || s.startsWith("https://", true)) s else "https://$s"
    val uri = try { URI(candidate) } catch (_: Exception) { return null }
    if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.rawUserInfo != null) return null
    val host = uri.host ?: return null
    if (host != "localhost" && !host.contains('.') && !host.contains(':')) return null
    if (host.startsWith('.') || host.endsWith('.') || host.contains("..")) return null
    // Preserve encoding/path/query; match the existing ActivityWatch scheme-free format.
    return candidate.substringAfter("://")
}
