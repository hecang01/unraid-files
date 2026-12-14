package com.nasdrop.unraid.ui

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nasdrop.unraid.R
import com.nasdrop.unraid.data.Config
import com.nasdrop.unraid.data.Prefs
import com.nasdrop.unraid.databinding.ActivitySettingsBinding
import com.nasdrop.unraid.util.Insets
import com.nasdrop.unraid.util.UploadLog
import com.nasdrop.unraid.util.friendly
import com.nasdrop.unraid.webdav.DavPath
import com.nasdrop.unraid.webdav.WebDavClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        Insets.applySystemBars(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val config = Prefs.load(this)
        binding.server.setText(config.serverUrl)
        binding.user.setText(config.username)
        binding.pass.setText(config.password)
        binding.rootPath.setText(config.rootPath)
        binding.uploadDir.setText(config.uploadDir)
        binding.insecure.isChecked = config.allowInsecure

        binding.save.setOnClickListener { save() }
        binding.test.setOnClickListener { testConnection() }
        binding.testWrite.setOnClickListener { testWrite() }
        binding.viewLog.setOnClickListener { showRunLog() }
        binding.about.setOnClickListener { showAbout() }
        binding.pickDir.setOnClickListener {
            if (Prefs.load(this).configured) {
                FolderPickerDialog(this, binding.uploadDir.text?.toString().orEmpty()) { picked ->
                    binding.uploadDir.setText(picked)
                }.show()
            } else {
                binding.serverLayout.error = getString(R.string.settings_need_server)
            }
        }
    }

    private fun currentConfig(): Config = Config(
        serverUrl = binding.server.text?.toString().orEmpty().trim(),
        username = binding.user.text?.toString().orEmpty().trim(),
        password = binding.pass.text?.toString().orEmpty(),
        rootPath = binding.rootPath.text?.toString().orEmpty().trim(),
        uploadDir = binding.uploadDir.text?.toString().orEmpty().trim().trim('/'),
        allowInsecure = binding.insecure.isChecked
    )

    private fun save() {
        val config = currentConfig()
        if (config.serverUrl.isBlank()) {
            binding.serverLayout.error = getString(R.string.settings_need_server)
            return
        }
        binding.serverLayout.error = null
        Prefs.save(this, config)
        Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun testConnection() {
        val config = currentConfig()
        if (config.serverUrl.isBlank()) {
            binding.serverLayout.error = getString(R.string.settings_need_server)
            return
        }
        binding.serverLayout.error = null
        binding.testResult.isVisible = true
        binding.testResult.text = getString(R.string.settings_testing)
        binding.test.isEnabled = false

        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val client = WebDavClient(
                        config.serverUrl,
                        config.username,
                        config.password,
                        config.allowInsecure
                    )
                    client.list(DavPath.join(config.rootPath))
                }
            }
            binding.test.isEnabled = true
            result.onSuccess { entries ->
                binding.testResult.text = if (entries.isEmpty()) {
                    getString(R.string.settings_test_empty)
                } else {
                    getString(R.string.settings_test_ok, entries.size)
                }
            }.onFailure { error ->
                binding.testResult.text = error.friendly()
            }
        }
    }

    /**
     * 读取权限正常不代表能写入：Alist 存储可能被设为只读，或该账号没有上传权限。
     * 这里真实建目录 + PUT 一个探针文件 + 删除，一次把写链路走通。
     */
    private fun testWrite() {
        val config = currentConfig()
        if (config.serverUrl.isBlank()) {
            binding.serverLayout.error = getString(R.string.settings_need_server)
            return
        }
        binding.serverLayout.error = null
        binding.testResult.isVisible = true
        binding.testResult.text = getString(R.string.settings_write_testing)
        binding.testWrite.isEnabled = false

        lifecycleScope.launch {
            val targetDir = DavPath.join(config.rootPath, config.uploadDir)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val client = WebDavClient(
                        config.serverUrl,
                        config.username,
                        config.password,
                        config.allowInsecure
                    )
                    var partial = ""
                    for (segment in DavPath.segments(targetDir)) {
                        partial = DavPath.join(partial, segment)
                        if (client.stat(partial) == null) client.mkcol(partial)
                    }
                    val probe = DavPath.join(targetDir, ".unraiddrop_write_test")
                    client.put(probe, "ok".toRequestBody("text/plain".toMediaType()))
                    runCatching { client.delete(probe) }
                }
            }
            binding.testWrite.isEnabled = true
            result.onSuccess {
                binding.testResult.text =
                    getString(R.string.settings_write_ok) + " · " + DavPath.display(targetDir)
            }.onFailure { error ->
                binding.testResult.text = error.friendly()
            }
        }
    }

    private fun showRunLog() {
        val log = UploadLog.readAll(this)
        if (log.isBlank()) {
            Toast.makeText(this, R.string.settings_no_log, Toast.LENGTH_SHORT).show()
            return
        }
        val padding = (20 * resources.displayMetrics.density).toInt()
        val content = TextView(this).apply {
            text = log.takeLast(12000)
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setPadding(padding, padding, padding, padding)
        }
        val scroller = ScrollView(this).apply { addView(content) }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_view_log)
            .setView(scroller)
            .setPositiveButton(R.string.action_ok, null)
            .setNeutralButton(R.string.action_delete) { _, _ ->
                UploadLog.clear(this)
                Toast.makeText(this, R.string.settings_log_cleared, Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showAbout() {
        val info = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        val versionName = info?.versionName ?: "-"
        val versionCode = info?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 0L
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_about)
            .setMessage(getString(R.string.about_message, versionName, versionCode, packageName))
            .setPositiveButton(R.string.action_ok, null)
            .setNeutralButton(R.string.about_open_repo) { _, _ ->
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL)))
                }
            }
            .show()
    }

    private companion object {
        const val REPO_URL = "https://github.com/hecang01/unraid-files"
    }
}
