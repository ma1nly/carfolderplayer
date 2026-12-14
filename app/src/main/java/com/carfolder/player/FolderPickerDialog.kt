package com.carfolder.player

import android.app.Dialog
import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.carfolder.player.databinding.DialogFoldersBinding
import com.carfolder.player.databinding.ItemFolderBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Large-row subfolder browser that never goes above the configured music directory. */
class FolderPickerDialog(
    context: Context,
    private val scanner: FolderScanner,
    private val scope: CoroutineScope,
    private val tree: Uri,
    start: FolderPath,
    private val onPicked: (FolderPath) -> Unit,
) : Dialog(context, R.style.PickerDialog) {

    private val binding = DialogFoldersBinding.inflate(LayoutInflater.from(context))
    private var path: FolderPath = start
    private var folders: List<FolderNode> = emptyList()
    private var job: Job? = null

    init {
        setContentView(binding.root)
        binding.list.layoutManager = LinearLayoutManager(context)
        binding.list.adapter = Adapter()
        binding.up.setOnClickListener { if (path.size > 1) open(path.dropLast(1)) }
        binding.play.setOnClickListener { pick(path) }
        binding.close.setOnClickListener { dismiss() }
        setOnDismissListener { job?.cancel() }
        // Show the current folder's siblings, which is what a driver usually wants.
        open(if (start.size > 1) start.dropLast(1) else start)
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun open(target: FolderPath) {
        job?.cancel()
        job = scope.launch {
            try {
                val listing = scanner.list(tree, target.last().docId)
                path = target
                folders = listing.folders
                binding.path.text = target.joinToString(" / ") { it.name }
                binding.up.isEnabled = target.size > 1
                binding.up.alpha = if (target.size > 1) 1f else 0.3f
                binding.list.adapter?.notifyDataSetChanged()
                binding.list.scrollToPosition(0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, R.string.storage_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun pick(target: FolderPath) {
        onPicked(target)
        dismiss()
    }

    /** Tap: open a folder with subfolders, or play a folder without them. */
    private fun select(node: FolderNode) {
        val target = path + node
        job?.cancel()
        job = scope.launch {
            try {
                if (scanner.list(tree, node.docId).folders.isEmpty()) pick(target) else open(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, R.string.storage_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = folders.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val holder = Holder(ItemFolderBinding.inflate(LayoutInflater.from(parent.context), parent, false).root)
            holder.name.setOnClickListener {
                folders.getOrNull(holder.bindingAdapterPosition)?.let(::select)
            }
            return holder
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.name.text = folders[position].name
        }
    }

    private class Holder(val name: TextView) : RecyclerView.ViewHolder(name)
}
