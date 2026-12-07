package com.nasdrop.unraid.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.nasdrop.unraid.R
import com.nasdrop.unraid.data.Prefs
import com.nasdrop.unraid.databinding.ActivityMainBinding
import com.nasdrop.unraid.upload.UploadService
import com.nasdrop.unraid.util.Downloader
import com.nasdrop.unraid.util.Ingest
import com.nasdrop.unraid.util.Insets
import com.nasdrop.unraid.util.friendly
import com.nasdrop.unraid.webdav.DavEntry
import com.nasdrop.unraid.webdav.DavPath
import com.nasdrop.unraid.webdav.DavRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val adapter = EntryAdapter(::onEntryClick, ::onEntryLongClick)

    private var currentPath: String = ""
    private var firstResume = true

    private val pickFiles =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) uploadPicked(uris)
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        Insets.applySystemBars(binding.root)

        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        binding.refresh.setOnRefreshListener { reload() }
        binding.fab.setOnClickListener { pickFiles.launch(arrayOf("*/*")) }

        onBackPressedDispatcher.addCallback(this) {
            if (currentPath.isNotEmpty()) navigate(DavPath.parent(currentPath)) else finish()
        }

        askNotificationPermission()
        reload()

        if (!Prefs.load(this).configured) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        if (firstResume) firstResume = false else reload()
    }

    // ------------------------------------------------------------------ 菜单

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_new_folder -> {
            createFolder()
            true
        }
        R.id.action_refresh -> {
            reload()
            true
        }
        R.id.action_set_upload_dir -> {
            Prefs.updateUploadDir(this, DavPath.join(currentPath))
            snack(getString(R.string.upload_dir_updated, DavPath.display(currentPath)))
            true
        }
        R.id.action_settings -> {
            startActivity(Intent(this, SettingsActivity::class.java))
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        if (currentPath.isNotEmpty()) {
            navigate(DavPath.parent(currentPath))
            return true
        }
        return super.onSupportNavigateUp()
    }

    // ------------------------------------------------------------------ 浏览

    private fun navigate(path: String) {
        currentPath = DavPath.join(path)
        updateChrome()
        reload()
    }

    private fun updateChrome() {
        binding.toolbar.subtitle = DavPath.display(currentPath)
        supportActionBar?.setDisplayHomeAsUpEnabled(currentPath.isNotEmpty())
    }

    private fun reload() {
        updateChrome()
        val config = Prefs.load(this)
        if (!config.configured) {
            binding.refresh.isRefreshing = false
            showEmpty(getString(R.string.not_configured))
            return
        }
        lifecycleScope.launch {
            binding.progress.isVisible = true
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    DavRepo.client(this@MainActivity).list(DavRepo.absolute(this@MainActivity, currentPath))
                }
            }
            binding.progress.isVisible = false
            binding.refresh.isRefreshing = false
            result.onSuccess { entries ->
                adapter.submit(entries)
                if (entries.isEmpty()) showEmpty(getString(R.string.empty_dir)) else showList()
            }.onFailure { error ->
                showEmpty(getString(R.string.loading_failed, error.friendly()))
            }
        }
    }

    private fun showEmpty(message: String) {
        adapter.submit(emptyList())
        binding.emptyText.text = message
        binding.emptyView.isVisible = true
    }

    private fun showList() {
        binding.emptyView.isVisible = false
    }

    private fun onEntryClick(entry: DavEntry) {
        if (entry.isDirectory) navigate(entry.path) else downloadFile(entry)
    }

    private fun onEntryLongClick(entry: DavEntry) {
        val actions = if (entry.isDirectory) {
            arrayOf(getString(R.string.action_rename), getString(R.string.action_delete))
        } else {
            arrayOf(
                getString(R.string.action_download),
                getString(R.string.action_rename),
                getString(R.string.action_delete)
            )
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(entry.name)
            .setItems(actions) { _, index ->
                when {
                    entry.isDirectory && index == 0 -> renameItem(entry)
                    entry.isDirectory -> confirmDelete(entry)
                    index == 0 -> downloadFile(entry)
                    index == 1 -> renameItem(entry)
                    else -> confirmDelete(entry)
                }
            }
            .show()
    }

    // ------------------------------------------------------------------ 下载

    private fun downloadFile(entry: DavEntry) {
        lifecycleScope.launch {
            binding.progress.isVisible = true
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    Downloader.download(
                        this@MainActivity,
                        DavRepo.client(this@MainActivity),
                        DavRepo.absolute(this@MainActivity, entry.path),
                        entry.name
                    )
                }
            }
            binding.progress.isVisible = false
            result.onSuccess { uri ->
                Snackbar.make(binding.root, R.string.downloaded, Snackbar.LENGTH_LONG)
                    .setAction(R.string.action_open) { openFile(uri, entry) }
                    .show()
            }.onFailure {
                snack(getString(R.string.download_failed, it.friendly()))
            }
        }
    }

    private fun openFile(uri: Uri, entry: DavEntry) {
        val mime = contentResolver.getType(uri) ?: entry.mimeType ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(intent) }
            .onFailure { snack(getString(R.string.no_app_to_open)) }
    }

    // ------------------------------------------------------------------ 上传

    private fun uploadPicked(uris: List<Uri>) {
        val target = currentPath.ifEmpty { Prefs.load(this).uploadDir }
        lifecycleScope.launch {
            binding.progress.isVisible = true
            val payloads = withContext(Dispatchers.IO) { Ingest.fromUris(this@MainActivity, uris) }
            binding.progress.isVisible = false
            if (payloads.isEmpty()) {
                snack(getString(R.string.share_no_data))
                return@launch
            }
            UploadService.start(this@MainActivity, payloads.map { it.file }, payloads.map { it.name }, target)
            snack(getString(R.string.upload_started))
        }
    }

    // ------------------------------------------------------------------ 编辑操作

    private fun createFolder() {
        inputDialog(getString(R.string.dialog_new_folder), "") { raw ->
            val name = Ingest.sanitize(raw)
            if (name.isBlank()) return@inputDialog
            lifecycleScope.launch {
                binding.progress.isVisible = true
                val result = runCatching {
                    withContext(Dispatchers.IO) {
                        DavRepo.client(this@MainActivity)
                            .mkcol(DavRepo.absolute(this@MainActivity, DavPath.join(currentPath, name)))
                    }
                }
                binding.progress.isVisible = false
                result.onSuccess {
                    snack(getString(R.string.created))
                    reload()
                }.onFailure { snack(it.friendly()) }
            }
        }
    }

    private fun renameItem(entry: DavEntry) {
        inputDialog(getString(R.string.dialog_rename), entry.name) { raw ->
            val name = Ingest.sanitize(raw)
            if (name.isBlank() || name == entry.name) return@inputDialog
            lifecycleScope.launch {
                binding.progress.isVisible = true
                val result = runCatching {
                    withContext(Dispatchers.IO) {
                        val client = DavRepo.client(this@MainActivity)
                        client.move(
                            DavRepo.absolute(this@MainActivity, entry.path),
                            DavRepo.absolute(this@MainActivity, DavPath.join(DavPath.parent(entry.path), name))
                        )
                    }
                }
                binding.progress.isVisible = false
                result.onSuccess {
                    snack(getString(R.string.renamed))
                    reload()
                }.onFailure { snack(it.friendly()) }
            }
        }
    }

    private fun confirmDelete(entry: DavEntry) {
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.confirm_delete, entry.name))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_delete) { _, _ ->
                lifecycleScope.launch {
                    binding.progress.isVisible = true
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            DavRepo.client(this@MainActivity)
                                .delete(DavRepo.absolute(this@MainActivity, entry.path))
                        }
                    }
                    binding.progress.isVisible = false
                    result.onSuccess {
                        snack(getString(R.string.deleted))
                        reload()
                    }.onFailure { snack(it.friendly()) }
                }
            }
            .show()
    }

    private fun inputDialog(title: String, initial: String, onConfirm: (String) -> Unit) {
        val input = AppCompatEditText(this).apply {
            setText(initial)
            setSelection(initial.length)
            setSingleLine()
        }
        val container = FrameLayout(this).apply {
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, 0)
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(R.string.action_save) { _, _ -> onConfirm(input.text?.toString().orEmpty()) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun snack(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
