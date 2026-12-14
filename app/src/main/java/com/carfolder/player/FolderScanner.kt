package com.carfolder.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.charset.Charset
import kotlin.coroutines.coroutineContext

data class AudioFile(val docId: String, val name: String, val uri: Uri) {
    val baseName: String get() = name.substringBeforeLast('.')
}

data class Listing(val folders: List<FolderNode>, val files: List<AudioFile>)

data class TrackTags(val title: String?, val artist: String?, val album: String?, val durationMs: Long)

/** "2 - b" sorts before "10 - a"; case-insensitive. */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (a[i].isDigit() && b[j].isDigit()) {
                var endA = i
                var endB = j
                while (endA < a.length && a[endA].isDigit()) endA++
                while (endB < b.length && b[endB].isDigit()) endB++
                val numA = a.substring(i, endA).trimStart('0')
                val numB = b.substring(j, endB).trimStart('0')
                if (numA.length != numB.length) return numA.length - numB.length
                val cmp = numA.compareTo(numB)
                if (cmp != 0) return cmp
                i = endA
                j = endB
            } else {
                val cmp = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
                if (cmp != 0) return cmp
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}

/**
 * SAF directory navigation plus tag / artwork reading. One instance per process
 * so the UI and the service share the caches.
 */
class FolderScanner private constructor(private val context: Context) {

    private val listings = LruCache<String, Listing>(64)
    private val tagCache = LruCache<String, TrackTags>(1000)
    private val artCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 16).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** Keeps slow USB sticks and weak CPUs from being hammered by parallel reads. */
    private val readers = Semaphore(2)

    fun clearCache() {
        listings.evictAll()
        tagCache.evictAll()
        artCache.evictAll()
    }

    fun rootNode(treeUri: Uri): FolderNode {
        val id = DocumentsContract.getTreeDocumentId(treeUri)
        val name = id.substringAfter(':').substringAfterLast('/').ifEmpty { id.substringBefore(':') }
        return FolderNode(id, name)
    }

    /** Throws if the folder cannot be read, for example while USB is still mounting. */
    suspend fun list(treeUri: Uri, docId: String): Listing = withContext(Dispatchers.IO) {
        val key = "$treeUri|$docId"
        listings.get(key)?.let { return@withContext it }

        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val folders = ArrayList<FolderNode>()
        val files = ArrayList<AudioFile>()
        val cursor = context.contentResolver.query(children, columns, null, null, null)
            ?: throw IOException("Cannot list $docId")
        cursor.use {
            while (it.moveToNext()) {
                ensureActive()
                val id = it.getString(0) ?: continue
                val name = it.getString(1) ?: continue
                if (name.startsWith(".")) continue
                if (it.getString(2) == Document.MIME_TYPE_DIR) {
                    if (name !in IGNORED_FOLDERS) folders.add(FolderNode(id, name))
                } else if (name.substringAfterLast('.', "").lowercase() in EXTENSIONS) {
                    files.add(AudioFile(id, name, DocumentsContract.buildDocumentUriUsingTree(treeUri, id)))
                }
            }
        }
        folders.sortWith { a, b -> NaturalOrder.compare(a.name, b.name) }
        files.sortWith { a, b -> NaturalOrder.compare(a.name, b.name) }
        Listing(folders, files).also { listing -> listings.put(key, listing) }
    }

    /** [start] if it has audio, otherwise the next folder that does. */
    suspend fun firstWithAudio(treeUri: Uri, start: FolderPath): Pair<FolderPath, Listing>? {
        val listing = list(treeUri, start.last().docId)
        return if (listing.files.isNotEmpty()) start to listing else adjacent(treeUri, start, 1)
    }

    /**
     * The next (+1) or previous (-1) folder containing audio, in depth-first natural order,
     * wrapping at the ends. With a flat layout this is simply the sibling folder.
     */
    suspend fun adjacent(treeUri: Uri, current: FolderPath, direction: Int): Pair<FolderPath, Listing>? {
        var path = current
        repeat(MAX_STEPS) {
            coroutineContext.ensureActive()
            path = if (direction > 0) successor(treeUri, path) else predecessor(treeUri, path)
            if (path.last().docId == current.last().docId) return null
            val listing = list(treeUri, path.last().docId)
            if (listing.files.isNotEmpty()) return path to listing
        }
        return null
    }

    private suspend fun successor(tree: Uri, path: FolderPath): FolderPath {
        list(tree, path.last().docId).folders.firstOrNull()?.let { return path + it }
        var current = path
        while (current.size > 1) {
            val parent = current.dropLast(1)
            val siblings = list(tree, parent.last().docId).folders
            val index = siblings.indexOfFirst { it.docId == current.last().docId }
            if (index >= 0 && index < siblings.lastIndex) return parent + siblings[index + 1]
            current = parent
        }
        return current
    }

    private suspend fun predecessor(tree: Uri, path: FolderPath): FolderPath {
        if (path.size == 1) return deepestLast(tree, path)
        val parent = path.dropLast(1)
        val siblings = list(tree, parent.last().docId).folders
        val index = siblings.indexOfFirst { it.docId == path.last().docId }
        return if (index > 0) deepestLast(tree, parent + siblings[index - 1]) else parent
    }

    private suspend fun deepestLast(tree: Uri, start: FolderPath): FolderPath {
        var path = start
        while (true) {
            val last = list(tree, path.last().docId).folders.lastOrNull() ?: return path
            path = path + last
        }
    }

    fun cachedTags(uri: Uri): TrackTags? = tagCache.get(uri.toString())

    suspend fun tags(uri: Uri): TrackTags = cachedTags(uri) ?: readers.withPermit {
        withContext(Dispatchers.IO) {
            val result = withRetriever(uri) { r ->
                TrackTags(
                    title = clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)),
                    artist = clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)),
                    album = clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)),
                    durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                )
            }
            // Failures are not cached: the drive may just not be ready yet.
            result?.also { tagCache.put(uri.toString(), it) } ?: TrackTags(null, null, null, 0L)
        }
    }

    suspend fun artwork(uri: Uri): Bitmap? = artCache.get(uri.toString()) ?: readers.withPermit {
        withContext(Dispatchers.IO) {
            withRetriever(uri) { r -> r.embeddedPicture?.let(::decodeScaled) }
                ?.also { artCache.put(uri.toString(), it) }
        }
    }

    private fun <T> withRetriever(uri: Uri, block: (MediaMetadataRetriever) -> T): T? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            block(retriever)
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        } finally {
            try {
                retriever.release()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun decodeScaled(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / sample > ART_SIZE) sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        options.inPreferredConfig = Bitmap.Config.RGB_565
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /**
     * Old Cyrillic MP3s often store Windows-1251 bytes labelled as Latin-1. Re-decode only when
     * most letters fall in the accented Latin-1 range, so names like "Beyoncé" stay untouched.
     */
    private fun clean(value: String?): String? {
        val text = value?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text.any { it.code > 0xFF }) return text
        val letters = text.count { it.isLetter() }
        val high = text.count { it.code >= 0xC0 }
        return if (high >= 2 && high * 2 > letters) {
            String(text.toByteArray(Charsets.ISO_8859_1), Charset.forName("windows-1251"))
        } else {
            text
        }
    }

    companion object {
        private val EXTENSIONS = setOf("mp3", "flac", "wav", "m4a", "ogg", "aac")
        private val IGNORED_FOLDERS = setOf("Android", "LOST.DIR", "System Volume Information", "\$RECYCLE.BIN")
        private const val MAX_STEPS = 500
        private const val ART_SIZE = 512

        @Volatile
        private var instance: FolderScanner? = null

        fun get(context: Context): FolderScanner = instance ?: synchronized(this) {
            instance ?: FolderScanner(context.applicationContext).also { instance = it }
        }
    }
}
