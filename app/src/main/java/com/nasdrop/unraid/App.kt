package com.nasdrop.unraid

import android.app.Application
import com.nasdrop.unraid.upload.Notifications
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannel(this)
        pruneShareCache()
    }

    /** 转发用的临时文件不再需要长期保留，超过 24 小时清掉，避免缓存无限增长。 */
    private fun pruneShareCache() {
        runCatching {
            val dir = File(cacheDir, "share")
            if (!dir.exists()) return
            val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
            dir.listFiles()?.forEach { file ->
                if (file.lastModified() < cutoff) file.delete()
            }
        }
    }
}
