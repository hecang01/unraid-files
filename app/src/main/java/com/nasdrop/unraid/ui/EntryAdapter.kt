package com.nasdrop.unraid.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.nasdrop.unraid.R
import com.nasdrop.unraid.databinding.ItemEntryBinding
import com.nasdrop.unraid.util.Fmt
import com.nasdrop.unraid.webdav.DavEntry
import java.text.Collator
import java.util.Locale

class EntryAdapter(
    private val onClick: (DavEntry) -> Unit,
    private val onLongClick: (DavEntry) -> Unit
) : ListAdapter<DavEntry, EntryAdapter.Holder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    fun submit(entries: List<DavEntry>) {
        submitList(sorted(entries))
    }

    private fun sorted(entries: List<DavEntry>): List<DavEntry> {
        val collator = Collator.getInstance(Locale.CHINA)
        val comparator = compareBy<DavEntry> { !it.isDirectory }
            .thenComparator { a, b -> collator.compare(a.name, b.name) }
        return entries.sortedWith(comparator)
    }

    inner class Holder(private val binding: ItemEntryBinding) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: DavEntry) {
            binding.name.text = item.name
            binding.subtitle.text = Fmt.subtitle(item.isDirectory, item.size, item.lastModified)
            binding.icon.setImageResource(if (item.isDirectory) R.drawable.ic_folder else R.drawable.ic_file)
            binding.icon.alpha = if (item.isDirectory) 1f else 0.7f
            binding.root.setOnClickListener { onClick(item) }
            binding.root.setOnLongClickListener {
                onLongClick(item)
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
