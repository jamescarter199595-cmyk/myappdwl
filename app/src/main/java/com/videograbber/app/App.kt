package com.videograbber.app

import android.app.Application
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // First launch unpacks python + yt-dlp + ffmpeg (a few seconds), so do it off the main thread.
        Thread {
            try {
                YoutubeDL.getInstance().init(this)
                FFmpeg.getInstance().init(this)
                Downloader.ready = true
            } catch (e: Exception) {
                Downloader.initError = e.message ?: e.toString()
            }
        }.start()
    }
}
