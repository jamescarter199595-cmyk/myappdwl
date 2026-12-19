package com.videograbber.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object HistoryStore {
    data class Entry(val name: String, val uri: String, val mime: String, val time: Long, val src: String)

    private fun file(ctx: Context) = File(ctx.filesDir, "history.json")

    private fun read(ctx: Context): MutableList<Entry> {
        val f = file(ctx)
        if (!f.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(f.readText())
            MutableList(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Entry(o.getString("name"), o.getString("uri"), o.getString("mime"), o.getLong("time"), o.optString("src"))
            }
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun write(ctx: Context, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("name", it.name).put("uri", it.uri).put("mime", it.mime)
                .put("time", it.time).put("src", it.src))
        }
        file(ctx).writeText(arr.toString())
    }

    @Synchronized fun add(ctx: Context, e: Entry) {
        val l = read(ctx); l.add(e); write(ctx, l.takeLast(500))
    }

    @Synchronized fun all(ctx: Context): List<Entry> = read(ctx).reversed()

    @Synchronized fun remove(ctx: Context, e: Entry) {
        val l = read(ctx); l.removeAll { it.uri == e.uri && it.time == e.time }; write(ctx, l)
    }

    @Synchronized fun clear(ctx: Context) { file(ctx).delete() }
}
