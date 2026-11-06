package com.fsaint.androidagent

import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.model.ToolResult
import com.fsaint.androidagent.model.VerificationState
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.net.SocketTimeoutException
import java.util.ArrayDeque

/** Bounded, read-only browser operations for the agent. */
class BrowserTools(
    private val maxBytes: Int = 512 * 1024,
    private val resolve: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    init { require(maxBytes in 1..4 * 1024 * 1024) }

    private val history = ArrayDeque<Page>()
    private var current: Page? = null

    @Synchronized
    fun open(call: ToolCall): ToolResult<Any> {
        val uri = safeUri(call.arguments["url"].orEmpty())
            ?: return failure(ToolError.SCOPE_DENIED, "Provide an absolute HTTPS URL without embedded credentials.")
        return fetch(uri, search = false)
    }

    @Synchronized
    fun search(call: ToolCall): ToolResult<Any> {
        val query = call.arguments["query"].orEmpty().trim()
        if (query.isEmpty()) return failure(ToolError.NOT_FOUND, "A nonempty search query is required.")
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        return fetch(URI("https://www.bing.com/search?format=rss&q=$encoded"), search = true)
    }

    private fun fetch(initial: URI, search: Boolean): ToolResult<Any> {
        var uri = initial
        val deadline = System.nanoTime() + 45_000_000_000L
        val visited = mutableSetOf<URI>()
        for (redirects in 0..5) {
            if (!visited.add(uri)) return failure(ToolError.NETWORK_ERROR, "The page has a redirect loop.")
            val addresses = runCatching { resolve(uri.host) }.getOrNull()
                ?: return failure(ToolError.NETWORK_ERROR, "Could not resolve ${uri.host}. Check the address or connectivity.", true)
            if (addresses.isEmpty() || !addresses.all(::isPublicAddress)) {
                return failure(ToolError.SCOPE_DENIED, PRIVATE_ADDRESS_MESSAGE)
            }
            var connection: HttpURLConnection? = null
            try {
                val active = connect(uri.toURL()).also { connection = it }
                active.requestMethod = "GET"
                active.connectTimeout = minOf(15_000, remainingMillis(deadline))
                active.readTimeout = minOf(30_000, remainingMillis(deadline))
                active.instanceFollowRedirects = false
                active.setRequestProperty("User-Agent", "DarkLord/0.1 (Android; read-only browser)")
                active.setRequestProperty("Accept", "text/html,application/rss+xml,application/xml,text/plain;q=0.9,*/*;q=0.1")
                active.setRequestProperty("Accept-Encoding", "identity")
                val status = active.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    if (redirects == 5) return failure(ToolError.NETWORK_ERROR, "The page exceeded the five redirect limit.")
                    val location = active.getHeaderField("Location")
                        ?: return failure(ToolError.NETWORK_ERROR, "HTTP $status redirect is missing its Location header.")
                    val resolved = runCatching { uri.resolve(location) }.getOrNull()
                    uri = resolved?.let { safeUri(it.toString()) }
                        ?: return failure(ToolError.SCOPE_DENIED, "Redirect rejected: destination must be HTTPS without embedded credentials.")
                    continue
                }
                if (status !in 200..299) {
                    val guidance = when (status) {
                        401, 403 -> "The site requires access or blocked this request. Try another public source."
                        404, 410 -> "The page was not found. Check the URL or search for another source."
                        429 -> "The site rate limited this request. Try again later or use another source."
                        in 500..599 -> "The site is temporarily unavailable. Try again or use another source."
                        else -> "The site did not return a readable page. Try another source."
                    }
                    return ToolResult(false, mapOf("url" to uri.toString(), "status" to status, "message" to "HTTP $status. $guidance"),
                        ToolError.NETWORK_ERROR, recoverable = status == 408 || status == 429 || status in 500..599)
                }
                val bytes = ByteArrayOutputStream()
                active.inputStream.use { stream ->
                    val buffer = ByteArray(8192)
                    while (bytes.size() <= maxBytes) {
                        active.readTimeout = minOf(30_000, remainingMillis(deadline))
                        val count = stream.read(buffer, 0, minOf(buffer.size, maxBytes + 1 - bytes.size()))
                        if (count < 0) break
                        bytes.write(buffer, 0, count)
                    }
                }
                val truncated = bytes.size() > maxBytes
                val contentType = active.getHeaderField("Content-Type").orEmpty()
                val charsetName = Regex("(?i)charset=[\"']?([^;\\s\"']+)").find(contentType)?.groupValues?.get(1)
                val charset = runCatching { charsetName?.let { charset(it) } }.getOrNull() ?: Charsets.UTF_8
                val html = String(bytes.toByteArray(), 0, minOf(bytes.size(), maxBytes), charset)
                if (search && !html.contains(Regex("(?i)<rss[\\s>]"))) {
                    return failure(ToolError.NETWORK_ERROR, "The search provider returned an unreadable response or challenge. Try opening a known public source.")
                }
                val page = if (search) searchPage(uri, html, truncated)
                    else Page(uri.toString(), htmlToText(html), extractLinks(uri, html), truncated)
                current?.let(history::addLast)
                current = page
                return ToolResult(true, page, verification = VerificationState.VERIFIED)
            } catch (_: SocketTimeoutException) {
                return failure(ToolError.TIMEOUT, "Page download timed out. Try again or use another source.", true)
            } catch (_: Exception) {
                return failure(ToolError.NETWORK_ERROR, "Could not connect to ${uri.host} or read its HTTPS response. Check connectivity or try another source.", true)
            } finally {
                connection?.disconnect()
            }
        }
        return failure(ToolError.NETWORK_ERROR, "The page exceeded the redirect limit.")
    }

    private fun remainingMillis(deadline: Long): Int {
        val remaining = (deadline - System.nanoTime()) / 1_000_000L
        if (remaining <= 0) throw SocketTimeoutException("Browser time budget exhausted")
        return remaining.toInt()
    }

    private fun safeUri(raw: String): URI? = runCatching { URI(raw) }.getOrNull()?.takeIf {
        it.scheme.equals("https", ignoreCase = true) && !it.host.isNullOrBlank() && it.rawUserInfo == null
    }?.let { URI(it.toASCIIString().substringBefore('#')) }

    private fun failure(error: ToolError, message: String, recoverable: Boolean = false): ToolResult<Any> =
        ToolResult(false, mapOf("message" to message), error, recoverable)

    @Synchronized fun read(): ToolResult<Any> = current?.let { ToolResult(true, it, verification = VerificationState.VERIFIED) }
        ?: ToolResult(false, error = ToolError.NOT_FOUND)

    @Synchronized fun back(): ToolResult<Any> {
        if (history.isEmpty()) return ToolResult(false, error = ToolError.NOT_FOUND)
        val page = history.removeLast().also { current = it }
        return ToolResult(true, page, verification = VerificationState.VERIFIED)
    }

    fun handlers(): Map<String, suspend (ToolCall) -> ToolResult<Any>> = mapOf(
        "browser.open" to { call -> open(call) },
        "browser.search" to { call -> search(call) },
        "browser.read" to { read() },
        "browser.back" to { back() },
    )

    private fun htmlToText(html: String): String = decodeEntities(html
        .replace(Regex("(?is)<script.*?</script>|<style.*?</style>"), " ")
        .replace(Regex("(?is)<[^>]+>"), " "))
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun decodeEntities(text: String): String = text
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&apos;", "'").replace("&nbsp;", " ")
        .replace(Regex("&#(x[0-9a-fA-F]+|[0-9]+);")) { match ->
            val raw = match.groupValues[1]
            runCatching {
                String(Character.toChars(if (raw.startsWith("x")) raw.drop(1).toInt(16) else raw.toInt()))
            }.getOrDefault(match.value)
        }.replace("&amp;", "&")

    private fun extractLinks(base: URI, html: String): List<String> =
        Regex("(?i)href\\s*=\\s*[\"']([^\"']+)").findAll(html)
            .mapNotNull { runCatching { base.resolve(decodeEntities(it.groupValues[1])) }.getOrNull() }
            .mapNotNull { safeUri(it.toString())?.toString() }.distinct().take(50).toList()

    private fun searchPage(uri: URI, xml: String, truncated: Boolean): Page {
        val items = Regex("(?is)<item>(.*?)</item>").findAll(xml).take(20).map { it.groupValues[1] }.toList()
        fun field(item: String, tag: String) = Regex("(?is)<$tag>(.*?)</$tag>").find(item)?.groupValues?.get(1).orEmpty()
        val links = items.mapNotNull { safeUri(decodeEntities(field(it, "link")))?.toString() }.distinct()
        val text = items.joinToString("\n\n") {
            "${htmlToText(field(it, "title"))}\n${decodeEntities(field(it, "link"))}\n${htmlToText(field(it, "description"))}"
        }.ifBlank { if (truncated) "Search response was truncated before results were available." else "No search results found." }
        return Page(uri.toString(), text, links, truncated)
    }

    data class Page(val url: String, val text: String, val links: List<String>, val truncated: Boolean = false)
}

private const val PRIVATE_ADDRESS_MESSAGE = "Private network addresses are not reachable from the browser tool."

/** True only for globally routable unicast addresses; blocks loopback, LAN, link-local and tailnet ranges. */
internal fun isPublicAddress(address: InetAddress): Boolean {
    if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address.map { it.toInt() and 0xff }
    return if (address is Inet4Address) {
        bytes[0] != 0 && !(bytes[0] == 100 && bytes[1] in 64..127)
    } else {
        (bytes[0] and 0xfe) != 0xfc
    }
}
