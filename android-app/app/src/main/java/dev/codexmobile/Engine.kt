package dev.codexmobile

import android.app.ActivityManager
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.security.SecureRandom

/** The on-device model: a llama-server process that only this phone can reach. */
object Engine {
    enum class State { STOPPED, STARTING, READY, FAILED }

    @Volatile var state = State.STOPPED
        private set
    @Volatile var error = ""
        private set
    @Volatile var port = 0
        private set
    /** New random key at every start, so other apps on the phone cannot use the server. */
    @Volatile var key = ""
        private set
    @Volatile var model: File? = null
        private set
    var onChange: () -> Unit = {}

    private var process: Process? = null
    private val log = ArrayDeque<String>()

    val baseUrl get() = "http://127.0.0.1:$port/v1"

    fun logText() = synchronized(log) { log.joinToString("\n") }

    private fun set(newState: State, message: String = "") {
        error = message
        state = newState
        val name = model?.name ?: ""
        when (newState) {
            State.STARTING -> Ops.log("ENGINE STARTING", name)
            State.READY -> Ops.log("ENGINE READY", name)
            State.FAILED -> Ops.log("ENGINE FAILED", message)
            State.STOPPED -> Ops.log("ENGINE STOPPED", name)
        }
        App.ui.post { onChange() }
    }

    /** Free and total bytes of RAM. */
    fun ram(): Pair<Long, Long> {
        val info = ActivityManager.MemoryInfo()
        App.app.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return info.availMem to info.totalMem
    }

    @Synchronized
    fun start(file: File) {
        stop()
        model = file
        Settings.localModel = file.name
        ContextWindow.reset()
        port = ServerSocket(0).use { it.localPort }
        key = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        synchronized(log) { log.clear() }
        set(State.STARTING)
        KeepAliveService.hold("engine")
        val threads = Settings.threads.toString()
        val args = listOf(
            Native.LLAMA, "-m", file.path, "--host", "127.0.0.1", "--port", port.toString(),
            "-c", Settings.context.toString(), "-t", threads, "-tb", threads,
            // One conversation at a time and small batches keep RAM use low on 3-4 GB phones.
            "-np", "1", "-b", "256", "-ub", "256", "--cache-ram", "0",
            "--jinja", "--reasoning", "off", "--no-ui", "--no-slots", "--offline",
        )
        val started = try {
            Native.builder(args, App.app.filesDir, mapOf("LLAMA_API_KEY" to key)).redirectErrorStream(true).start()
        } catch (e: Exception) {
            KeepAliveService.release("engine")
            set(State.FAILED, e.message ?: "Could not start")
            return
        }
        process = started
        App.pool.execute { watch(started) }
        App.pool.execute { waitUntilReady(started) }
    }

    private fun watch(p: Process) {
        try {
            p.inputStream.bufferedReader().forEachLine { line ->
                synchronized(log) {
                    log.addLast(line)
                    if (log.size > 200) log.removeFirst()
                }
            }
        } catch (_: java.io.IOException) {
            // stream closed by stop()
        }
        val code = p.waitFor()
        synchronized(this) {
            if (process !== p) return // stopped or replaced on purpose
            process = null
            KeepAliveService.release("engine")
            val hint = if (code == 137) "Out of memory. Pick a smaller model or lower the context size." else
                logText().lines().lastOrNull { it.contains("error", true) } ?: "The engine stopped (code $code)."
            set(State.FAILED, hint)
        }
    }

    private fun waitUntilReady(p: Process) {
        while (p.isAlive && process === p) {
            val ok = try {
                (URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection).run {
                    connectTimeout = 1000
                    readTimeout = 2000
                    try { responseCode == 200 } finally { disconnect() }
                }
            } catch (_: java.io.IOException) {
                false
            }
            synchronized(this) {
                if (ok && process === p) {
                    set(State.READY)
                    return
                }
            }
            Thread.sleep(400)
        }
    }

    @Synchronized
    fun stop() {
        val running = process ?: run {
            if (state == State.FAILED) set(State.STOPPED)
            return
        }
        process = null
        running.destroyForcibly()
        running.waitFor()
        KeepAliveService.release("engine")
        set(State.STOPPED)
    }
}
