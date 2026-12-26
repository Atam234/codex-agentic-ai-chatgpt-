package dev.codexmobile

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class ModelInfo(val title: String, val note: String, val repo: String, val file: String, val bytes: Long) {
    val url get() = "https://huggingface.co/$repo/resolve/main/$file"
}

object Models {
    /** Sizes fit a phone with 3-4 GB RAM and a CPU without the newer dot-product instructions. */
    val catalog = listOf(
        ModelInfo("Qwen2.5 0.5B", "Pinakamabilis. Simula rito.", "Qwen/Qwen2.5-0.5B-Instruct-GGUF", "qwen2.5-0.5b-instruct-q4_k_m.gguf", 491400032),
        ModelInfo("Qwen2.5 Coder 0.5B", "Mabilis, pang-code.", "Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF", "qwen2.5-coder-0.5b-instruct-q4_k_m.gguf", 491400064),
        ModelInfo("Qwen3.5 0.8B", "Mas bago, bahagyang mas mabagal.", "unsloth/Qwen3.5-0.8B-GGUF", "Qwen3.5-0.8B-Q4_K_M.gguf", 532517120),
        ModelInfo("Qwen2.5 1.5B", "Mas matalino pero mabagal. Isara muna ang ibang app.", "Qwen/Qwen2.5-1.5B-Instruct-GGUF", "qwen2.5-1.5b-instruct-q4_k_m.gguf", 1117320736),
        ModelInfo("Qwen2.5 Coder 1.5B", "Pinakamahusay sa code dito, mabagal.", "Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF", "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf", 1117320768),
    )

    val dir: File get() = File(App.app.filesDir, "models").apply { mkdirs() }
    fun installed(): List<File> = dir.listFiles { f -> f.name.endsWith(".gguf") }.orEmpty().sortedBy { it.name }

    class Download(val info: ModelInfo) {
        @Volatile var bytes = 0L
        @Volatile var status = ""
        @Volatile var cancelled = false
    }

    @Volatile var download: Download? = null
        private set
    @Volatile var message = ""
    var onChange: () -> Unit = {}

    fun startDownload(info: ModelInfo) {
        if (download != null) return
        val job = Download(info)
        download = job
        message = ""
        KeepAliveService.hold("download")
        App.pool.execute {
            message = try {
                fetch(job)
                "Na-download na ang ${info.title}."
            } catch (e: Exception) {
                if (job.cancelled) "Naka-pause ang download. Itutuloy ito kapag pinindot muli." else "Hindi natapos: ${e.message}"
            }
            download = null
            KeepAliveService.release("download")
            App.ui.post { onChange() }
        }
        onChange()
    }

    private fun fetch(job: Download) {
        val info = job.info
        val part = File(dir, info.file + ".part")
        if (part.length() > info.bytes) part.delete()
        val missing = info.bytes - part.length()
        if (dir.usableSpace < missing + 200_000_000) throw IOException("kulang ang storage; kailangan ng ${size(missing)} pa")

        // Hugging Face gives the file's SHA-256 on the first hop, before redirecting to its CDN.
        val head = (URL(info.url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = "HEAD"
            connectTimeout = 20000
            readTimeout = 30000
        }
        val sha = try {
            if (head.responseCode >= 400) throw IOException("HTTP ${head.responseCode}")
            head.getHeaderField("X-Linked-ETag")?.trim('"')?.takeIf { it.length == 64 }
        } finally {
            head.disconnect()
        }

        if (missing > 0) {
            val connection = (URL(info.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000
                readTimeout = 30000
                if (part.length() > 0) setRequestProperty("Range", "bytes=${part.length()}-")
            }
            try {
                val code = connection.responseCode
                if (code != 200 && code != 206) throw IOException("HTTP $code")
                RandomAccessFile(part, "rw").use { out ->
                    if (code == 200) out.setLength(0)
                    out.seek(out.length())
                    job.bytes = out.length()
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            if (job.cancelled) throw IOException("itinigil")
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            job.bytes += n
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
        if (part.length() != info.bytes) throw IOException("kulang ang file; pindutin muli para ituloy")
        job.status = "Sinusuri ang file…"
        if (sha != null && sha256(part) != sha) {
            part.delete()
            throw IOException("sira ang na-download na file")
        }
        if (!part.renameTo(File(dir, info.file))) throw IOException("hindi ma-save ang file")
    }

    /** Copies a GGUF file chosen by the user into the app. */
    fun import(name: String, input: InputStream): File {
        val safe = name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (!safe.endsWith(".gguf", true)) throw IOException("Dapat .gguf ang file")
        val target = File(dir, safe.dropLast(5) + ".gguf")
        val temp = File(dir, "$safe.import")
        try {
            temp.outputStream().use { input.copyTo(it, 1 shl 16) }
            val magic = temp.inputStream().use { s -> ByteArray(4).also { s.read(it) } }
            if (String(magic) != "GGUF") throw IOException("Hindi ito GGUF model")
            if (!temp.renameTo(target)) throw IOException("Hindi ma-save ang file")
        } finally {
            temp.delete()
        }
        return target
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun size(bytes: Long) = if (bytes >= 1_000_000_000) "%.2f GB".format(bytes / 1e9) else "%d MB".format(bytes / 1_000_000)
}
