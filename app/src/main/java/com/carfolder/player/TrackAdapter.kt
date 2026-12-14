package com.carfolder.player

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.carfolder.player.databinding.ItemTrackBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class TrackAdapter(
    private val scanner: FolderScanner,
    private val scope: CoroutineScope,
    private val onClick: (Int) -> Unit,
) : RecyclerView.Adapter<TrackAdapter.Holder>() {

    private var tracks: List<AudioFile> = emptyList()
    private var active = -1

    class Holder(val binding: ItemTrackBinding) : RecyclerView.ViewHolder(binding.root) {
        var job: Job? = null
    }

    fun submit(list: List<AudioFile>) {
        if (list === tracks) return
        tracks = list
        active = -1
        notifyDataSetChanged()
    }

    fun setActive(index: Int) {
        if (index == active) return
        val old = active
        active = index
        if (old in tracks.indices) notifyItemChanged(old)
        if (index in tracks.indices) notifyItemChanged(index)
    }

    override fun getItemCount() = tracks.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val holder = Holder(ItemTrackBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        holder.binding.root.setOnClickListener {
            val position = holder.bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) onClick(position)
        }
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val file = tracks[position]
        holder.job?.cancel()
        holder.binding.root.isActivated = position == active
        holder.binding.number.text = "%02d".format(position + 1)

        val cached = scanner.cachedTags(file.uri)
        bindTags(holder, file, cached)
        if (cached == null) {
            holder.job = scope.launch {
                delay(120) // skip rows that are only flung past
                bindTags(holder, file, scanner.tags(file.uri))
            }
        }
    }

    override fun onViewRecycled(holder: Holder) {
        holder.job?.cancel()
    }

    private fun bindTags(holder: Holder, file: AudioFile, tags: TrackTags?) {
        holder.binding.trackTitle.text = tags?.title ?: file.baseName
        holder.binding.trackArtist.text = tags?.artist.orEmpty()
        holder.binding.trackDuration.text = tags?.durationMs?.takeIf { it > 0 }?.let(::formatTime).orEmpty()
    }
}
