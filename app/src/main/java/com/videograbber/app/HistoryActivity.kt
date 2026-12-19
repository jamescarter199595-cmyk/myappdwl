package com.videograbber.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.videograbber.app.databinding.ActivityHistoryBinding
import com.videograbber.app.databinding.RowHistoryBinding
import java.text.DateFormat
import java.util.Date

class HistoryActivity : AppCompatActivity() {

    private lateinit var b: ActivityHistoryBinding
    private lateinit var adapter: HistoryAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityHistoryBinding.inflate(layoutInflater)
        setContentView(b.root)

        adapter = HistoryAdapter(this, HistoryStore.all(this), ::openEntry, ::removeEntry)
        b.list.adapter = adapter
        b.list.emptyView = b.empty
        b.btnClear.setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage("Clear the history list? (Downloaded files are not deleted.)")
                .setPositiveButton("Clear") { _, _ -> HistoryStore.clear(this); reload() }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        adapter.items = HistoryStore.all(this)
        adapter.notifyDataSetChanged()
    }

    private fun openEntry(e: HistoryStore.Entry) {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(e.uri), e.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(i)
        } catch (_: Exception) {
            Toast.makeText(this, "Can't open: file was moved/deleted or no app can play it.", Toast.LENGTH_LONG).show()
        }
    }

    private fun removeEntry(e: HistoryStore.Entry) {
        HistoryStore.remove(this, e)
        reload()
    }
}

class HistoryAdapter(
    private val ctx: Context,
    var items: List<HistoryStore.Entry>,
    private val onOpen: (HistoryStore.Entry) -> Unit,
    private val onRemove: (HistoryStore.Entry) -> Unit
) : BaseAdapter() {

    private val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = if (convertView != null) RowHistoryBinding.bind(convertView)
        else RowHistoryBinding.inflate(LayoutInflater.from(ctx), parent, false)
        val e = items[position]
        val kind = when {
            e.mime.startsWith("video/") -> "Video"
            e.mime.startsWith("audio/") -> "Audio"
            else -> "Document"
        }
        row.txtName.text = e.name
        row.txtMeta.text = "$kind · ${fmt.format(Date(e.time))}"
        row.btnOpen.text = if (kind == "Document") "Open" else "▶ Play"
        row.btnOpen.setOnClickListener { onOpen(e) }
        row.btnRemove.setOnClickListener { onRemove(e) }
        return row.root
    }
}
