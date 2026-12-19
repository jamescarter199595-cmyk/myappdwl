package com.videograbber.app

import android.content.Context
import android.webkit.CookieManager
import java.io.File

/**
 * Copies the cookies of the built-in browser (where the user logged in) into a
 * Netscape cookies.txt file, which yt-dlp / ffmpeg use for authenticated downloads.
 */
object CookieStore {
    private fun file(ctx: Context) = File(ctx.filesDir, "cookies.txt")

    @Synchronized
    fun capture(ctx: Context, hosts: Set<String>) {
        CookieManager.getInstance().flush()
        val lines = LinkedHashMap<String, String>()
        file(ctx).takeIf { it.exists() }?.forEachLine { l ->
            if (l.isBlank() || l.startsWith("#")) return@forEachLine
            val p = l.split("\t")
            if (p.size >= 7) lines[p[0] + "|" + p[5]] = l
        }
        val exp = System.currentTimeMillis() / 1000 + 365L * 24 * 3600
        for (host in hosts) {
            val raw = CookieManager.getInstance().getCookie("https://$host") ?: continue
            val labels = host.split(".")
            val parent = if (labels.size > 2) labels.takeLast(2).joinToString(".") else host
            for (part in raw.split(";")) {
                val kv = part.trim()
                val i = kv.indexOf('=')
                if (i <= 0) continue
                val name = kv.substring(0, i).replace("\t", "")
                val value = kv.substring(i + 1).replace("\t", "")
                for (domain in setOf(".$host", ".$parent")) {
                    lines["$domain|$name"] = "$domain\tTRUE\t/\tFALSE\t$exp\t$name\t$value"
                }
            }
        }
        file(ctx).writeText("# Netscape HTTP Cookie File\n" + lines.values.joinToString("\n") + "\n")
    }

    /** yt-dlp rewrites its cookie file, so every run gets a private copy. */
    fun copyForRun(ctx: Context, dir: File): File? {
        val src = file(ctx)
        if (!src.exists() || src.length() < 40) return null
        return File(dir, "cookies.txt").also { src.copyTo(it, overwrite = true) }
    }

    fun clear(ctx: Context) {
        file(ctx).delete()
        CookieManager.getInstance().removeAllCookies(null)
    }
}
