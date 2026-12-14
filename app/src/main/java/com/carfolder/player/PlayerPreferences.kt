package com.carfolder.player

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** One directory on the way from the music root down to a folder. */
data class FolderNode(val docId: String, val name: String)

/** Root first, the folder itself last. */
typealias FolderPath = List<FolderNode>

data class ResumePoint(val trackId: String, val positionMs: Long)

data class LastSession(val folder: FolderPath, val point: ResumePoint)

class PlayerPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("player", Context.MODE_PRIVATE)
    private val resume = context.applicationContext.getSharedPreferences("resume", Context.MODE_PRIVATE)

    var rootUri: Uri?
        get() = prefs.getString("root_uri", null)?.let(Uri::parse)
        set(value) {
            prefs.edit().putString("root_uri", value?.toString()).remove("last_session").apply()
            resume.edit().clear().apply()
        }

    var autoPlay: Boolean
        get() = prefs.getBoolean("auto_play", true)
        set(value) = prefs.edit().putBoolean("auto_play", value).apply()

    var startupDelaySec: Int
        get() = prefs.getInt("startup_delay", 3)
        set(value) = prefs.edit().putInt("startup_delay", value).apply()

    var longPressFolders: Boolean
        get() = prefs.getBoolean("long_press_folders", true)
        set(value) = prefs.edit().putBoolean("long_press_folders", value).apply()

    var autoAdvance: Boolean
        get() = prefs.getBoolean("auto_advance", true)
        set(value) = prefs.edit().putBoolean("auto_advance", value).apply()

    var rememberPosition: Boolean
        get() = prefs.getBoolean("remember_position", true)
        set(value) = prefs.edit().putBoolean("remember_position", value).apply()

    var shuffle: Boolean
        get() = prefs.getBoolean("shuffle", false)
        set(value) = prefs.edit().putBoolean("shuffle", value).apply()

    var repeatMode: Int
        get() = prefs.getInt("repeat_mode", 0)
        set(value) = prefs.edit().putInt("repeat_mode", value).apply()

    /** Where playback was last, used to restore after a restart. Always saved. */
    var lastSession: LastSession?
        get() = try {
            prefs.getString("last_session", null)?.let { raw ->
                val json = JSONObject(raw)
                val array = json.getJSONArray("folder")
                val folder = (0 until array.length()).map {
                    val node = array.getJSONArray(it)
                    FolderNode(node.getString(0), node.getString(1))
                }
                LastSession(folder, ResumePoint(json.getString("track"), json.getLong("position")))
            }
        } catch (e: Exception) {
            null
        }
        set(value) {
            val raw = value?.let { session ->
                val array = JSONArray()
                session.folder.forEach { array.put(JSONArray().put(it.docId).put(it.name)) }
                JSONObject()
                    .put("folder", array)
                    .put("track", session.point.trackId)
                    .put("position", session.point.positionMs)
                    .toString()
            }
            prefs.edit().putString("last_session", raw).apply()
        }

    fun resumePoint(folderId: String): ResumePoint? {
        val raw = resume.getString(folderId, null) ?: return null
        val split = raw.indexOf('|')
        val position = raw.substring(0, split.coerceAtLeast(0)).toLongOrNull() ?: return null
        return ResumePoint(raw.substring(split + 1), position)
    }

    fun saveResumePoint(folderId: String, point: ResumePoint) {
        resume.edit().putString(folderId, "${point.positionMs}|${point.trackId}").apply()
    }

    fun clearResumePoint(folderId: String) {
        resume.edit().remove(folderId).apply()
    }
}
