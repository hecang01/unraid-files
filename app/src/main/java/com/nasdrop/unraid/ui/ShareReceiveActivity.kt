package com.nasdrop.unraid.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.nasdrop.unraid.R
import com.nasdrop.unraid.data.Prefs
import com.nasdrop.unraid.databinding.ActivityShareBinding
import com.nasdrop.unraid.upload.UploadService
import com.nasdrop.unraid.util.Ingest
import com.nasdrop.unraid.util.UploadLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 微信 / QQ / 浏览器等「分享」入口。
 * 职责极简：把 content:// 落到缓存目录，然后把本地路径交给 UploadService，随即关闭。
 */
class ShareReceiveActivity : AppCompatActivity() {

    private lateinit var binding: ActivityShareBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityShareBinding.inflate(layoutInflater)
        setContentView(binding.root)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val config = Prefs.load(this)
        if (!config.configured) {
            UploadLog.append(this, "收到分享，但尚未配置服务器")
            toast(getString(R.string.not_configured))
            startActivity(Intent(this, SettingsActivity::class.java))
            finish()
            return
        }

        val uris = collectUris(intent)
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        UploadLog.append(
            this,
            "收到分享 action=${intent?.action} uris=${uris.size} 有文本=${!text.isNullOrBlank()} 目标目录=[${config.uploadDir}]"
        )
        if (uris.isEmpty() && text.isNullOrBlank()) {
            toast(getString(R.string.share_no_data))
            finish()
            return
        }

        scope.launch {
            val payloads = withContext(Dispatchers.IO) {
                val copied = Ingest.fromUris(this@ShareReceiveActivity, uris) { done, total ->
                    runOnUiThread {
                        binding.message.text = getString(R.string.share_preparing_progress, done, total)
                    }
                }
                if (copied.isEmpty() && !text.isNullOrBlank()) {
                    listOfNotNull(Ingest.fromText(this@ShareReceiveActivity, text))
                } else {
                    copied
                }
            }

            UploadLog.append(
                this@ShareReceiveActivity,
                "落盘完成，可上传 ${payloads.size} 个：" + payloads.joinToString { "${it.name}(${it.file.length()}B)" }
            )
            if (payloads.isEmpty()) {
                toast(getString(R.string.share_no_data))
                finish()
                return@launch
            }

            runCatching {
                UploadService.start(
                    this@ShareReceiveActivity,
                    payloads.map { it.file },
                    payloads.map { it.name },
                    config.uploadDir
                )
            }.onSuccess {
                UploadLog.append(this@ShareReceiveActivity, "UploadService 已启动")
            }.onFailure {
                UploadLog.append(
                    this@ShareReceiveActivity,
                    "UploadService 启动失败：${it.javaClass.simpleName} ${it.message}"
                )
                toast(getString(R.string.notif_upload_failed))
                finish()
                return@launch
            }

            toast(getString(R.string.share_started, payloads.size))
            finish()
        }
    }

    @Suppress("DEPRECATION")
    private fun collectUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val result = LinkedHashSet<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)?.let(result::add)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let(result::addAll)
            }
        }
        intent.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) {
                clip.getItemAt(index).uri?.let(result::add)
            }
        }
        return result.toList()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
