package com.example.dupemusic

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Environment
import java.io.File
import java.security.MessageDigest

data class Song(
    val path: String,
    val name: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val bitrateKbps: Int,
    val size: Long
)

data class DupGroup(val songs: List<Song>)

object Scanner {

    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg")

    /** Internal storage plus any SD card. */
    fun storageRoots(context: Context): List<File> {
        val roots = LinkedHashMap<String, File>()
        val internal = Environment.getExternalStorageDirectory()
        roots[internal.canonicalPath] = internal
        context.getExternalFilesDirs(null).filterNotNull().forEach { dir ->
            val p = dir.absolutePath
            val i = p.indexOf("/Android/data")
            if (i > 0) {
                val root = File(p.substring(0, i))
                roots.putIfAbsent(root.canonicalPath, root)
            }
        }
        return roots.values.toList()
    }

    /** The copy we suggest keeping: highest bitrate, then largest file. */
    fun best(songs: List<Song>): Song =
        songs.maxWithOrNull(compareBy<Song>({ it.bitrateKbps }, { it.size }))!!

    fun scan(context: Context, progress: (String) -> Unit): List<DupGroup> {
        val files = mutableListOf<File>()
        for (root in storageRoots(context)) {
            progress("Looking in ${root.absolutePath}")
            root.walkTopDown()
                .onEnter { d -> !(d.name.startsWith(".") || d.name == "Android") }
                .forEach { f ->
                    if (f.isFile && f.extension.lowercase() in AUDIO_EXT) files.add(f)
                }
        }

        val songs = ArrayList<Song>(files.size)
        files.forEachIndexed { i, f ->
            if (i % 20 == 0) progress("Reading song info ${i + 1} of ${files.size}")
            songs.add(readSong(f))
        }
        return findDuplicates(songs, progress)
    }

    private fun readSong(f: File): Song {
        var title = ""
        var artist = ""
        var duration = 0L
        var bitrate = 0
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(f.absolutePath)
            title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: ""
            artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: ""
            duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            bitrate = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L).div(1000).toInt()
        } catch (e: Exception) {
            // unreadable tags: keep defaults, file can still match by exact content
        } finally {
            try { r.release() } catch (e: Exception) { }
        }
        return Song(f.absolutePath, f.name, title, artist, duration, bitrate, f.length())
    }

    private fun norm(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    private fun md5(path: String): String? = try {
        val md = MessageDigest.getInstance("MD5")
        File(path).inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        null
    }

    private fun findDuplicates(songs: List<Song>, progress: (String) -> Unit): List<DupGroup> {
        val n = songs.size
        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var a = x
            while (parent[a] != a) {
                parent[a] = parent[parent[a]]
                a = parent[a]
            }
            return a
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[ra] = rb
        }

        // 1) Same title + artist and nearly same length
        progress("Matching song tags")
        val byTag = HashMap<String, MutableList<Int>>()
        songs.forEachIndexed { i, s ->
            val t = norm(s.title)
            if (t.length >= 2) byTag.getOrPut(t + "|" + norm(s.artist)) { mutableListOf() }.add(i)
        }
        for (list in byTag.values) {
            if (list.size < 2) continue
            val sorted = list.sortedBy { songs[it].durationMs }
            for (k in 1 until sorted.size) {
                if (songs[sorted[k]].durationMs - songs[sorted[k - 1]].durationMs <= 2000) {
                    union(sorted[k - 1], sorted[k])
                }
            }
        }

        // 2) Identical file content (only hash files that share a size)
        val bySize = HashMap<Long, MutableList<Int>>()
        songs.forEachIndexed { i, s ->
            if (s.size > 0) bySize.getOrPut(s.size) { mutableListOf() }.add(i)
        }
        val candidates = bySize.values.filter { it.size > 1 }
        val total = candidates.sumOf { it.size }
        var done = 0
        for (list in candidates) {
            val byHash = HashMap<String, Int>()
            for (i in list) {
                done++
                if (done % 10 == 0) progress("Comparing file contents $done of $total")
                val h = md5(songs[i].path) ?: continue
                val first = byHash[h]
                if (first == null) byHash[h] = i else union(first, i)
            }
        }

        val groups = HashMap<Int, MutableList<Song>>()
        songs.forEachIndexed { i, s -> groups.getOrPut(find(i)) { mutableListOf() }.add(s) }
        return groups.values
            .filter { it.size > 1 }
            .map { DupGroup(it) }
            .sortedBy { it.songs.first().name.lowercase() }
    }
}
