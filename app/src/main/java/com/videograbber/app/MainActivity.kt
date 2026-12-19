package com.videograbber.app

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.videograbber.app.databinding.ActivityMainBinding
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val prefs by lazy { getSharedPreferences("vg", Context.MODE_PRIVATE) }

    private val qualityLabels = listOf("720p (auto-pick)", "480p", "360p", "1080p", "Best available")
    private val qualityValues = listOf(720, 480, 360, 1080, 0)
    private val formatLabels = listOf("Video (MP4)", "Audio (MP3)", "Audio (M4A)")
    private val formatValues = listOf("video", "mp3", "m4a")

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                prefs.edit().putString("treeUri", uri.toString()).apply()
            } catch (e: Exception) {
                toast("Could not keep access to that folder: ${e.message}")
            }
            refreshFolderLabel()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.spinnerQuality.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, qualityLabels)
        b.spinnerQuality.setSelection(qualityValues.indexOf(prefs.getInt("height", 720)).coerceAtLeast(0))
        b.spinnerQuality.onItemSelectedListener = selector { prefs.edit().putInt("height", qualityValues[it]).apply() }

        b.spinnerFormat.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, formatLabels)
        b.spinnerFormat.setSelection(formatValues.indexOf(prefs.getString("mode", "video")).coerceAtLeast(0))
        b.spinnerFormat.onItemSelectedListener = selector {
            prefs.edit().putString("mode", formatValues[it]).apply()
            b.spinnerQuality.isEnabled = it == 0     // quality only matters for video
        }

        b.chkPlaylist.isChecked = prefs.getBoolean("playlist", false)
        b.chkPlaylist.setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("playlist", on).apply() }

        askPermissions()
        refreshFolderLabel()

        b.btnPaste.setOnClickListener { pasteClipboard() }
        b.btnDownload.setOnClickListener { startDownload() }
        b.btnCourse.setOnClickListener { startCourse() }
        b.btnCancel.setOnClickListener { DownloadService.cancel(this) }
        b.btnLogin.setOnClickListener { openBrowser() }
        b.btnCapture.setOnClickListener { openBrowser() }
        b.btnUpdate.setOnClickListener { updateEngine() }
        b.btnHistory.setOnClickListener { startActivity(Intent(this, HistoryActivity::class.java)) }
        b.btnFolder.setOnClickListener { folderMenu() }

        handleIntent(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                DownloadState.state.collect { s ->
                    b.progress.progress = s.progress
                    b.txtStatus.text = s.status
                    b.txtLog.text = s.log
                }
            }
        }
    }

    private fun selector(onPick: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) = onPick(pos)
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) {
            val urls = extractUrls(i.getStringExtra(Intent.EXTRA_TEXT).orEmpty())
            if (urls.isNotEmpty()) {
                b.inputUrl.setText(urls.joinToString("\n"))
                startDownload()          // a shared link starts immediately
            }
        }
    }

    private fun extractUrls(text: String): List<String> =
        Regex("""https?://[^\s"'<>]+""").findAll(text).map { it.value }.distinct().toList()

    private fun pasteClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (t.isNotBlank()) b.inputUrl.setText(t) else toast("Clipboard is empty")
    }

    private fun startDownload() {
        val urls = extractUrls(b.inputUrl.text.toString())
        if (urls.isEmpty()) { toast("Paste a valid http(s) link first"); return }
        DownloadService.start(this, urls, refererText())
    }

    private fun refererText(): String? = b.inputReferer.text.toString().trim().ifBlank { null }

    /** One tap: every video of the playlist/course URL + every PDF/document linked on that page. */
    private fun startCourse() {
        val url = extractUrls(b.inputUrl.text.toString()).firstOrNull()
        if (url == null) { toast("Paste the course / playlist link first"); return }
        DownloadService.start(this, listOf(url), refererText(), course = true)
    }

    private fun openBrowser() {
        val first = extractUrls(b.inputUrl.text.toString()).firstOrNull() ?: "https://www.google.com"
        startActivity(Intent(this, BrowserActivity::class.java).putExtra("url", first))
    }

    private fun folderMenu() {
        AlertDialog.Builder(this)
            .setTitle("Where to save")
            .setItems(arrayOf("Choose folder (SD card / external drive)…", "Use default (gallery / Downloads)")) { _, i ->
                if (i == 0) pickFolder.launch(null)
                else { prefs.edit().remove("treeUri").apply(); refreshFolderLabel() }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshFolderLabel() {
        val tree = prefs.getString("treeUri", null)
        b.txtFolder.text = if (tree == null) "Saving to: Movies / Music / Download → VideoGrabber"
        else "Saving to: " + (DocumentFile.fromTreeUri(this, Uri.parse(tree))?.name ?: "chosen folder")
    }

    private fun updateEngine() {
        toast("Updating engine…")
        lifecycleScope.launch {
            val msg = withContext(Dispatchers.IO) {
                try {
                    val s = YoutubeDL.getInstance().updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
                    "Engine update: $s"
                } catch (e: Exception) {
                    "Update failed: ${e.message}"
                }
            }
            toast(msg)
        }
    }

    private fun askPermissions() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
