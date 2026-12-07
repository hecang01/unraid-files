package com.nasdrop.unraid.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.nasdrop.unraid.R
import com.nasdrop.unraid.data.Config
import com.nasdrop.unraid.data.Prefs
import com.nasdrop.unraid.databinding.ActivitySettingsBinding
import com.nasdrop.unraid.util.Insets
import com.nasdrop.unraid.util.friendly
import com.nasdrop.unraid.webdav.DavPath
import com.nasdrop.unraid.webdav.WebDavClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
}
