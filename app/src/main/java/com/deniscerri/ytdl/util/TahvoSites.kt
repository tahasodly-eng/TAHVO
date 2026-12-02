package com.deniscerri.ytdl.util

import android.content.Context
import android.net.Uri
import androidx.preference.PreferenceManager
import org.json.JSONArray
import org.json.JSONObject

/** The "My sites" shortcuts on the home screen, kept as a small JSON list in the app preferences. */
object TahvoSites {

    data class Site(val name: String, val url: String) {
        val host: String get() = hostOf(url)
    }

    private const val KEY = "tahvo_my_sites"

    private val defaults = listOf(
        Site("TikTok", "https://www.tiktok.com/"),
        Site("YouTube", "https://m.youtube.com/"),
        Site("Instagram", "https://www.instagram.com/"),
        Site("Facebook", "https://m.facebook.com/watch/"),
        Site("X", "https://x.com/"),
    )

    fun load(context: Context): List<Site> {
        val raw = PreferenceManager.getDefaultSharedPreferences(context).getString(KEY, null) ?: return defaults
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Site(o.getString("name"), o.getString("url"))
            }
        }.getOrDefault(defaults)
    }

    fun save(context: Context, sites: List<Site>) {
        val arr = JSONArray()
        sites.forEach { arr.put(JSONObject().put("name", it.name).put("url", it.url)) }
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(KEY, arr.toString()).apply()
    }

    /** Adds the site unless one with the same host is already there. Returns false when it already existed. */
    fun add(context: Context, name: String, url: String): Boolean {
        val normalized = normalizeUrl(url)
        val list = load(context)
        if (list.any { it.host == hostOf(normalized) }) return false
        val label = name.trim().ifEmpty { niceName(normalized) }
        save(context, list + Site(label, normalized))
        return true
    }

    fun remove(context: Context, site: Site) {
        save(context, load(context).filterNot { it.url == site.url && it.name == site.name })
    }

    fun normalizeUrl(input: String): String {
        val t = input.trim()
        return if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
    }

    fun hostOf(url: String): String =
        (Uri.parse(normalizeUrl(url)).host ?: url).lowercase().removePrefix("www.").removePrefix("m.")

    /** "www.vimeo.com" -> "Vimeo" */
    fun niceName(url: String): String {
        val host = hostOf(url)
        val known = mapOf(
            "tiktok.com" to "TikTok", "vt.tiktok.com" to "TikTok", "youtube.com" to "YouTube", "youtu.be" to "YouTube",
            "instagram.com" to "Instagram", "facebook.com" to "Facebook", "fb.watch" to "Facebook",
            "x.com" to "X", "twitter.com" to "X", "vimeo.com" to "Vimeo", "dailymotion.com" to "Dailymotion",
            "reddit.com" to "Reddit", "soundcloud.com" to "SoundCloud", "twitch.tv" to "Twitch",
        )
        known[host]?.let { return it }
        known.entries.firstOrNull { host.endsWith("." + it.key) }?.let { return it.value }
        if (host.all { it.isDigit() || it == '.' || it == ':' }) return host
        val main = host.split('.').let { if (it.size >= 2) it[it.size - 2] else it.first() }
        return main.replaceFirstChar { it.uppercase() }
    }
}
