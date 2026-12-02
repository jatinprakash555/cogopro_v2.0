package com.cogopro.v2.search

import android.util.Log
import androidx.core.text.HtmlCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

enum class SearchMode(val label: String) {
    AUTO("Search: Auto"),
    ALWAYS("Search: ON"),
    OFF("Offline")
}

data class SearchResult(
    val contextBlock: String,
    val sourceSummary: String,
    val hitCount: Int
)

object WebSearchEngine {

    private const val TAG = "CogoProSearch"

    private val timelineRegex = Regex(
        "\\b(202[4-9]|203\\d|latest|recent|recently|current|currently|today|todqy|tody|tomorrow|tonight|now|this year|this month|this week|newest|new|upcoming|release|released|launch|launched|price|pricing|cost|news|update|specs|specification|benchmark|benchmarks|weather|wheather|forecast|temperature|temp|rain|humidity|score|stock)\\b",
        RegexOption.IGNORE_CASE
    )

    private val weatherRegex = Regex(
        "\\b(weather|wheather|forecast|temperature|temp|temprature|rain|raining|humidity|aqi|degrees)\\b",
        RegexOption.IGNORE_CASE
    )

    private val selfQueryRegex = Regex(
        "\\b(yourself|who are you|what are you|what model|your model|trained on|trauned|built on)\\b",
        RegexOption.IGNORE_CASE
    )

    private val knowledgeRegex = Regex(
        "\\b(who is|who was|what is|what are|when did|when was|where is|tell me about|history of|wiki|wikipedia|compare|versus|vs\\.?|difference between|rtx\\s*\\d+|gtx\\s*\\d+|rx\\s*\\d+|ryzen\\s*\\d+|intel\\s+core|iphone\\s*\\d+|pixel\\s*\\d+|galaxy\\s*s\\d+|snapdragon|dimensity|series\\s+gpu|gpu|cpu|chip|processor)\\b",
        RegexOption.IGNORE_CASE
    )

    private val skipChatRegex = Regex(
        "^(hi|hello|hey|thanks|thank you|ok|okay|bye|good morning|good night|write a|fix this|refactor)\\b",
        RegexOption.IGNORE_CASE
    )

    fun shouldSearch(query: String, mode: SearchMode, hasImage: Boolean): Boolean {
        return when (mode) {
            SearchMode.OFF -> false
            SearchMode.ALWAYS -> query.isNotBlank()
            SearchMode.AUTO -> {
                val trimmed = query.trim()
                if (trimmed.length < 4) return false
                if (selfQueryRegex.containsMatchIn(trimmed)) return false
                if (hasImage && !timelineRegex.containsMatchIn(trimmed)) return false
                if (skipChatRegex.containsMatchIn(trimmed) && !timelineRegex.containsMatchIn(trimmed)) {
                    return false
                }
                timelineRegex.containsMatchIn(trimmed) || knowledgeRegex.containsMatchIn(trimmed)
            }
        }
    }

    suspend fun search(query: String): SearchResult? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(5000L) {
            coroutineScope {
                val isWeather = weatherRegex.containsMatchIn(query)
                val weatherDeferred = if (isWeather) async { fetchOpenMeteoWeather(query) } else null
                val ddgDeferred = async { fetchDuckDuckGoLite(query) }
                val wikiDeferred = if (!isWeather) async { fetchWikipediaSummary(query) } else null

                val weatherBlock = weatherDeferred?.await()
                val ddgItems = ddgDeferred.await()
                val wikiSummary = wikiDeferred?.await()

                if (weatherBlock == null && ddgItems.isEmpty() && wikiSummary == null) {
                    Log.w(TAG, "No search hits for query: $query")
                    return@coroutineScope null
                }

                val sb = StringBuilder()
                val sources = mutableListOf<String>()
                var count = 0

                if (weatherBlock != null) {
                    sources.add("Open-Meteo")
                    sb.append(weatherBlock).append("\n\n")
                    count++
                }

                if (wikiSummary != null) {
                    sources.add("Wikipedia")
                    sb.append("[Knowledge Base - Wikipedia: ${wikiSummary.first}]\n")
                    sb.append(wikiSummary.second).append("\n\n")
                    count++
                }

                // If live weather succeeded, skip generic DDG forecast links that lack temperatures
                if (ddgItems.isNotEmpty() && weatherBlock == null) {
                    sources.add("Web")
                    sb.append("[Live Web Results]\n")
                    ddgItems.take(3).forEachIndexed { index, (title, snippet) ->
                        sb.append("${index + 1}. ")
                        if (title.isNotBlank()) sb.append(title).append(": ")
                        sb.append(snippet.take(180)).append("\n")
                        count++
                    }
                }

                val result = SearchResult(
                    contextBlock = sb.toString().trim(),
                    sourceSummary = "Grounded: ${sources.joinToString(" + ")} ($count)",
                    hitCount = count
                )
                Log.i(TAG, "Query='$query' -> ${result.sourceSummary}\n${result.contextBlock}")
                result
            }
        }
    }

    private fun fetchOpenMeteoWeather(query: String): String? {
        return try {
            val cleaned = query
                .replace(Regex("[^a-zA-Z0-9,\\s-]"), " ")
                .replace(
                    Regex("\\b(what|is|the|weather|wheather|forecast|temperature|temp|rain|humidity|today|todqy|tody|tomorrow|tonight|now|currently|current|right|in|at|of|for|how|hot|cold|please|tell|me)\\b", RegexOption.IGNORE_CASE),
                    " "
                )
                .replace(Regex("\\s*,\\s*"), ",")
                .replace(Regex("\\s+"), " ")
                .trim(' ', ',')

            if (cleaned.isBlank()) return null

            val parts = cleaned.split(",").map { it.trim() }.filter { it.isNotBlank() }
            val primaryCity = parts.firstOrNull() ?: return null
            val regionHint = parts.drop(1).joinToString(" ").lowercase()

            val encodedCity = URLEncoder.encode(primaryCity, "UTF-8")
            val geoJsonStr = httpGet(
                "https://geocoding-api.open-meteo.com/v1/search?name=$encodedCity&count=5&language=en&format=json",
                "CogoProV2/2.0 (Android)"
            ) ?: return null

            val results = JSONObject(geoJsonStr).optJSONArray("results") ?: return null
            if (results.length() == 0) return null

            var best = results.getJSONObject(0)
            if (regionHint.isNotBlank()) {
                for (i in 0 until results.length()) {
                    val item = results.getJSONObject(i)
                    val admin = item.optString("admin1", "").lowercase()
                    val country = item.optString("country", "").lowercase()
                    if (admin.contains(regionHint) || country.contains(regionHint)) {
                        best = item
                        break
                    }
                }
            }

            val lat = best.getDouble("latitude")
            val lon = best.getDouble("longitude")
            val name = best.optString("name", primaryCity)
            val admin1 = best.optString("admin1", "")
            val country = best.optString("country", "")
            val locLabel = listOf(name, admin1, country).filter { it.isNotBlank() }.joinToString(", ")

            val forecastUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m" +
                "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&timezone=auto&forecast_days=2"

            val weatherJsonStr = httpGet(forecastUrl, "CogoProV2/2.0 (Android)") ?: return null
            val weatherObj = JSONObject(weatherJsonStr)
            val current = weatherObj.optJSONObject("current") ?: return null
            val daily = weatherObj.optJSONObject("daily")

            val temp = current.optDouble("temperature_2m")
            val feelsLike = current.optDouble("apparent_temperature")
            val humidity = current.optInt("relative_humidity_2m")
            val wind = current.optDouble("wind_speed_10m")
            val code = current.optInt("weather_code", -1)
            val obsTime = current.optString("time", "")
            val condition = describeWmoCode(code)

            val minArr = daily?.optJSONArray("temperature_2m_min")
            val maxArr = daily?.optJSONArray("temperature_2m_max")
            val rainArr = daily?.optJSONArray("precipitation_probability_max")

            val todayMin = minArr?.optDouble(0)
            val todayMax = maxArr?.optDouble(0)
            val rainProb = rainArr?.optInt(0)

            buildString {
                append("[Live Weather - ").append(locLabel).append(" (observed ").append(obsTime).append(")]\n")
                append("Current temperature: ").append(temp).append("°C (feels like ").append(feelsLike).append("°C)\n")
                append("Condition: ").append(condition).append(" | Humidity: ").append(humidity).append("% | Wind: ").append(wind).append(" km/h\n")
                if (todayMin != null && todayMax != null) {
                    append("Forecast range: Min ").append(todayMin).append("°C / Max ").append(todayMax).append("°C")
                    if (rainProb != null) append(" | Rain chance: ").append(rainProb).append("%")
                }
            }.trim()
        } catch (e: Exception) {
            Log.w(TAG, "Weather lookup failed: ${e.message}")
            null
        }
    }

    private fun describeWmoCode(code: Int): String = when (code) {
        0 -> "Clear sky"
        1 -> "Mainly clear"
        2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Foggy"
        51, 53, 55 -> "Drizzle"
        61, 63, 65 -> "Rain"
        66, 67 -> "Freezing rain"
        71, 73, 75, 77 -> "Snow"
        80, 81, 82 -> "Rain showers"
        95, 96, 99 -> "Thunderstorm"
        else -> "Mixed conditions"
    }

    private fun fetchDuckDuckGoLite(query: String): List<Pair<String, String>> {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val html = httpGet(
                "https://lite.duckduckgo.com/lite/?q=$encoded",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36"
            ) ?: return emptyList()

            val linkMatches = Regex(
                "<a[^>]*class=['\"]result-link['\"][^>]*>(.*?)</a>",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
            ).findAll(html).map { stripHtml(it.groupValues[1]) }.toList()

            val snippetMatches = Regex(
                "<td[^>]*class=['\"]result-snippet['\"][^>]*>(.*?)</td>",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
            ).findAll(html).map { stripHtml(it.groupValues[1]) }.toList()

            snippetMatches.mapIndexedNotNull { idx, snippet ->
                if (snippet.isBlank()) null
                else Pair(linkMatches.getOrElse(idx) { "" }, snippet.take(240))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchWikipediaSummary(query: String): Pair<String, String>? {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val searchJson = httpGet(
                "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&format=json&srlimit=2",
                "CogoProV2/2.0 (Android)"
            ) ?: return null

            val results = JSONObject(searchJson)
                .optJSONObject("query")
                ?.optJSONArray("search")
                ?: return null

            if (results.length() == 0) return null

            val topObj = results.getJSONObject(0)
            val title = topObj.optString("title", "")
            val fallbackSnippet = stripHtml(topObj.optString("snippet", ""))
            if (title.isBlank()) return null

            val titleSlug = URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
            val summaryJson = httpGet(
                "https://en.wikipedia.org/api/rest_v1/page/summary/$titleSlug",
                "CogoProV2/2.0 (Android)"
            )
            val extract = if (summaryJson != null) {
                JSONObject(summaryJson).optString("extract", "").take(280)
            } else {
                ""
            }

            val finalBody = extract.ifBlank { fallbackSnippet }
            if (finalBody.isBlank()) null else Pair(title, finalBody)
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(urlStr: String, userAgent: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3000
                readTimeout = 3500
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", "text/html,application/json")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun stripHtml(raw: String): String {
        val noTags = raw.replace(Regex("<[^>]+>"), " ")
        return HtmlCompat.fromHtml(noTags, HtmlCompat.FROM_HTML_MODE_LEGACY)
            .toString()
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
