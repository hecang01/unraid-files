package com.nasdrop.unraid.ui

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.nasdrop.unraid.R
import com.nasdrop.unraid.databinding.ItemEntryBinding
import com.nasdrop.unraid.util.Fmt
import com.nasdrop.unraid.webdav.DavEntry
import java.text.Collator
import java.util.Locale

class EntryAdapter(
    private val onItemClick: (DavEntry) -> Unit,
    private val onItemLongClick: (DavEntry) -> Unit
) : ListAdapter<DavEntry, EntryAdapter.Holder>(DIFF) {

    private val selectedPaths = LinkedHashSet<String>()

    var inSelectionMode: Boolean = false
        private set

    val selectedCount: Int get() = selectedPaths.size

    fun selectedEntries(): List<DavEntry> = currentList.filter { it.path in selectedPaths }

    /** 长按进入多选，并把当前项作为第一项选中的项目。 */
    fun beginSelection(path: String) {
        inSelectionMode = true
        selectedPaths.clear()
        selectedPaths.add(path)
        refreshRows()
    }

    fun toggleSelection(path: String) {
        if (!selectedPaths.remove(path)) selectedPaths.add(path)
        inSelectionMode = selectedPaths.isNotEmpty()
        refreshRows()
    }

    fun selectAll() {
        if (!inSelectionMode) return
        selectedPaths.clear()
        currentList.forEach { selectedPaths.add(it.path) }
        refreshRows()
    }

    fun clearSelection() {
        if (!inSelectionMode && selectedPaths.isEmpty()) return
        inSelectionMode = false
        selectedPaths.clear()
        refreshRows()
    }

    fun submit(entries: List<DavEntry>) {
        val sorted = sorted(entries)
        // 刷新或返回上级后，已不存在的条目要从选中集合里剔除
        val available = sorted.mapTo(HashSet()) { it.path }
        selectedPaths.retainAll(available)
        if (selectedPaths.isEmpty()) inSelectionMode = false
        submitList(sorted)
    }

    private fun refreshRows() {
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
    }

    private fun sorted(entries: List<DavEntry>): List<DavEntry> {
        val collator = Collator.getInstance(Locale.CHINA)
        val comparator = compareBy<DavEntry> { !it.isDirectory }
            .thenComparator { a, b -> collator.compare(a.name, b.name) }
        return entries.sortedWith(comparator)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class Holder(private val binding: ItemEntryBinding) : RecyclerView.ViewHolder(binding.root) {

        private val selectionColor = MaterialColors.getColor(
            binding.root,
            com.google.android.material.R.attr.colorSecondaryContainer
        )

        fun bind(item: DavEntry) {
            val selected = inSelectionMode && item.path in selectedPaths

            binding.name.text = item.name
            binding.subtitle.text = Fmt.subtitle(item.isDirectory, item.size, item.lastModified)
            binding.icon.setImageResource(if (item.isDirectory) R.drawable.ic_folder else R.drawable.ic_file)
            binding.icon.alpha = if (item.isDirectory) 1f else 0.7f

            binding.root.setBackgroundColor(if (selected) selectionColor else Color.TRANSPARENT)
            binding.check.isVisible = selected

            binding.root.setOnClickListener { onItemClick(item) }
            binding.root.setOnLongClickListener {
                onItemLongClick(item)
                true
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<DavEntry>() {
            override fun areItemsTheSame(oldItem: DavEntry, newItem: DavEntry) = oldItem.path == newItem.path
            override fun areContentsTheSame(oldItem: DavEntry, newItem: DavEntry) = oldItem == newItem
        }
    }
}
