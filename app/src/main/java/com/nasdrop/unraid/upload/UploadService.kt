package com.nasdrop.unraid.upload

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import com.nasdrop.unraid.R
import com.nasdrop.unraid.data.Prefs
import com.nasdrop.unraid.util.friendly
import com.nasdrop.unraid.webdav.DavPath
import com.nasdrop.unraid.webdav.DavRepo
import com.nasdrop.unraid.webdav.WebDavClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 前台服务：把分享进来的文件依次 PUT 到 Alist 的固定目录。
 * 选前台服务而非 WorkManager，是因为分享链路要求「立刻开始、可见进度」。
 */
class UploadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val readyDirs = HashSet<String>()

    @Volatile
    private var lastNotifyAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val paths = intent?.getStringArrayListExtra(EXTRA_PATHS).orEmpty()
        val names = intent?.getStringArrayListExtra(EXTRA_NAMES).orEmpty()
        val remoteDir = intent?.getStringExtra(EXTRA_DIR).orEmpty()
        if (paths.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }

        Notifications.ensureChannel(this)
        val initial = Notifications.progress(
            this,
            getString(R.string.notif_uploading) + " 0/" + paths.size,
            0,
            paths.size,
            true
        )
        runCatching {
            ServiceCompat.startForeground(
                this,
                Notifications.ID_PROGRESS,
                initial,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        }.onFailure { Log.w(TAG, "startForeground 失败", it) }

        job?.cancel()
        job = scope.launch { runUpload(paths, names, remoteDir) }
        return START_NOT_STICKY
    }

    private suspend fun runUpload(paths: List<String>, names: List<String>, remoteDir: String) {
        var success = 0
        var failure = 0
        var firstError: String? = null
        var lastDir = remoteDir

        try {
            val config = Prefs.load(this)
            val client = DavRepo.client(this)
            val targetDir = DavPath.join(config.rootPath, remoteDir)
            lastDir = targetDir
            ensureDirectory(client, targetDir)

            for ((index, path) in paths.withIndex()) {
                val file = File(path)
                val wanted = names.getOrNull(index) ?: file.name
                try {
                    notify(index, paths.size, wanted, 0, file.length(), true)
                    val finalName = resolveName(client, targetDir, wanted)
                    val remotePath = DavPath.join(targetDir, finalName)
                    client.put(
                        remotePath,
                        ProgressRequestBody(file) { sent, total ->
                            notify(index, paths.size, finalName, sent, total, false)
                        }
                    )
                    success++
                    file.delete()
                } catch (t: Throwable) {
                    failure++
                    if (firstError == null) firstError = t.friendly()
                    Log.w(TAG, "上传失败: $wanted", t)
                }
            }
        } catch (t: Throwable) {
            failure = paths.size
            if (firstError == null) firstError = t.friendly()
            Log.w(TAG, "上传流程中断", t)
        }

        val summary = buildString {
            append(getString(R.string.notif_upload_summary, success, failure))
            if (!firstError.isNullOrBlank()) append("：").append(firstError)
            if (lastDir.isNotBlank()) append("\n目标目录：").append(DavPath.display(lastDir))
        }
        Notifications.result(this, failure == 0, summary)

        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notify(index: Int, total: Int, name: String, sent: Long, size: Long, indeterminate: Boolean) {
        val now = System.currentTimeMillis()
        if (!indeterminate && now - lastNotifyAt < 350L && sent < size) return
        lastNotifyAt = now
        val percent = if (size > 0) ((sent * 100) / size).toInt() else 0
        val text = "${index + 1}/$total  $name  $percent%"
        val notification = Notifications.progress(this, text, percent, 100, indeterminate)
        runCatching {
            getSystemService(android.app.NotificationManager::class.java)
                ?.notify(Notifications.ID_PROGRESS, notification)
        }
    }

    private fun ensureDirectory(client: WebDavClient, path: String) {
        if (path.isEmpty()) return
        var current = ""
        for (segment in DavPath.segments(path)) {
            current = DavPath.join(current, segment)
            if (current in readyDirs) continue
            if (client.stat(current) == null) client.mkcol(current)
            readyDirs.add(current)
        }
    }

    /** 同名文件不覆盖：追加时间戳后缀。 */
    private fun resolveName(client: WebDavClient, dir: String, wanted: String): String {
        val candidate = wanted.ifBlank { "shared_file" }
        if (client.stat(DavPath.join(dir, candidate)) == null) return candidate

        val dot = candidate.lastIndexOf('.')
        val base = if (dot > 0) candidate.substring(0, dot) else candidate
        val extension = if (dot > 0) candidate.substring(dot) else ""
        val stamp = SimpleDateFormat("MMdd_HHmmss", Locale.US).format(Date())

        var name = "${base}_$stamp$extension"
        var counter = 2
        while (client.stat(DavPath.join(dir, name)) != null && counter <= 50) {
            name = "${base}_${stamp}_$counter$extension"
            counter++
        }
        return name
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "UploadService"
        private const val EXTRA_PATHS = "paths"
        private const val EXTRA_NAMES = "names"
        private const val EXTRA_DIR = "dir"

        fun start(context: Context, files: List<File>, names: List<String>, remoteDir: String) {
            if (files.isEmpty()) return
            val intent = Intent(context, UploadService::class.java)
                .putStringArrayListExtra(EXTRA_PATHS, ArrayList(files.map { it.absolutePath }))
                .putStringArrayListExtra(EXTRA_NAMES, ArrayList(names))
                .putExtra(EXTRA_DIR, remoteDir)
            context.startForegroundService(intent)
        }
    }
}
