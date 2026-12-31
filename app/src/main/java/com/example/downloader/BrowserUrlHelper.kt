package com.example.downloader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

data class BrowserShortcut(
    val title: String,
    val url: String,
    val accentHex: Long,
    val badgeText: String
)

object BrowserUrlHelper {
    const val HOME_URL = "waqas://home"
    const val GOOGLE_SEARCH_BASE = "https://www.google.com/search?q="

    val defaultShortcuts = listOf(
        BrowserShortcut("Google", "https://www.google.com/", 0xFF4285F4, "G"),
        BrowserShortcut("YouTube", "https://m.youtube.com/", 0xFFFF2D2D, "YT"),
        BrowserShortcut("TikTok", "https://www.tiktok.com/", 0xFF00F2EA, "TT"),
        BrowserShortcut("Facebook", "https://m.facebook.com/", 0xFF1877F2, "FB"),
        BrowserShortcut("Instagram", "https://www.instagram.com/", 0xFFE1306C, "IG"),
        BrowserShortcut("Dailymotion", "https://www.dailymotion.com/", 0xFF00D2F3, "DM"),
        BrowserShortcut("Pinterest", "https://www.pinterest.com/", 0xFFE60023, "PI"),
        BrowserShortcut("Wikipedia", "https://en.m.wikipedia.org/", 0xFF94A3B8, "W")
    )

    /**
     * Converts any Chrome-style omnibox input into a safe URL:
     * - Full http/https URL -> returned directly
     * - Domain-like text (e.g. "facebook.com", "youtube.com/watch?v=1") -> "https://..."
     * - Search query (e.g. "urdu naat video", "cat pics") -> Google search URL
     */
    fun resolveBrowserInput(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return HOME_URL
        if (trimmed.equals(HOME_URL, ignoreCase = true)) return HOME_URL

        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return MediaUrlResolver.extractSafeHttpUrl(trimmed) ?: googleSearchUrl(trimmed)
        }

        // Block dangerous schemes from being navigated directly — search them as text instead
        if (lower.startsWith("javascript:") || lower.startsWith("file:") || lower.startsWith("content:")) {
            return googleSearchUrl(trimmed)
        }

        // Treat single-token domain-like inputs (e.g. "tiktok.com", "www.bbc.co.uk/news") as URLs
        val looksLikeDomain = !trimmed.contains(' ') &&
            trimmed.contains('.') &&
            Regex("""^[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+([/?#:].*)?$""").matches(trimmed)

        return if (looksLikeDomain) {
            "https://$trimmed"
        } else {
            googleSearchUrl(trimmed)
        }
    }

    fun googleSearchUrl(query: String): String {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return "$GOOGLE_SEARCH_BASE$encoded"
    }

    fun displayHost(url: String): String {
        if (url.isBlank() || url == HOME_URL) return "New Tab"
        return runCatching {
            val host = java.net.URI(url).host.orEmpty()
            host.removePrefix("www.").removePrefix("m.").ifBlank { url }
        }.getOrDefault(url)
    }

    fun isSecureUrl(url: String): Boolean = url.startsWith("https://", ignoreCase = true)
}

class BrowserBookmarksStore(context: Context) {
    private val prefs = context.getSharedPreferences("waqas_browser_bookmarks", Context.MODE_PRIVATE)

    fun load(): List<BrowserShortcut> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val title = obj.optString("title").trim()
                    val url = obj.optString("url").trim()
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        val safeTitle = title.ifBlank { BrowserUrlHelper.displayHost(url) }
                        add(
                            BrowserShortcut(
                                title = safeTitle,
                                url = url,
                                accentHex = obj.optLong("accent", 0xFF00E5FF),
                                badgeText = safeTitle.take(2).uppercase(Locale.ROOT)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun toggleBookmark(title: String, url: String): List<BrowserShortcut> {
        val current = load().toMutableList()
        val existingIdx = current.indexOfFirst { it.url == url }
        if (existingIdx >= 0) {
            current.removeAt(existingIdx)
        } else if (url.startsWith("http://") || url.startsWith("https://")) {
            val safeTitle = title.trim().ifBlank { BrowserUrlHelper.displayHost(url) }.take(40)
            current.add(
                0,
                BrowserShortcut(
                    title = safeTitle,
                    url = url,
                    accentHex = 0xFF00E5FF,
                    badgeText = safeTitle.take(2).uppercase(Locale.ROOT)
                )
            )
        }
        save(current)
        return current
    }

    fun remove(url: String): List<BrowserShortcut> {
        val updated = load().filterNot { it.url == url }
        save(updated)
        return updated
    }

    private fun save(items: List<BrowserShortcut>) {
        val arr = JSONArray()
        items.take(40).forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("title", item.title)
                    put("url", item.url)
                    put("accent", item.accentHex)
                }
            )
        }
        prefs.edit().putString(KEY_ITEMS, arr.toString()).apply()
    }

    companion object {
        private const val KEY_ITEMS = "bookmarks_json"
    }
}
