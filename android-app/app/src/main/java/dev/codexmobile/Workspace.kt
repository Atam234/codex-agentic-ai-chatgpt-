package dev.codexmobile

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The folder the agent works in. Every path is confined to it. */
class Workspace(root: File) {
    val root: File = root.canonicalFile

    fun resolve(path: String): File {
        val file = File(root, path.ifBlank { "." }.removePrefix("/")).canonicalFile
        if (file != root && !file.path.startsWith(root.path + File.separator)) {
            throw IOException("Outside the workspace: $path")
        }
        return file
    }

    fun relative(file: File): String = file.relativeTo(root).path

    fun files(start: String = ""): List<File> = resolve(start).walkTopDown()
        .onEnter { it == root || it.name !in SKIPPED }
        .filter { it.isFile }.take(5000).toList()

    fun textFiles(start: String = "") = files(start).filter { it.length() < 1_000_000 && isText(it) }

    fun list(path: String): String {
        val lines = files(path).map { "${relative(it)} (${it.length()} B)" }.sorted()
        if (lines.isEmpty()) return "(no files)"
        return lines.take(300).joinToString("\n") + if (lines.size > 300) "\n… and ${lines.size - 300} more" else ""
    }

    fun read(path: String, firstLine: Int = 1, limit: Int = 12_000): String {
        val file = resolve(path)
        if (!file.isFile) throw IOException("No such file: $path")
        if (!isText(file)) throw IOException("Binary file: $path")
        val out = StringBuilder()
        var count = 0
        file.useLines { lines ->
            for ((i, line) in lines.withIndex()) {
                count = i + 1
                if (i + 1 < firstLine) continue
                if (out.length + line.length > limit) {
                    val cut = out.isEmpty() // a single line longer than the limit
                    if (cut) out.append("${i + 1}| ").append(line, 0, minOf(line.length, limit)).append('\n')
                    out.append("… (more follows; first_line=${if (cut) i + 2 else i + 1})")
                    break
                }
                out.append("${i + 1}| ").append(line).append('\n')
            }
        }
        if (out.isEmpty()) return if (count == 0) "(empty file)" else "(no line $firstLine; the file has $count lines, read it with first_line=1)"
        return out.toString()
    }

    fun search(text: String, path: String = ""): String {
        if (text.isEmpty()) throw IOException("Nothing to search for")
        val hits = mutableListOf<String>()
        for (file in textFiles(path)) {
            file.useLines { lines ->
                for ((i, line) in lines.withIndex()) {
                    if (line.contains(text, true)) hits += "${relative(file)}:${i + 1}: ${line.trim().take(200)}"
                    if (hits.size >= 100) break
                }
            }
            if (hits.size >= 100) break
        }
        return hits.joinToString("\n").ifEmpty { "(nothing found)" }
    }

    /** Text files joined for review by a model without tools, cut to [budget] characters. */
    fun bundle(path: String, budget: Int): String {
        val out = StringBuilder()
        var left = 0
        for (file in textFiles(path)) {
            val room = budget - out.length
            if (room < 200) {
                left++
                continue
            }
            out.append("FILE: ${relative(file)}\n").append(read(relative(file), 1, room - 80)).append("\n\n")
        }
        if (left > 0) out.append("($left files did not fit and were left out)")
        return out.toString()
    }

    fun unzip(input: InputStream) {
        var total = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val target = resolve(entry.name)
                if (entry.isDirectory) {
                    target.mkdirs()
                    continue
                }
                target.parentFile?.mkdirs()
                target.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > 500_000_000) throw IOException("The zip is too large")
                        out.write(buffer, 0, n)
                    }
                }
            }
        }
    }

    fun zip(output: OutputStream) = ZipOutputStream(output).use { zip ->
        root.walkTopDown().filter { it.isFile }.forEach { file ->
            zip.putNextEntry(ZipEntry(relative(file)))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }

    companion object {
        private val SKIPPED = setOf(".git", "node_modules", "build", "target", ".gradle", ".venv", "__pycache__")

        fun isText(file: File): Boolean = file.inputStream().use { input ->
            val head = ByteArray(1024)
            val n = input.read(head)
            (0 until maxOf(n, 0)).none { head[it] == 0.toByte() }
        }
    }
}
