package com.videograbber.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.videograbber.app.databinding.ActivityBrowserBinding
import org.json.JSONArray
import org.json.JSONTokener
import kotlin.math.abs

/**
 * Built-in browser:
 *  1. LOGIN  – cookies are saved automatically so downloads work for members-only content.
 *  2. SNIFF  – detects .m3u8 / .mpd / .mp4 streams (like IDM).
 *  3. COURSE – one tap: video of this page + every PDF/document linked on it.
 */
class BrowserActivity : AppCompatActivity() {

    private lateinit var b: ActivityBrowserBinding
    private val hosts = linkedSetOf<String>()
    private val found = linkedSetOf<String>()

    private val media = Regex("""\.(m3u8|mpd|mp4|webm|mkv|mov|m4v|flv)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val segment = Regex("""\.(ts|m4s|aac|m4a|mp3)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val docRe = Regex("""\.(pdf|pptx?|docx?|xlsx?)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val heightRe = Regex("""(?<![0-9])(144|240|360|480|540|576|720|1080|1440|2160)(?:p|(?![0-9]))""")

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityBrowserBinding.inflate(layoutInflater)
        setContentView(b.root)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(b.web, true)

        with(b.web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        getSharedPreferences("vg", MODE_PRIVATE).edit().putString("ua", b.web.settings.userAgentString).apply()

        b.web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                if (media.containsMatchIn(u) && !segment.containsMatchIn(u)) {
                    val added = synchronized(found) { found.add(u) }
                    if (added) runOnUiThread { updateCount() }
                }
                return null
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                trackHost(url)
                url?.let { b.urlBar.setText(it) }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                trackHost(url)
                saveCookies()
            }
        }

        b.btnGo.setOnClickListener { go() }
        b.urlBar.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_GO) { go(); true } else false
        }
        b.btnPage.setOnClickListener {
            val u = b.web.url
            if (u.isNullOrBlank()) toast("Open a page first") else startJob(listOf(u), null)
        }
        b.btnDetected.setOnClickListener { showDetected() }
        b.btnAuto.setOnClickListener {
            val pick = pickBest(synchronized(found) { found.toList() })
            if (pick == null) toast("No video stream detected yet — press play on the video first")
            else startJob(listOf(pick), b.web.url)
        }
        b.btnCourse.setOnClickListener { courseDownload() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (b.web.canGoBack()) b.web.goBack() else finish()
            }
        })

        val start = intent.getStringExtra("url") ?: "https://www.google.com"
        b.urlBar.setText(start)
        b.web.loadUrl(start)
    }

    private fun go() {
        var u = b.urlBar.text.toString().trim()
        if (u.isEmpty()) return
        if (!u.startsWith("http")) {
            u = if (u.contains(".") && !u.contains(" ")) "https://$u"
            else "https://www.google.com/search?q=" + Uri.encode(u)
        }
        b.web.loadUrl(u)
    }

    private fun trackHost(url: String?) {
        val h = url?.let { Uri.parse(it).host } ?: return
        hosts.add(h)
    }

    private fun saveCookies() {
        try { CookieStore.capture(this, hosts.toSet()) } catch (_: Exception) {}
    }

    private fun updateCount() {
        b.btnDetected.text = "Detected (${synchronized(found) { found.size }})"
    }

    private fun showDetected() {
        val list = synchronized(found) { found.toList() }
        if (list.isEmpty()) { toast("Nothing detected yet — play the video"); return }
        val labels = list.map { u ->
            val h = heightRe.find(u)?.groupValues?.get(1)?.let { "${it}p · " }.orEmpty()
            h + Uri.parse(u).let { (it.host ?: "") + "/…" + (it.lastPathSegment ?: "") }
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Detected streams")
            .setItems(labels) { _, i -> startJob(listOf(list[i]), b.web.url) }
            .setNegativeButton("Close", null)
            .show()
    }

    /** Reads every link of the live page (works for JS-rendered, logged-in pages) and grabs videos + documents. */
    private fun courseDownload() {
        val page = b.web.url
        if (page.isNullOrBlank()) { toast("Open the course page first"); return }
        val js = "(function(){var o=[];document.querySelectorAll('a[href],iframe[src],embed[src],object[data],source[src]')" +
            ".forEach(function(e){var u=e.href||e.src||e.data;if(u)o.push(String(u));});return JSON.stringify(o);})()"
        b.web.evaluateJavascript(js) { res ->
            val docs = try {
                val inner = JSONTokener(res).nextValue() as? String ?: "[]"
                val arr = JSONArray(inner)
                (0 until arr.length()).map { arr.getString(it) }.filter { docRe.containsMatchIn(it) }.distinct()
            } catch (_: Exception) {
                emptyList()
            }
            val video = pickBest(synchronized(found) { found.toList() }) ?: page
            saveCookies()
            DownloadService.start(this, listOf(video), page, course = true, files = docs)
            toast("Course download started — ${docs.size} document(s) found on this page")
        }
    }

    /** Prefers adaptive manifests (yt-dlp then picks 720p itself), otherwise the file closest to 720p. */
    private fun pickBest(list: List<String>, target: Int = 720): String? {
        return list.map { u ->
            val h = heightRe.find(u)?.groupValues?.get(1)?.toInt()
            val adaptive = u.contains(".mpd", true) || (u.contains(".m3u8", true) && h == null)
            val score = when {
                adaptive -> -1
                h == null -> 1000
                else -> abs(h - target) + if (h > target) 50 else 0
            }
            u to score
        }.minByOrNull { it.second }?.first
    }

    private fun startJob(urls: List<String>, referer: String?) {
        saveCookies()
        DownloadService.start(this, urls, referer)
        toast("Download started — see notification")
    }

    override fun onPause() {
        saveCookies()
        super.onPause()
    }

    override fun onDestroy() {
        b.web.destroy()
        super.onDestroy()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
