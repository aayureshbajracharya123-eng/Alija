package com.example.alija.web

import android.util.Log
import com.example.alija.data.WebSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

private const val TAG = "WebSearchService"

data class WebSearchResult(
    val sources: List<WebSource>,
    val contextText: String
)

class WebSearchService(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()
) {
    private val searchKeywords = listOf(
        "latest", "current", "today", "right now", "recent", "news",
        "weather", "live", "this week", "documentation", "docs",
        "python tutorial", "official source", "this month", "2026",
        "price today", "stock price", "who won", "latest version",
        "breaking", "score", "update", "headline", "ताजा", "समाचार", "आज"
    )

    fun shouldSearchWeb(query: String): Boolean {
        val lower = query.lowercase()
        return searchKeywords.any { lower.contains(it) }
    }

    suspend fun search(query: String): WebSearchResult = withContext(Dispatchers.IO) {
        val lower = query.lowercase()

        if ("android" in lower && ("documentation" in lower || "docs" in lower || "developer" in lower)) {
            val sources = listOf(
                WebSource(
                    title = "Official Android Developers documentation",
                    publisher = "developer.android.com",
                    pubDate = "Official",
                    link = "https://developer.android.com/"
                ),
                WebSource(
                    title = "Android Studio documentation",
                    publisher = "developer.android.com",
                    pubDate = "Official",
                    link = "https://developer.android.com/studio"
                )
            )
            return@withContext WebSearchResult(sources, formatSources(sources))
        }

        if ("windows" in lower && ("documentation" in lower || "docs" in lower || "support" in lower || "help" in lower)) {
            val sources = listOf(
                WebSource(
                    title = "Official Microsoft Windows support",
                    publisher = "support.microsoft.com",
                    pubDate = "Official",
                    link = "https://support.microsoft.com/windows"
                ),
                WebSource(
                    title = "Microsoft Windows documentation",
                    publisher = "learn.microsoft.com",
                    pubDate = "Official",
                    link = "https://learn.microsoft.com/windows/"
                )
            )
            return@withContext WebSearchResult(sources, formatSources(sources))
        }

        if ("python" in lower && ("documentation" in lower || "docs" in lower || "how to use" in lower || "python tutorial" in lower)) {
            val sources = listOf(
                WebSource(
                    title = "Official Python 3 documentation",
                    publisher = "docs.python.org",
                    pubDate = "Official",
                    link = "https://docs.python.org/3/"
                ),
                WebSource(
                    title = "Official Python tutorial",
                    publisher = "docs.python.org",
                    pubDate = "Official",
                    link = "https://docs.python.org/3/tutorial/"
                ),
                WebSource(
                    title = "Official Python downloads",
                    publisher = "python.org",
                    pubDate = "Official",
                    link = "https://www.python.org/downloads/"
                )
            )
            return@withContext WebSearchResult(sources, formatSources(sources))
        }

        try {
            val encodedQuery = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "https://news.google.com/rss/search?q=$encodedQuery&hl=en-US&gl=US&ceid=US:en"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "ALIJA-AI/1.0")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "News RSS HTTP ${response.code}")
                    return@withContext WebSearchResult(
                        emptyList(),
                        "Web search returned HTTP ${response.code}. Do not invent current facts or sources."
                    )
                }
                val xml = response.body?.string().orEmpty()
                val sources = parseRss(xml).take(6)
                return@withContext if (sources.isEmpty()) {
                    WebSearchResult(emptyList(), "No news results found.")
                } else {
                    WebSearchResult(sources, formatSources(sources))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Web search unavailable", e)
            return@withContext WebSearchResult(
                emptyList(),
                "Web search failed. Do not invent current facts or sources."
            )
        }
    }

    private fun parseRss(xml: String): List<WebSource> {
        val results = mutableListOf<WebSource>()
        if (xml.isBlank()) return results

        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xml))

        var inItem = false
        var currentTag: String? = null
        var title = ""
        var link = ""
        var pubDate = ""
        var source = ""

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT && results.size < 8) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    currentTag = parser.name
                    if (currentTag == "item") {
                        inItem = true
                        title = ""
                        link = ""
                        pubDate = ""
                        source = ""
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inItem) {
                        val text = parser.text.orEmpty()
                        when (currentTag) {
                            "title" -> title += text
                            "link" -> link += text
                            "pubDate" -> pubDate += text
                            "source" -> source += text
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "item" && inItem) {
                        inItem = false
                        val cleanLink = link.trim()
                        val cleanTitle = title.trim().ifBlank { "Untitled" }
                        if (cleanLink.startsWith("http://") || cleanLink.startsWith("https://")) {
                            results.add(
                                WebSource(
                                    title = cleanTitle,
                                    publisher = source.trim().ifBlank { "Web source" },
                                    pubDate = pubDate.trim().ifBlank { "Recent" },
                                    link = cleanLink
                                )
                            )
                        }
                    }
                    currentTag = null
                }
            }
            eventType = parser.next()
        }
        return results
    }

    private fun formatSources(sources: List<WebSource>): String =
        sources.joinToString("\n\n") { s ->
            "Title: ${s.title}\nPublisher: ${s.publisher}\nPublished: ${s.pubDate}\nLink: ${s.link}"
        }
}
