package io.github.inoshmatheesha.melodix

import android.system.Os
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * Unpacks the Python and ffmpeg packages that ship as libpython.zip.so and
 * libffmpeg.zip.so in the app's native-library folder (the only place Android
 * lets an app keep programs it runs).
 *
 * java.util.zip cannot tell a symlink from a file, so the zip's central
 * directory is read directly for each entry's Unix mode.
 */
object ToolPackages {
    private const val TAG = "MelodixTools"

    private class Entry(val name: String, val mode: Int)

    /** Name and Unix mode of every entry, from the central directory. */
    private fun readModes(zip: File): Map<String, Int> {
        RandomAccessFile(zip, "r").use { raf ->
            val len = raf.length()
            val tailLen = minOf(len, 65_557L).toInt()
            val tail = ByteArray(tailLen)
            raf.seek(len - tailLen)
            raf.readFully(tail)
            var eocd = -1
            for (i in tailLen - 22 downTo 0) {
                if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4b.toByte() &&
                    tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()) { eocd = i; break }
            }
            require(eocd >= 0) { "not a zip: $zip" }
            val eb = ByteBuffer.wrap(tail, eocd, 22).order(ByteOrder.LITTLE_ENDIAN)
            val count = eb.getShort(eocd + 10).toInt() and 0xffff
            val cdSize = eb.getInt(eocd + 12).toLong() and 0xffffffffL
            val cdOffset = eb.getInt(eocd + 16).toLong() and 0xffffffffL
            val cd = ByteArray(cdSize.toInt())
            raf.seek(cdOffset)
            raf.readFully(cd)
            val b = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN)
            val out = HashMap<String, Int>(count * 2)
            var p = 0
            repeat(count) {
                if (b.getInt(p) != 0x02014b50) return out
                val madeBy = (b.getShort(p + 4).toInt() and 0xffff) ushr 8
                val nameLen = b.getShort(p + 28).toInt() and 0xffff
                val extraLen = b.getShort(p + 30).toInt() and 0xffff
                val commentLen = b.getShort(p + 32).toInt() and 0xffff
                val attrs = b.getInt(p + 38)
                val name = String(cd, p + 46, nameLen, Charsets.UTF_8)
                out[name] = if (madeBy == 3) (attrs ushr 16) and 0xffff else 0
                p += 46 + nameLen + extraLen + commentLen
            }
            return out
        }
    }

    private fun isLink(mode: Int) = (mode and 0xf000) == 0xa000

    /**
     * Extracts the entries [keep] accepts into [dest] (wiped first). Returns
     * the number of bytes written.
     */
    fun extract(zip: File, dest: File, keep: (String) -> Boolean): Long {
        val modes = readModes(zip)
        dest.deleteRecursively()
        dest.mkdirs()
        val root = dest.canonicalPath
        var bytes = 0L
        ZipFile(zip).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (!keep(e.name)) continue
                val target = File(dest, e.name)
                // Never write outside dest, whatever the archive says.
                if (!target.canonicalPath.startsWith("$root/") && target.canonicalPath != root) continue
                if (e.isDirectory) { target.mkdirs(); continue }
                target.parentFile?.mkdirs()
                val mode = modes[e.name] ?: 0
                if (isLink(mode)) {
                    val linkTo = zf.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
                    target.delete()
                    try { Os.symlink(linkTo, target.path) } catch (ex: Exception) { Log.w(TAG, "symlink ${e.name}: $ex") }
                    continue
                }
                zf.getInputStream(e).use { input ->
                    target.outputStream().buffered(1 shl 16).use { out -> bytes += input.copyTo(out, 1 shl 16) }
                }
                if (mode and 0b001_001_001 != 0) target.setExecutable(true, false)
            }
        }
        return bytes
    }

    /** Folders and files of the Python package that yt-dlp never touches. */
    fun pythonKeep(name: String): Boolean {
        if (name.endsWith(".a") || name.endsWith(".pyc") && name.contains("/test/")) return false
        val skip = listOf(
            "usr/include/", "usr/share/", "usr/lib/pkgconfig/", "usr/lib/quickjs/",
            "usr/lib/python3.12/test/", "usr/lib/python3.12/idlelib/", "usr/lib/python3.12/tkinter/",
            "usr/lib/python3.12/turtledemo/", "usr/lib/python3.12/ensurepip/", "usr/lib/python3.12/lib2to3/",
            "usr/lib/python3.12/config-3.12/",
        )
        return skip.none { name.startsWith(it) }
    }

    // ---------------------------------------------------------------------
    // ffmpeg: only the libraries the binary actually loads.
    // ---------------------------------------------------------------------

    /** DT_NEEDED names of an ELF shared object / executable. */
    fun neededLibs(bytes: ByteArray): List<String> {
        if (bytes.size < 64 || bytes[0] != 0x7f.toByte() || bytes[1] != 'E'.code.toByte()) return emptyList()
        val is64 = bytes[4].toInt() == 2
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun addr(off: Int) = if (is64) b.getLong(off) else (b.getInt(off).toLong() and 0xffffffffL)
        val phOff = addr(if (is64) 0x20 else 0x1c).toInt()
        val phEntSize = b.getShort(if (is64) 0x36 else 0x2a).toInt() and 0xffff
        val phNum = b.getShort(if (is64) 0x38 else 0x2c).toInt() and 0xffff

        data class Load(val vaddr: Long, val offset: Long, val size: Long)
        val loads = mutableListOf<Load>()
        var dynOff = -1L
        var dynSize = 0L
        for (i in 0 until phNum) {
            val ph = phOff + i * phEntSize
            val type = b.getInt(ph)
            val offset: Long; val vaddr: Long; val fileSize: Long
            if (is64) { offset = b.getLong(ph + 8); vaddr = b.getLong(ph + 16); fileSize = b.getLong(ph + 32) }
            else { offset = b.getInt(ph + 4).toLong() and 0xffffffffL; vaddr = b.getInt(ph + 8).toLong() and 0xffffffffL; fileSize = b.getInt(ph + 16).toLong() and 0xffffffffL }
            if (type == 1) loads += Load(vaddr, offset, fileSize)
            if (type == 2) { dynOff = offset; dynSize = fileSize }
        }
        if (dynOff < 0) return emptyList()
        val entSize = if (is64) 16 else 8
        val needed = mutableListOf<Long>()
        var strtab = -1L
        var p = dynOff.toInt()
        val end = (dynOff + dynSize).toInt().coerceAtMost(bytes.size - entSize)
        while (p <= end) {
            val tag = if (is64) b.getLong(p) else b.getInt(p).toLong()
            val v = if (is64) b.getLong(p + 8) else b.getInt(p + 4).toLong() and 0xffffffffL
            if (tag == 0L) break
            if (tag == 1L) needed += v
            if (tag == 5L) strtab = v
            p += entSize
        }
        val seg = loads.firstOrNull { strtab >= it.vaddr && strtab < it.vaddr + it.size } ?: return emptyList()
        val strOff = (strtab - seg.vaddr + seg.offset).toInt()
        return needed.map { off ->
            val s = strOff + off.toInt()
            var e = s
            while (e < bytes.size && bytes[e] != 0.toByte()) e++
            String(bytes, s, e - s, Charsets.US_ASCII)
        }
    }

    /**
     * Entry names under usr/lib/ that [binary] needs, following DT_NEEDED and
     * symlinks through the archive. Libraries found in [alsoAvailable] (the
     * Python package's lib folder) count as present.
     */
    fun ffmpegClosure(zip: File, binary: File, alsoAvailable: File): Set<String> {
        val modes = readModes(zip)
        val wanted = HashSet<String>()
        ZipFile(zip).use { zf ->
            val queue = ArrayDeque(neededLibs(binary.readBytes()))
            val seen = HashSet<String>()
            while (queue.isNotEmpty()) {
                val lib = queue.removeFirst()
                if (!seen.add(lib)) continue
                var name = "usr/lib/$lib"
                var entry = zf.getEntry(name) ?: continue  // system or Python library
                wanted += name
                // Follow symlink chains to the real file.
                var hops = 0
                var resolved = true
                while (isLink(modes[name] ?: 0)) {
                    if (hops++ >= 8) { resolved = false; break }
                    val linkTo = zf.getInputStream(entry).use { String(it.readBytes(), Charsets.UTF_8) }
                    name = "usr/lib/" + linkTo.substringAfterLast('/')
                    entry = zf.getEntry(name) ?: run { resolved = false; null } ?: break
                    wanted += name
                }
                if (!resolved) continue
                val bytes = zf.getInputStream(entry).use { it.readBytes() }
                neededLibs(bytes).forEach { dep ->
                    if (!File(alsoAvailable, dep).exists()) queue.addLast(dep)
                }
            }
        }
        return wanted
    }
}
