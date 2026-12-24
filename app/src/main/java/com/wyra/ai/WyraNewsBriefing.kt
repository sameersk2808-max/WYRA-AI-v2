package com.wyra.ai

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Personal daily news reader. Filters RSS headlines to yesterday in India time. */
object WyraNewsBriefing {
    private data class Story(val title: String, val source: String, val publishedAt: Date, val category: String)

    fun fetchYesterday(): String {
        val zone = TimeZone.getTimeZone("Asia/Kolkata")
        val yesterday = Calendar.getInstance(zone).apply { add(Calendar.DAY_OF_YEAR, -1) }
        val dayStart = Calendar.getInstance(zone).apply {
            time = yesterday.time
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val dayEnd = dayStart + 24L * 60L * 60L * 1000L

        val searches = listOf(
            "India OR Telangana" to "India",
            "World news" to "World",
            "India sports" to "Sports",
            "India technology" to "Technology",
            "India business" to "Business"
        )
        val stories = mutableListOf<Story>()

        for ((query, category) in searches) {
            val encoded = URLEncoder.encode("$query when:2d", "UTF-8")
            val url = URL("https://news.google.com/rss/search?q=$encoded&hl=en-IN&gl=IN&ceid=IN:en")
            val connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 15000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "WYRA-Personal-News-Reader/1.0")
            }
            try {
                connection.inputStream.use { input ->
                    val parser = Xml.newPullParser()
                    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                    parser.setInput(input, "UTF-8")
                    var event = parser.eventType
                    var inItem = false
                    var title = ""
                    var source = ""
                    var pubDate = ""
                    while (event != XmlPullParser.END_DOCUMENT) {
                        when (event) {
                            XmlPullParser.START_TAG -> when (parser.name) {
                                "item" -> { inItem = true; title = ""; source = ""; pubDate = "" }
                                "title" -> if (inItem) title = parser.nextText().trim()
                                "source" -> if (inItem) source = parser.nextText().trim()
                                "pubDate" -> if (inItem) pubDate = parser.nextText().trim()
                            }
                            XmlPullParser.END_TAG -> if (parser.name == "item" && inItem) {
                                val published = parseDate(pubDate)
                                if (title.isNotBlank() && published != null &&
                                    published.time >= dayStart && published.time < dayEnd) {
                                    val cleanTitle = title.substringBefore(" - ").trim()
                                    if (cleanTitle.isNotBlank()) stories.add(
                                        Story(cleanTitle, source.ifBlank { "News source" }, published, category)
                                    )
                                }
                                inItem = false
                            }
                        }
                        event = parser.next()
                    }
                }
            } finally {
                connection.disconnect()
            }
        }

        val unique = stories.distinctBy { it.title.lowercase(Locale.ROOT) }
            .sortedByDescending { it.publishedAt.time }.take(7)
        if (unique.isEmpty()) {
            return "Ninna date ki sambandhinchina verified news headlines dorakaledu. Anduke vere roju news ni ninna news ani cheppanu."
        }
        val dateLabel = SimpleDateFormat("dd MMMM yyyy", Locale.ENGLISH).apply { timeZone = zone }.format(Date(dayStart))
        val lines = unique.mapIndexed { index, story ->
            "${index + 1}. ${story.category}: ${story.title}. Source: ${story.source}."
        }
        return "Ninna, $dateLabel, mukhyamaina news headlines. " +
            lines.joinToString(" ") +
            " Ivi headlines matrame; detailed article summary kavali ante aa news name cheppandi."
    }

    private fun parseDate(value: String): Date? {
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss z",
            "EEE, d MMM yyyy HH:mm:ss Z"
        )
        for (pattern in patterns) {
            try {
                return SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = true
                    timeZone = TimeZone.getTimeZone("GMT")
                }.parse(value)
            } catch (_: Exception) { }
        }
        return null
    }
}
