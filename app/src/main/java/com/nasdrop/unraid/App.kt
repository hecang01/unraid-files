package com.nasdrop.unraid

import android.app.Application
import com.nasdrop.unraid.upload.Notifications
import com.nasdrop.unraid.util.UploadLog
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannel(this)
        pruneShareCache()
        installCrashHandler()
    }

    /**
     * 崩溃没有界面可看，把堆栈落到 crash.log，设置页可查看/复制，
     * 保留系统默认行为（继续抛出，由系统处理关闭）。
     */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val trace = StringWriter().also { writer ->
                    throwable.printStackTrace(PrintWriter(writer))
                }.toString()
                UploadLog.appendCrash(this, trace)
            }
            previous?.uncaughtException(thread, throwable)
        }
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
