package com.nasdrop.unraid.ui

import android.widget.ArrayAdapter
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nasdrop.unraid.R
import com.nasdrop.unraid.databinding.DialogFolderPickerBinding
import com.nasdrop.unraid.util.friendly
import com.nasdrop.unraid.webdav.DavEntry
import com.nasdrop.unraid.webdav.DavPath
import com.nasdrop.unraid.webdav.DavRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 远程目录选择器：逐级浏览 WebDAV 目录，用于设置「默认转发保存目录」。
 * 返回的路径是相对「远程根目录」的路径，空字符串代表根目录本身。
 */
class FolderPickerDialog(
    private val activity: AppCompatActivity,
    startPath: String,
    private val onPicked: (String) -> Unit
) {

    private val binding = DialogFolderPickerBinding.inflate(activity.layoutInflater)
    private val directories = mutableListOf<DavEntry>()
    private val labels = mutableListOf<String>()
    private val adapter = ArrayAdapter<String>(activity, android.R.layout.simple_list_item_1, labels)

    private var currentPath = DavPath.join(startPath)
    private var dialog: AlertDialog? = null

    fun show() {
        binding.list.adapter = adapter
        binding.list.setOnItemClickListener { _, _, position, _ ->
            if (currentPath.isNotEmpty() && position == 0) {
                load(DavPath.parent(currentPath))
            } else {
                val index = if (currentPath.isEmpty()) position else position - 1
                directories.getOrNull(index)?.let { load(it.path) }
            }
        }

        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.picker_title)
            .setView(binding.root)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.picker_choose) { _, _ -> onPicked(currentPath) }
            .create()
        dialog?.show()

        load(currentPath)
    }

    private fun load(path: String) {
        currentPath = DavPath.join(path)
        binding.path.text = DavPath.display(currentPath)
        binding.progress.isVisible = true
        binding.hint.isVisible = false

        activity.lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    DavRepo.client(activity).list(DavRepo.absolute(activity, currentPath))
                }
            }
            binding.progress.isVisible = false

            result.onSuccess { entries ->
                directories.clear()
                directories.addAll(entries.filter { it.isDirectory })
                labels.clear()
                if (currentPath.isNotEmpty()) labels.add("↑ " + activity.getString(R.string.picker_up))
                labels.addAll(directories.map { it.name })
                adapter.notifyDataSetChanged()
                binding.hint.isVisible = directories.isEmpty()
                if (directories.isEmpty()) binding.hint.text = activity.getString(R.string.picker_empty)
            }.onFailure { error ->
                directories.clear()
                labels.clear()
                adapter.notifyDataSetChanged()
                binding.hint.isVisible = true
                binding.hint.text = error.friendly()
                // 目录已被删除或改名时，回退到上一级，避免卡在不存在的位置
                if (currentPath.isNotEmpty()) load(DavPath.parent(currentPath))
            }
        }
    }
}
