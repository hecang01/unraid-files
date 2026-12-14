package com.nasdrop.unraid.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DividerItemDecoration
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
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val adapter = EntryAdapter(::onEntryClick, ::onEntryLongClick)

    private var currentPath: String = ""
    private var firstResume = true
    private var menuMode: Boolean? = null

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
        Insets.applySystemBars(binding.root)

        // 直接驱动 Toolbar：不再走 ActionBar 的 home 分发（它曾导致左上角返回点击无响应）
        binding.toolbar.setOnMenuItemClickListener { onOptionsItemSelected(it) }
        binding.toolbar.setNavigationOnClickListener { handleUp() }

        binding.list.layoutManager = LinearLayoutManager(this)
        // 甲：单线分隔，左侧让出图标列宽
        binding.list.addItemDecoration(
            DividerItemDecoration(this, DividerItemDecoration.VERTICAL).apply {
                ContextCompat.getDrawable(this@MainActivity, R.drawable.divider_list)?.let(::setDrawable)
            }
        )
        binding.list.adapter = adapter
        binding.refresh.setOnRefreshListener { reload() }
        binding.fab.setOnClickListener { pickFiles.launch(arrayOf("*/*")) }
        binding.fabNewFolder.setOnClickListener { createFolder() }

        // 启动默认落在「默认转发保存目录」，根目录由工具栏按钮进入
        currentPath = DavPath.join(Prefs.load(this).uploadDir)

        onBackPressedDispatcher.addCallback(this) { handleUp() }

        askNotificationPermission()
        ensureInitialDirectory()

        if (!Prefs.load(this).configured) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    /**
     * 首次进入默认转发目录时该目录可能还不存在（只有上传时才创建），
     * 这里先逐级补齐，避免一打开就报「路径不存在」。
     */
    private fun ensureInitialDirectory() {
        val config = Prefs.load(this)
        if (!config.configured || currentPath.isEmpty()) {
            reload()
            return
        }
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val client = DavRepo.client(this@MainActivity)
                    var partial = ""
                    for (segment in DavPath.segments(currentPath)) {
                        partial = DavPath.join(partial, segment)
                        val remote = DavRepo.absolute(this@MainActivity, partial)
                        if (client.stat(remote) == null) client.mkcol(remote)
                    }
                }
            }
            reload()
        }
    }

    override fun onResume() {
        super.onResume()
        if (firstResume) firstResume = false else reload()
    }

    // ------------------------------------------------------------------ 菜单

    /** 菜单结构只在「浏览 ↔ 多选」切换时重建，避免每次刷新都动菜单。 */
    private fun syncMenu() {
        val selecting = adapter.inSelectionMode
        if (menuMode != selecting) {
            menuMode = selecting
            val menu = binding.toolbar.menu
            menu.clear()
            menuInflater.inflate(
                if (selecting) R.menu.menu_selection else R.menu.menu_main,
                menu
            )
        }
        if (selecting) {
            val count = adapter.selectedCount
            val menu = binding.toolbar.menu
            menu.findItem(R.id.action_rename_selected)?.isEnabled = count == 1
            menu.findItem(R.id.action_forward_selected)?.isEnabled = count > 0
            menu.findItem(R.id.action_delete_selected)?.isEnabled = count > 0
            menu.findItem(R.id.action_download_selected)?.isEnabled = count > 0
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_root -> {
            navigate("")
            true
        }
        R.id.action_default_dir -> {
            navigate(DavPath.join(Prefs.load(this).uploadDir))
            true
        }
        R.id.action_refresh -> {
            reload()
            true
        }
        R.id.action_set_upload_dir -> {
            Prefs.updateUploadDir(this, DavPath.join(currentPath))
            snack(getString(R.string.upload_dir_updated, DavPath.display(currentPath)))
            updateChrome()
            true
        }
        R.id.action_settings -> {
            startActivity(Intent(this, SettingsActivity::class.java))
            true
        }
        R.id.action_select_all -> {
            adapter.selectAll()
            updateChrome()
            true
        }
        R.id.action_forward_selected -> {
            forwardSelection()
            true
        }
        R.id.action_download_selected -> {
            downloadSelection()
            true
        }
        R.id.action_delete_selected -> {
            deleteSelection()
            true
        }
        R.id.action_rename_selected -> {
            renameSelection()
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        handleUp()
        return true
    }

    // ------------------------------------------------------------------ 浏览

    /** 左上角返回 / 关闭，以及系统返回键的统一入口。 */
    private fun handleUp() {
        when {
            adapter.inSelectionMode -> exitSelection()
            currentPath.isNotEmpty() -> navigate(DavPath.parent(currentPath))
            else -> finish()
        }
    }

    private fun navigate(path: String) {
        adapter.clearSelection()
        currentPath = DavPath.join(path)
        reload()
    }

    private fun updateChrome() {
        val selecting = adapter.inSelectionMode
        val showUp = selecting || currentPath.isNotEmpty()

        binding.toolbar.title =
            if (selecting) getString(R.string.selected_count, adapter.selectedCount)
            else getString(R.string.app_name)
        binding.toolbar.subtitle = DavPath.display(currentPath)

        when {
            selecting -> binding.toolbar.setNavigationIcon(R.drawable.ic_close)
            showUp -> binding.toolbar.setNavigationIcon(R.drawable.ic_back)
            else -> binding.toolbar.navigationIcon = null
        }

        binding.fab.isVisible = !selecting
        binding.fabNewFolder.isVisible = !selecting
        syncMenu()
    }

    private fun exitSelection() {
        adapter.clearSelection()
        updateChrome()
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
                updateChrome()
                if (entries.isEmpty()) showEmpty(getString(R.string.empty_dir)) else showList()
            }.onFailure { error ->
                showEmpty(getString(R.string.loading_failed, error.friendly()))
            }
        }
    }

    private fun showEmpty(message: String) {
        adapter.submit(emptyList())
        updateChrome()
        binding.emptyText.text = message
        binding.emptyView.isVisible = true
    }

    private fun showList() {
        binding.emptyView.isVisible = false
    }

    private fun onEntryClick(entry: DavEntry) {
        if (adapter.inSelectionMode) {
            adapter.toggleSelection(entry.path)
            updateChrome()
            return
        }
        if (entry.isDirectory) navigate(entry.path) else downloadFile(entry)
    }

    /** 长按进入多选；已在多选态时则切换该项。 */
    private fun onEntryLongClick(entry: DavEntry) {
        if (adapter.inSelectionMode) {
            adapter.toggleSelection(entry.path)
        } else {
            adapter.beginSelection(entry.path)
        }
        updateChrome()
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

    // ------------------------------------------------------------------ 转发

    private fun forwardSelection() {
        val entries = adapter.selectedEntries().filter { !it.isDirectory }
        if (entries.isEmpty()) {
            snack(getString(R.string.batch_nothing_selected))
            return
        }
        forwardEntries(entries)
    }

    /**
     * 转发到微信 / QQ / 飞书等：远程文件必须先落到本地并授予读权限。
     * 微信一类应用既不接受 http(s) 直链，也不接受无法重复读取的 URI，
     * 因此这里下载到 cache/share 再走 FileProvider + ACTION_SEND(_MULTIPLE)。
     */
    private fun forwardEntries(entries: List<DavEntry>) {
        lifecycleScope.launch {
            binding.progress.isVisible = true
            snack(getString(R.string.forward_preparing))
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val client = DavRepo.client(this@MainActivity)
                    val dir = File(cacheDir, "share").apply { mkdirs() }
                    val stamp = System.currentTimeMillis()
                    entries.mapIndexed { index, entry ->
                        val file = File(dir, "${stamp}_${index}_${Ingest.sanitize(entry.name)}")
                        client.open(DavRepo.absolute(this@MainActivity, entry.path)).use { response ->
                            val body = response.body ?: error("服务器返回空内容")
                            file.outputStream().use { output ->
                                body.byteStream().use { it.copyTo(output, 64 * 1024) }
                            }
                        }
                        file
                    }
                }
            }
            binding.progress.isVisible = false

            result.onSuccess { files ->
                val uris = ArrayList(
                    files.map {
                        FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", it)
                    }
                )
                val mime = commonMimeType(entries)
                val send = if (uris.size == 1) {
                    Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        putExtra(Intent.EXTRA_STREAM, uris[0])
                    }
                } else {
                    Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                        type = mime
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    }
                }
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val chooser = Intent.createChooser(send, getString(R.string.action_forward))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                runCatching { startActivity(chooser) }
                    .onFailure { snack(getString(R.string.no_app_to_open)) }
            }.onFailure {
                snack(getString(R.string.download_failed, it.friendly()))
            }
        }
    }

    /** 多选转发时尽量给出一致的 MIME，类型混杂则退回通配类型。 */
    private fun commonMimeType(entries: List<DavEntry>): String {
        val types = entries.map { it.mimeType ?: "*/*" }.distinct()
        return if (types.size == 1) types.first() else "*/*"
    }

    // ------------------------------------------------------------------ 批量操作

    private fun downloadSelection() {
        val entries = adapter.selectedEntries().filter { !it.isDirectory }
        if (entries.isEmpty()) {
            snack(getString(R.string.batch_nothing_selected))
            return
        }
        lifecycleScope.launch {
            binding.progress.isVisible = true
            var success = 0
            var failure = 0
            withContext(Dispatchers.IO) {
                val client = DavRepo.client(this@MainActivity)
                entries.forEach { entry ->
                    runCatching {
                        Downloader.download(
                            this@MainActivity,
                            client,
                            DavRepo.absolute(this@MainActivity, entry.path),
                            entry.name
                        )
                    }.onSuccess { success++ }.onFailure { failure++ }
                }
            }
            binding.progress.isVisible = false
            exitSelection()
            snack(getString(R.string.download_batch_done, success, failure))
        }
    }

    private fun deleteSelection() {
        val entries = adapter.selectedEntries()
        if (entries.isEmpty()) {
            snack(getString(R.string.batch_nothing_selected))
            return
        }
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.confirm_delete_multi, entries.size))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_delete) { _, _ -> performDelete(entries) }
            .show()
    }

    private fun performDelete(entries: List<DavEntry>) {
        lifecycleScope.launch {
            binding.progress.isVisible = true
            var success = 0
            var failure = 0
            withContext(Dispatchers.IO) {
                val client = DavRepo.client(this@MainActivity)
                entries.forEach { entry ->
                    runCatching { client.delete(DavRepo.absolute(this@MainActivity, entry.path)) }
                        .onSuccess { success++ }
                        .onFailure { failure++ }
                }
            }
            binding.progress.isVisible = false
            exitSelection()
            snack(
                if (failure == 0) getString(R.string.deleted)
                else getString(R.string.delete_partial, success, failure)
            )
            reload()
        }
    }

    private fun renameSelection() {
        val entries = adapter.selectedEntries()
        when {
            entries.isEmpty() -> snack(getString(R.string.batch_nothing_selected))
            entries.size > 1 -> snack(getString(R.string.rename_needs_single))
            else -> renameItem(entries.first())
        }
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
                    exitSelection()
                    reload()
                }.onFailure { snack(it.friendly()) }
            }
        }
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
