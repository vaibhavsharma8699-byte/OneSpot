package com.onespot.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class WebSummaryResult(
    val query: String,
    val title: String,
    val summary: String,
    val sourceUrl: String,
    val images: List<Bitmap>
)

object WebSearchClient {
    private const val USER_AGENT = "OneSpot/1.0 (Android Spotlight)"

    suspend fun fetchSummary(query: String): WebSummaryResult? = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext null
        fetchFromWikipedia(clean) ?: fetchFromDuckDuckGo(clean)
    }

    private fun fetchFromWikipedia(query: String): WebSummaryResult? {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val apiUrl = "https://en.wikipedia.org/w/api.php?action=query&generator=search" +
                "&gsrsearch=$encoded&gsrlimit=1&prop=pageimages|extracts" +
                "&exintro=1&explaintext=1&exsentences=3&piprop=thumbnail&pithumbsize=480&format=json"
            val body = httpGetText(apiUrl) ?: return null
            val pages = JSONObject(body).optJSONObject("query")?.optJSONObject("pages") ?: return null
            val firstKey = pages.keys().asSequence().firstOrNull() ?: return null
            val page = pages.optJSONObject(firstKey) ?: return null

            val title = page.optString("title").trim()
            val extract = page.optString("extract").trim()
            if (title.isEmpty() || extract.isEmpty()) return null

            val thumbUrl = page.optJSONObject("thumbnail")?.optString("source")?.takeIf { it.isNotBlank() }
            val imageUrls = mutableListOf<String>()
            if (thumbUrl != null) imageUrls.add(thumbUrl)

            val encodedTitle = URLEncoder.encode(title.replace(" ", "_"), "UTF-8")
                .replace("+", "%20")
            fetchWikiMediaUrls(encodedTitle).forEach { url ->
                if (imageUrls.size < 3 && url !in imageUrls) imageUrls.add(url)
            }

            val bitmaps = imageUrls.take(3).mapNotNull { downloadBitmap(it) }
            val googleUrl = "https://www.google.com/search?q=${URLEncoder.encode(query, "UTF-8")}"

            WebSummaryResult(
                query = query,
                title = title,
                summary = extract,
                sourceUrl = googleUrl,
                images = bitmaps
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun fetchWikiMediaUrls(encodedTitle: String): List<String> {
        return try {
            val mediaJson = httpGetText("https://en.wikipedia.org/api/rest_v1/page/media-list/$encodedTitle")
                ?: return emptyList()
            val items = JSONObject(mediaJson).optJSONArray("items") ?: return emptyList()
            val urls = mutableListOf<String>()
            for (i in 0 until items.length()) {
                if (urls.size >= 3) break
                val item = items.optJSONObject(i) ?: continue
                if (item.optString("type") != "image") continue
                val srcset = item.optJSONArray("srcset") ?: continue
                val candidate = srcset.optJSONObject(0)?.optString("src")?.trim().orEmpty()
                if (candidate.isEmpty()) continue
                val full = if (candidate.startsWith("//")) "https:$candidate" else candidate
                val lower = full.lowercase()
                if (lower.endsWith(".svg") || lower.contains("commons-logo") || lower.contains("ambox")) continue
                urls.add(full)
            }
            urls
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun fetchFromDuckDuckGo(query: String): WebSummaryResult? {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val body = httpGetText("https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1")
                ?: return null
            val obj = JSONObject(body)
            val summary = obj.optString("AbstractText").trim()
                .ifEmpty { obj.optString("Definition").trim() }
            if (summary.isEmpty()) return null
            val title = obj.optString("Heading").trim().ifEmpty { query }
            val imgRaw = obj.optString("Image").trim()
            val imgUrl = when {
                imgRaw.isEmpty() -> null
                imgRaw.startsWith("http") -> imgRaw
                imgRaw.startsWith("/") -> "https://duckduckgo.com$imgRaw"
                else -> null
            }
            val bitmaps = listOfNotNull(imgUrl?.let { downloadBitmap(it) })
            val googleUrl = "https://www.google.com/search?q=$encoded"
            WebSummaryResult(
                query = query,
                title = title,
                summary = summary,
                sourceUrl = googleUrl,
                images = bitmaps
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun httpGetText(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                setRequestProperty("User-Agent", USER_AGENT)
                instanceFollowRedirects = true
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadBitmap(urlStr: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                setRequestProperty("User-Agent", USER_AGENT)
                instanceFollowRedirects = true
            }
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var sample = 1
            while (opts.outWidth / sample > 480 || opts.outHeight / sample > 480) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
