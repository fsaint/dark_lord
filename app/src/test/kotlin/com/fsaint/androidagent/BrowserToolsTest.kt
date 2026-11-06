package com.fsaint.androidagent

import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNotNull
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.test.runTest

class BrowserToolsTest {
    @Test
    fun queryNavigationFollowsRelativeRedirectAndKeepsFinalPageHistory() {
        val visited = mutableListOf<String>()
        val browser = BrowserTools(resolve = PUBLIC, connect = { url ->
            visited += url.toString()
            when (url.path) {
                "/start" -> response(url, 302, location = "/results?q=a%20b")
                "/results" -> response(url, 200, "<p>Found it</p><a href='/details?x=1&amp;y=2'>Details</a>")
                else -> response(url, 200, "Next page")
            }
        })
        val result = browser.open(ToolCall("browser.open", mapOf("url" to "https://example.com/start?q=test#top")))
        assertTrue(result.success)
        val page = result.payload as BrowserTools.Page
        assertEquals("https://example.com/results?q=a%20b", page.url)
        assertTrue(page.text.contains("Found it"))
        assertEquals(listOf("https://example.com/details?x=1&y=2"), page.links)
        assertEquals(2, visited.size)
        browser.open(ToolCall("browser.open", mapOf("url" to "https://example.com/next")))
        assertEquals(page, browser.back().payload)
    }

    @Test
    fun redirectsRejectUnsafeDestinationsBeforeConnecting() {
        for (target in listOf("http://example.com/", "https://user:pass@example.com/", "https:///missing-host", "file:///etc/passwd")) {
            var connections = 0
            val browser = BrowserTools(resolve = PUBLIC, connect = { url ->
                connections++
                response(url, 302, location = target)
            })
            val result = browser.open(ToolCall("browser.open", mapOf("url" to "https://example.com/start")))
            assertEquals(ToolError.SCOPE_DENIED, result.error, target)
            assertFalse(result.recoverable)
            assertEquals(1, connections, target)
        }
    }

    @Test
    fun redirectLoopsStopWithAnActionableFailure() {
        var connections = 0
        val browser = BrowserTools(resolve = PUBLIC, connect = { url ->
            connections++
            response(url, 302, location = "/again")
        })
        val result = browser.open(ToolCall("browser.open", mapOf("url" to "https://example.com/start")))
        assertFalse(result.success)
        assertFalse(result.recoverable)
        assertTrue(connections in 2..6)
        assertTrue(result.payload.toString().contains("redirect", ignoreCase = true))
    }

    @Test
    fun redirectsAreBoundedEvenWithoutALoop() {
        var connections = 0
        val browser = BrowserTools(resolve = PUBLIC, connect = { url ->
            connections++
            response(url, 307, location = "/hop$connections")
        })
        val result = browser.open(ToolCall("browser.open", mapOf("url" to "https://example.com/start")))
        assertFalse(result.success)
        assertFalse(result.recoverable)
        assertEquals(6, connections)
        assertTrue(result.payload.toString().contains("redirect limit"))
    }

    @Test
    fun safeFirstRedirectDoesNotAuthorizeAnUnsafeSecondRedirect() {
        var connections = 0
        val browser = BrowserTools(resolve = PUBLIC, connect = { url ->
            connections++
            response(url, 308, location = if (connections == 1) "/safe" else "http://example.com/unsafe")
        })
        val result = browser.open(ToolCall("browser.open", mapOf("url" to "https://example.com/start")))
        assertEquals(ToolError.SCOPE_DENIED, result.error)
        assertEquals(2, connections)
    }

    @Test
    fun responseLimitCountsBytesInsteadOfCharactersAndDisconnects() {
        val connection = response(URL("https://example.com"), 200, "é".repeat(50))
        val browser = BrowserTools(maxBytes = 10, resolve = PUBLIC, connect = { connection })
        val result = browser.open(ToolCall("browser.open", mapOf("url" to "https://example.com")))
        assertTrue(result.success)
        assertEquals("é".repeat(5), (result.payload as BrowserTools.Page).text)
        assertTrue((result.payload as BrowserTools.Page).truncated)
        assertTrue(connection.disconnected)
    }

    @Test
    fun permanentHttpFailuresAreNotRecoverableButTransientFailuresAre() {
        for (status in listOf(404, 403, 429, 503)) {
            val browser = BrowserTools(resolve = PUBLIC, connect = { response(it, status) })
            val result = browser.open(ToolCall("browser.open", mapOf("url" to "https://example.com")))
            assertFalse(result.success)
            assertEquals(status in listOf(429, 503), result.recoverable)
            assertTrue(result.payload.toString().contains(status.toString()))
        }
    }

    @Test
    fun publicSearchEncodesQueryAndReturnsResultTitlesSnippetsAndLinks() = runTest {
        var requested: URL? = null
        val browser = BrowserTools(resolve = PUBLIC, connect = { url ->
            requested = url
            response(url, 200, """<rss><channel><title>Search</title><item><title>Kotlin &amp; Android</title><link>https://developer.android.com/kotlin?x=1&amp;y=2</link><description>Build Android apps.</description></item></channel></rss>""")
        })
        val search = assertNotNull(browser.handlers()["browser.search"])
        val result = search(ToolCall("browser.search", mapOf("query" to "Kotlin & Android")))
        assertTrue(result.success)
        assertEquals("https", requested?.protocol)
        assertTrue(requested?.query.orEmpty().contains("q=Kotlin+%26+Android"))
        val page = result.payload as BrowserTools.Page
        assertTrue(page.text.contains("Kotlin & Android"))
        assertTrue(page.text.contains("Build Android apps."))
        assertEquals(listOf("https://developer.android.com/kotlin?x=1&y=2"), page.links)
        assertEquals(page, browser.read().payload)
    }

    @Test
    fun blankSearchDoesNotConnect() = runTest {
        val browser = BrowserTools(resolve = PUBLIC, connect = { error("Blank search must not connect") })
        val search = assertNotNull(browser.handlers()["browser.search"])
        val result = search(ToolCall("browser.search", mapOf("query" to "  ")))
        assertFalse(result.success)
        assertTrue(result.payload.toString().contains("query"))
    }

    private fun response(url: URL, status: Int, body: String = "", location: String? = null) =
        object : HttpURLConnection(url) {
            var disconnected = false
            override fun getResponseCode() = status
            override fun getHeaderField(name: String?) = if (name.equals("Location", true)) location else null
            override fun getInputStream() = ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
            override fun connect() = Unit
            override fun disconnect() { disconnected = true }
            override fun usingProxy() = false
        }

    @Test
    fun rejectsNonHttpsAndCredentialBearingUrls() {
        val browser = BrowserTools(resolve = PUBLIC)

        assertEquals(ToolError.SCOPE_DENIED, browser.open(ToolCall("browser.open", mapOf("url" to "http://example.com"))).error)
        assertEquals(ToolError.SCOPE_DENIED, browser.open(ToolCall("browser.open", mapOf("url" to "https://user:pass@example.com"))).error)
    }

    @Test
    fun readAndBackRequireAnOpenedPage() {
        val browser = BrowserTools(resolve = PUBLIC)

        assertFalse(browser.read().success)
        assertEquals(ToolError.NOT_FOUND, browser.back().error)
    }

    @Test
    fun isPublicAddressRejectsLocalPrivateAndTailnetRanges() {
        listOf("127.0.0.1", "10.1.2.3", "192.168.1.1", "172.16.0.1", "169.254.1.1", "100.100.100.100", "0.0.0.0", "::1", "fd00::1", "fe80::1", "::ffff:10.0.0.1")
            .forEach { assertFalse(isPublicAddress(java.net.InetAddress.getByName(it)), it) }
        assertTrue(isPublicAddress(java.net.InetAddress.getByName("93.184.216.34")))
    }

    @Test
    fun privateHostIsRefusedBeforeConnecting() {
        val browser = BrowserTools(resolve = { listOf(java.net.InetAddress.getByName("192.168.1.10")) }, connect = { error("must not connect") })

        val result = browser.open(ToolCall("browser.open", mapOf("url" to "https://router.local/")))

        assertEquals(ToolError.SCOPE_DENIED, result.error)
        assertEquals("Private network addresses are not reachable from the browser tool.", (result.payload as Map<*, *>)["message"])
    }

    @Test
    fun redirectToPrivateHostIsRefused() {
        val connected = mutableListOf<String>()
        val browser = BrowserTools(
            resolve = { host -> listOf(java.net.InetAddress.getByName(if (host == "internal.example") "100.64.0.5" else "93.184.216.34")) },
            connect = { url -> connected += url.host; response(url, 302, location = "https://internal.example/admin") },
        )

        val result = browser.open(ToolCall("browser.open", mapOf("url" to "https://public.example/")))

        assertEquals(ToolError.SCOPE_DENIED, result.error)
        assertEquals(listOf("public.example"), connected)
    }

    private companion object {
        val PUBLIC: (String) -> List<java.net.InetAddress> = { listOf(java.net.InetAddress.getByName("93.184.216.34")) }
    }
}
