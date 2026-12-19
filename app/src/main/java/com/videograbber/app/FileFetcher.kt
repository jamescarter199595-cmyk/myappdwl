package com.videograbber.app

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/** Direct file downloads (PDF, PPT, DOC, XLS) using the cookies of the built-in browser login. */
object FileFetcher {
    private val DOC = Regex("""\.(pdf|pptx?|docx?|xlsx?)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val MEDIA = Regex("""\.(m3u8|mpd|mp4|webm|mkv)(\?|#|$)""", RegexOption.IGNORE_CASE)

    fun isDoc(u: String) = DOC.containsMatchIn(u)
    fun isMedia(u: String) = MEDIA.containsMatchIn(u)

    private fun open(ctx: Context, url: String, referer: String?): HttpURLConnection {
        var cur = url
        repeat(6) {
            val c = URL(cur).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20000
            c.readTimeout = 40000
            val ua = ctx.getSharedPreferences("vg", Context.MODE_PRIVATE).getString("ua", null)
                ?: "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"
            c.setRequestProperty("User-Agent", ua)
            c.setRequestProperty("Accept", "*/*")
            referer?.let { c.setRequestProperty("Referer", it) }
            CookieManager.getInstance().getCookie(cur)?.let { c.setRequestProperty("Cookie", it) }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw IOException("Redirect without location")
                cur = URL(URL(cur), loc).toString()
                c.disconnect()
                return@repeat
            }
            if (code !in 200..299) {
                c.disconnect()
                throw IOException("HTTP $code")
            }
            return c
        }
        throw IOException("Too many redirects")
    }

    fun download(ctx: Context, url: String, referer: String?, dir: File): File {
        val c = open(ctx, url, referer)
        try {
            val ct = (c.contentType ?: "").lowercase()
            if (ct.startsWith("text/html")) throw IOException("Got a web page instead of a file (login needed?)")
            var name = Regex("""filename\*?=(?:UTF-8'')?"?([^";]+)"?""", RegexOption.IGNORE_CASE)
                .find(c.getHeaderField("Content-Disposition") ?: "")?.groupValues?.get(1)
                ?: Uri.parse(url).lastPathSegment ?: "file"
            name = try { URLDecoder.decode(name, "UTF-8") } catch (_: Exception) { name }
            name = name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().ifBlank { "file" }.takeLast(120)
            if (!DOC.containsMatchIn(name)) {
                val ext = if (ct.contains("pdf")) "pdf" else DOC.find(url)?.groupValues?.get(1) ?: "pdf"
                name = "$name.$ext"
            }
            val out = File(dir, name)
            val total = c.contentLengthLong
            c.inputStream.use { ins ->
                out.outputStream().use { os ->
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    var last = 0L
                    var n: Int
                    while (ins.read(buf).also { n = it } > 0) {
                        if (Downloader.cancelRequested) throw IOException("Cancelled")
                        os.write(buf, 0, n)
                        read += n
                        val now = System.currentTimeMillis()
                        if (now - last > 500) {
                            last = now
                            val pct = if (total > 0) (read * 100 / total).toInt() else 0
                            DownloadState.state.update { it.copy(progress = pct, status = "File: $name · $pct%") }
                        }
                    }
                }
            }
            return out
        } finally {
            c.disconnect()
        }
    }

    /** Tests an .m3u8 link by hand and reports exactly what the server answers (used when downloads fail). */
    fun probe(ctx: Context, url: String, referer: String?): String = try {
        var cur = url
        var result = "Playlist problem"
        var done = false
        var depth = 0
        while (!done && depth < 3) {
            val c = open(ctx, cur, referer)
            val text = try { c.inputStream.bufferedReader().use { it.readText().take(500_000) } } finally { c.disconnect() }
            if (!text.trimStart().startsWith("#EXTM3U")) {
                result = "Server did not return a video playlist. It said: " + text.take(150).replace('\n', ' ')
                break
            }
            val lines = text.lines().map { it.trim() }
            val first = lines.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            if (first == null) { result = "Playlist is empty"; break }
            val nextUrl = URL(URL(cur), first).toString()
            if (text.contains("#EXT-X-STREAM-INF") || text.contains("#EXT-X-MEDIA")) {
                cur = nextUrl; depth++; continue
            }
            val method = Regex("METHOD=([A-Z0-9-]+)").find(text)?.groupValues?.get(1)
            val seg = open(ctx, nextUrl, referer)
            val ct = seg.contentType ?: "unknown"
            val head = ByteArray(200)
            val n = try { seg.inputStream.use { it.read(head) } } finally { seg.disconnect() }
            val asText = if (ct.startsWith("text/") || ct.contains("json") || ct.contains("xml"))
                String(head, 0, maxOf(n, 0)).replace('\n', ' ') else ""
            result = "Playlist OK (${lines.count { it.startsWith("#EXTINF") }} pieces)" +
                (if (method != null && method != "NONE") ", encryption=$method" else "") +
                "; first piece: HTTP 200, type=$ct" + (if (asText.isNotEmpty()) " — but it contains text: $asText" else "")
            done = true
        }
        result
    } catch (e: Exception) {
        "Server refused the request: ${e.message}" + (if (referer == null) " (no Referer was sent)" else "")
    }

    /** Static scan of a page's HTML for document links (the browser "Course" button uses the live DOM instead). */
    fun scanPage(ctx: Context, pageUrl: String, referer: String?): List<String> {
        val c = open(ctx, pageUrl, referer)
        val html = try {
            val ct = (c.contentType ?: "").lowercase()
            if (!ct.contains("html") && !ct.contains("json") && !ct.contains("text")) return emptyList()
            c.inputStream.bufferedReader().use { it.readText().take(3_000_000) }
        } finally {
            c.disconnect()
        }
        val text = html.replace("\\/", "/").replace("&amp;", "&")
        val out = LinkedHashSet<String>()
        Regex("""(?:href|src|data-src|data-url|data-href)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(text).forEach { m ->
                val h = m.groupValues[1].trim()
                if (DOC.containsMatchIn(h)) {
                    try { out += URL(URL(pageUrl), h).toString() } catch (_: Exception) {}
                }
            }
        Regex("""https?://[^\s"'<>\\)]+\.(?:pdf|pptx?|docx?|xlsx?)(?:\?[^\s"'<>\\)]*)?""", RegexOption.IGNORE_CASE)
            .findAll(text).forEach { out += it.value }
        return out.take(300)
    }
}
