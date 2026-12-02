package com.deniscerri.ytdl.ui.browser

import android.content.Context

/** A small built-in list of ad and pop-up hosts; requests to them (or their subdomains) are answered with an empty body. */
object TahvoAdBlock {
    @Volatile private var hosts: Set<String> = emptySet()

    fun init(context: Context) {
        if (hosts.isNotEmpty()) return
        hosts = runCatching {
            context.assets.open("tahvo_adhosts.txt").bufferedReader().useLines { lines ->
                lines.map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toHashSet()
            }
        }.getOrDefault(emptySet())
    }

    fun isBlocked(host: String?): Boolean {
        var h = host?.lowercase() ?: return false
        val set = hosts
        while (true) {
            if (h in set) return true
            val dot = h.indexOf('.')
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false
            h = h.substring(dot + 1)
        }
    }
}
