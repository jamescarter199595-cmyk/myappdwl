package com.videograbber.app

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.net.URI

object DownloadState {
    data class Ui(
        val running: Boolean = false,
        val progress: Int = 0,
        val status: String = "Idle",
        val log: String = ""
    )

    val state = MutableStateFlow(Ui())
    fun log(line: String) = state.update { it.copy(log = (it.log + line + "\n").takeLast(6000)) }
}

object Downloader {
    /** mode: "video" | "mp3" | "m4a".  files: extra document links (PDF…) to save together with the videos. */
    class Req(
        val url: String,
        val height: Int,
        val referer: String?,
        val mode: String,
        val playlist: Boolean,
        val course: Boolean = false,
        val files: List<String> = emptyList()
    )

    sealed class Outcome {
        class Ok(val count: Int, val warnings: List<String>) : Outcome()
        class Fail(val reason: String) : Outcome()
    }

    private class Entry(val url: String)

    private const val DEFAULT_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    @Volatile var ready = false
    @Volatile var initError: String? = null
    @Volatile var cancelRequested = false
    @Volatile private var currentId: String? = null

    fun cancel() {
        cancelRequested = true
        currentId?.let {
            try { YoutubeDL.getInstance().destroyProcessById(it) } catch (_: Exception) {}
        }
    }

    private fun origin(url: String): String? = try {
        val u = URI(url); "${u.scheme}://${u.host}/"
    } catch (_: Exception) { null }

    private fun sanitize(s: String) =
        s.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().take(80).ifBlank { "Course" }

    private fun keep(ctx: Context, f: File, rel: String, src: String) {
        val s = Publisher.publish(ctx, f, rel)
        HistoryStore.add(ctx, HistoryStore.Entry(s.name, s.uri, s.mime, System.currentTimeMillis(), src))
    }

    // ------------------------------------------------------------------ main entry
    fun download(ctx: Context, req: Req): Outcome {
        val warnings = mutableListOf<String>()
        var saved = 0
        val base = ctx.getExternalFilesDir("tmp") ?: ctx.cacheDir
        val job = File(base, "job_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            // 1) documents (PDF etc.)
            val docs = LinkedHashSet<String>(req.files)
            val isDoc = FileFetcher.isDoc(req.url)
            if (isDoc) {
                docs += req.url
            } else if (req.course && req.files.isEmpty() && !FileFetcher.isMedia(req.url)) {
                DownloadState.state.update { it.copy(status = "Scanning page for PDFs…") }
                try { docs += FileFetcher.scanPage(ctx, req.url, req.referer) }
                catch (e: Exception) { warnings += "PDF scan: ${e.message}" }
            }
            var n = 0
            for (d in docs) {
                if (cancelRequested) return Outcome.Fail("Cancelled")
                n++
                DownloadState.log("📄 ($n/${docs.size}) $d")
                try {
                    val dir = File(job, "doc$n").apply { mkdirs() }
                    val f = FileFetcher.download(ctx, d, req.referer ?: req.url, dir)
                    keep(ctx, f, if (req.course) "Course PDFs" else "", d)
                    saved++
                } catch (e: Exception) {
                    warnings += "$d → ${e.message}"
                }
            }
            // 2) videos / audio
            if (!isDoc) {
                val (cnt, err) = runYtdlp(ctx, req, job)
                saved += cnt
                if (err != null) warnings += err
            }
        } finally {
            job.deleteRecursively()
        }
        return if (saved > 0) Outcome.Ok(saved, warnings)
        else Outcome.Fail(warnings.lastOrNull() ?: "Nothing to download")
    }

    // ------------------------------------------------------------------ yt-dlp part
    private fun runYtdlp(ctx: Context, req: Req, job: File): Pair<Int, String?> {
        var w = 0
        while (!ready && initError == null && w < 240) { Thread.sleep(500); w++ }
        if (!ready) return 0 to "Download engine not ready: ${initError ?: "timed out"}"

        val cookies = CookieStore.copyForRun(ctx, job)
        val ua = ctx.getSharedPreferences("vg", Context.MODE_PRIVATE).getString("ua", null) ?: DEFAULT_UA

        var entries: List<Entry> = emptyList()
        var folder = ""
        if (req.playlist) {
            DownloadState.state.update { it.copy(status = "Reading playlist…", progress = 0) }
            val listed = listEntries(req, cookies, ua)
            if (listed != null && listed.second.size > 1) {
                folder = sanitize(listed.first)
                entries = listed.second
                DownloadState.log("📚 ${entries.size} videos in “$folder”")
            }
        }
        if (entries.isEmpty()) entries = listOf(Entry(req.url))

        var ok = 0
        val errs = mutableListOf<String>()
        for ((i, e) in entries.withIndex()) {
            if (cancelRequested) return ok to "Cancelled"
            val multi = entries.size > 1
            val prefix = if (multi) "%03d_".format(i + 1) else ""
            val label = if (multi) "Item ${i + 1}/${entries.size} · " else ""
            if (multi) DownloadState.log("▶ [${i + 1}/${entries.size}] ${e.url}")
            val dir = File(job, "v$i").apply { mkdirs() }
            val (files, err) = downloadOne(ctx, req, e.url, dir, prefix, label, cookies, ua)
            if (files.isNotEmpty()) {
                DownloadState.state.update { it.copy(status = "${label}saving…", progress = 100) }
                for (f in files) {
                    try { keep(ctx, f, folder, e.url); ok++ }
                    catch (ex: Exception) { errs += "save failed: ${ex.message}" }
                }
            } else {
                errs += err ?: "failed"
                if (err == "Cancelled") return ok to "Cancelled"
            }
            dir.deleteRecursively()
        }
        val msg = when {
            errs.isEmpty() -> null
            errs.size == 1 -> errs[0]
            else -> "${errs.size} item(s) failed. Last: ${errs.last()}"
        }
        return ok to msg
    }

    private fun listEntries(req: Req, cookies: File?, ua: String?): Pair<String, List<Entry>>? = try {
        val r = YoutubeDLRequest(req.url)
        r.addOption("--flat-playlist")
        r.addOption("--ignore-errors")
        r.addOption("--print", "%(playlist_title|Course)s\t%(webpage_url|)s\t%(url|)s")
        ua?.let { r.addOption("--user-agent", it) }
        cookies?.let { r.addOption("--cookies", it.absolutePath) }
        req.referer?.let { r.addOption("--referer", it) }
        val id = "vg_list_${System.nanoTime()}"
        currentId = id
        val out = YoutubeDL.getInstance().execute(r, id).out
        val rows = out.lines().map { it.trim() }.filter { it.contains('\t') }.map { it.split('\t') }.filter { it.size >= 3 }
        if (rows.isEmpty()) null
        else {
            val list = rows.mapNotNull { row ->
                val u = row[1].ifBlank { row[2] }
                if (u.startsWith("http")) Entry(u) else null
            }.distinctBy { it.url }
            rows[0][0] to list
        }
    } catch (_: Exception) {
        null
    }

    private fun build(
        req: Req, url: String, dir: File, prefix: String, attempt: Int, cookies: File?, ua: String?
    ): YoutubeDLRequest {
        val r = YoutubeDLRequest(url)
        val name = if (prefix.isNotEmpty()) "$prefix%(title).80s.%(ext)s" else "%(title).80s_%(id).20s.%(ext)s"
        r.addOption("-o", File(dir, name).absolutePath)
        r.addOption("--no-playlist")
        r.addOption("--restrict-filenames")
        r.addOption("--newline")
        r.addOption("--no-mtime")
        r.addOption("--retries", "10")
        r.addOption("--fragment-retries", "25")
        r.addOption("--socket-timeout", "30")
        r.addOption("--concurrent-fragments", if (attempt == 1) "4" else "1")
        if (req.mode == "video") {
            r.addOption("-f", "bv*+ba/b")
            r.addOption("-S", if (req.height > 0) "res:${req.height},ext:mp4:m4a" else "res,ext:mp4:m4a")
            r.addOption("--merge-output-format", "mp4")
        } else {
            r.addOption("-f", "ba/b")
            r.addOption("-x")
            r.addOption("--audio-format", req.mode)      // "mp3" or "m4a"
            r.addOption("--audio-quality", "0")
        }
        ua?.let { r.addOption("--user-agent", it) }
        cookies?.let { r.addOption("--cookies", it.absolutePath) }
        val ref = req.referer ?: if (attempt >= 2) origin(url) else null
        ref?.let {
            r.addOption("--referer", it)
            origin(it)?.trimEnd('/')?.let { o -> r.addOption("--add-header", "Origin:$o") }
        }
        if (attempt >= 3) r.addOption("--downloader", "m3u8:ffmpeg")
        if (attempt >= 4) r.addOption("--use-extractors", "generic")
        if (attempt >= 4) {
            r.addOption("--no-check-certificates")
            r.addOption("--force-ipv4")
        }
        return r
    }

    private val VIDEO_EXT = setOf("mp4", "mkv", "webm", "mov", "m4v", "flv", "ts", "avi")
    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "opus", "ogg", "wav", "flac")
    private val FRAGMENT = Regex("""\.f[\w-]+\.\w+$""")

    private fun collectOutputs(dir: File, mode: String): List<File> {
        val allowed = if (mode == "video") VIDEO_EXT else AUDIO_EXT
        return dir.walkTopDown().filter {
            it.isFile && it.extension.lowercase() in allowed && !FRAGMENT.containsMatchIn(it.name) &&
                !it.name.contains(".temp.") && it.length() > 0
        }.toList()
    }

    private fun hintFor(err: String) = when {
        Regex("403|401|410|forbidden|expired|unauthori|invalid data|code 183", RegexOption.IGNORE_CASE)
            .containsMatchIn(err) -> "\n→ The link is probably expired or only works from the website that plays it. " +
            "Open that page in “Login / Browse”, press play, then tap “Auto pick” — or paste the page address into the Referer box and try again."
        Regex("login|sign in|cookies|private|members|subscribe", RegexOption.IGNORE_CASE)
            .containsMatchIn(err) -> "\n→ Looks like it needs a login: tap “Login / Browse”, sign in, then retry."
        Regex("unsupported url|no video formats", RegexOption.IGNORE_CASE)
            .containsMatchIn(err) -> "\n→ Tap “Capture from page”, play the video, then use Auto pick."
        else -> "\n→ Tap “Update engine” (sites change often) and retry."
    }

    private fun downloadOne(
        ctx: Context, req: Req, url: String, dir: File, prefix: String, label: String, cookies: File?, ua: String?
    ): Pair<List<File>, String?> {
        var lastErr = ""
        val maxAttempts = 4
        for (attempt in 1..maxAttempts) {
            if (cancelRequested) return emptyList<File>() to "Cancelled"
            val id = "vg_${System.nanoTime()}"
            currentId = id
            DownloadState.state.update { it.copy(status = "${label}attempt $attempt/$maxAttempts…", progress = 0) }
            try {
                YoutubeDL.getInstance().execute(build(req, url, dir, prefix, attempt, cookies, ua), id) { p, eta, line ->
                    val pct = p.toInt().coerceIn(0, 100)
                    DownloadState.state.update {
                        it.copy(progress = pct, status = "${label}attempt $attempt/$maxAttempts · $pct%  ETA ${eta}s")
                    }
                    if (line.isNotBlank() && !line.contains("% of")) DownloadState.log(line.trim())
                }
                val outs = collectOutputs(dir, req.mode)
                if (outs.isNotEmpty()) return outs to null
                lastErr = "Finished, but no file was produced"
            } catch (e: Exception) {
                lastErr = e.message ?: e.toString()
                if (cancelRequested) return emptyList<File>() to "Cancelled"
                if (lastErr.contains("drm", ignoreCase = true)) {
                    return emptyList<File>() to "DRM-protected (Widevine/FairPlay) — this video cannot be downloaded."
                }
                val why = lastErr.lines().lastOrNull { it.isNotBlank() }.orEmpty().take(200)
                DownloadState.log("Attempt $attempt failed: $why")
            }
        }
        val last = lastErr.lines().lastOrNull { it.isNotBlank() }.orEmpty().take(300)
        var diag = ""
        if (Regex("""\.m3u8(\?|#|$)""", RegexOption.IGNORE_CASE).containsMatchIn(url)) {
            DownloadState.state.update { it.copy(status = "${label}diagnosing…") }
            diag = FileFetcher.probe(ctx, url, req.referer)
            DownloadState.log("🔎 $diag")
        }
        return emptyList<File>() to (last + (if (diag.isNotEmpty()) "\n🔎 $diag" else "") + hintFor("$lastErr $diag"))
    }
}
