package net.activitywatch.android.watcher

import org.junit.Assert.*
import org.junit.Test
import org.threeten.bp.Instant

class YandexExtractionTest {
    private val app = "com.yandex.searchapp"
    private fun node(id: String, text: String? = null, visible: Boolean = true, editing: Boolean = false,
                     pkg: String = app) = YandexNode("$pkg:id/$id", text, visible, editing)
    private fun address(text: String = "example.com") = node("bro_omnibar_address_url_view", text)

    @Test fun `Yandex app extracts toolbar URL and actual title`() {
        val page = parseYandexPage(app, listOf(address("https://example.com/a?q=x%20y"),
            node("bro_omnibox_collapsed_title", "Example Domain")))
        assertEquals(YandexPage("example.com/a?q=x%20y", "Example Domain", "ready"), page)
    }

    @Test fun `standalone Yandex browser uses its own namespace`() {
        val pkg = "com.yandex.browser"
        assertEquals("example.org", parseYandexPage(pkg,
            listOf(node("bro_omnibar_address_url_view", "example.org", pkg = pkg))).url)
    }

    @Test fun `unsupported packages and other package IDs are ignored`() {
        assertNull(parseYandexPage("com.other.browser", listOf(address())).url)
        assertNull(parseYandexPage(app, listOf(node("bro_omnibar_address_url_view", "example.org",
            pkg = "com.yandex.browser"))).url)
    }

    @Test fun `toolbar URL has priority over collapsed field irrespective of tree order`() {
        assertEquals("example.com", parseYandexPage(app, listOf(
            node("bro_common_omnibox_collapsed_text", "example.org"), address())).url)
    }

    @Test fun `collapsed field is a fallback when primary address is missing or invalid`() {
        assertEquals("example.org", parseYandexPage(app, listOf(address("Search here"),
            node("bro_common_omnibox_collapsed_text", "example.org"))).url)
    }

    @Test fun `page body and generic text never become URL or title`() {
        assertEquals(YandexPage(null, null, "no_url"), parseYandexPage(app, listOf(
            node("web_page_body", "https://example.com"),
            node("bro_omnibox_collapsed_title", "Example Domain"))))
    }

    @Test fun `both known visible private markers suppress URL and title`() {
        for (marker in YANDEX_PRIVATE_IDS) {
            assertEquals(YandexPage(null, null, "private"), parseYandexPage(app, listOf(
                address(), node("bro_omnibox_collapsed_title", "Example Domain"), node(marker))))
        }
    }

    @Test fun `hidden private control and new private tab menu action are not current mode`() {
        assertEquals("example.com", parseYandexPage(app, listOf(address(),
            node("bro_incognito_logo_button", visible = false),
            node("bro_menu_item_new_incognito_tab"))).url)
    }

    @Test fun `focused editable address fields suppress stale collapsed address`() {
        for (field in YANDEX_EDIT_IDS) {
            assertEquals(YandexPage(null, null, "editing"), parseYandexPage(app,
                listOf(address(), node(field, "private search query", editing = true))))
        }
    }

    @Test fun `unfocused editing field does not disable loaded page`() {
        assertEquals("example.com", parseYandexPage(app,
            listOf(address(), node("bro_common_omnibox_edit_text", "query"))).url)
    }

    @Test fun `invisible address is skipped`() {
        assertNull(parseYandexPage(app, listOf(node("bro_omnibar_address_url_view",
            "example.com", visible = false))).url)
    }

    @Test fun `domain and empty title are not duplicated as page title`() {
        for (title in listOf("example.com", "https://example.com", " ")) {
            assertNull(parseYandexPage(app, listOf(address(), node("bro_omnibox_collapsed_title", title))).title)
        }
    }

    @Test fun `URL parser preserves path query fragment encoding and port`() {
        assertEquals("example.com:8443/a?q=%D0%AF#x", parseYandexUrl("https://example.com:8443/a?q=%D0%AF#x"))
        assertEquals("example.com/a", parseYandexUrl(" HTTP://example.com/a "))
        assertEquals("localhost:5600", parseYandexUrl("localhost:5600"))
        assertEquals("[::1]:5600/a", parseYandexUrl("http://[::1]:5600/a"))
    }

    @Test fun `queries placeholders credentials and unsupported schemes are rejected`() {
        for (text in listOf(null, "", "Search or enter address", "cats", "cats and dogs.com", "example.com\npath",
            "https://user:password@example.com", "javascript:alert(1)", "about:blank", "file:///tmp/test",
            "ftp://example.com", "https://", "https://.example.com", "example..com", "https://example.com:bad")) {
            assertNull("Unexpected URL: $text", parseYandexUrl(text))
        }
    }

    @Test fun `leaving public page for private or editing state closes previous session only`() {
        for (blocked in listOf(node("bro_incognito_logo_button"),
            node("bro_common_omnibox_edit_text", "query", editing = true))) {
            var now = Instant.ofEpochSecond(100)
            val tracker = BrowserSessionTracker { now }
            tracker.handleUrl("example.com", app)
            tracker.handleWindowTitle("Example Domain")
            now = now.plusSeconds(5)
            val page = parseYandexPage(app, listOf(address(), blocked))
            val previous = tracker.handleUrl(page.url, if (page.url == null) null else app)!!
            assertEquals("example.com", previous.url)
            assertEquals(5L, previous.duration.seconds)
            assertNull(tracker.handleUrl(null, null))
            tracker.handleUrl("example.org", app)
            assertEquals("", tracker.handleUrl(null, null)!!.title)
        }
    }
}
