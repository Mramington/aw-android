package net.activitywatch.android.fragments

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalRequestPolicyTest {
    @Test fun allowsOnlyTheEmbeddedServer() {
        for (url in listOf("http://127.0.0.1:5600/", "http://localhost:5600/api/0/info", "http://[::1]:5600/")) {
            assertTrue(url, isAllowedLocalRequest(url, 5600))
        }
    }
    @Test fun rejectsRemoteAndAlternativeDestinations() {
        for (url in listOf("https://api.openai.com/v1/chat/completions", "https://api.github.com/", "http://192.168.1.1:5600/", "http://localhost:1234/", "http://localhost/", "http://localhost.evil:5600/", "http://user@localhost:5600/", "file:///data/", "not a url")) {
            assertFalse(url, isAllowedLocalRequest(url, 5600))
        }
    }
}
