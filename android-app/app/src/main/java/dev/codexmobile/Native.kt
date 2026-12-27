package dev.codexmobile

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Lets the user stop a running request; stopping kills its processes. */
class Cancel {
    @Volatile var cancelled = false
        private set
    private val processes = mutableSetOf<Process>()

    @Synchronized fun attach(p: Process) {
        processes += p
        if (cancelled) p.destroyForcibly()
    }

    @Synchronized fun detach(p: Process) {
        processes -= p
    }

    @Synchronized fun cancel() {
        cancelled = true
        processes.forEach { it.destroyForcibly() }
    }
}

/** Programs built from the repositories and shipped inside the APK as lib*.so. */
object Native {
    const val BRIDGE = "libbridge.so"           // openai-go client
    const val OPENAI_CLI = "libopenai_cli.so"   // openai-cli
    const val CODEX_TOOLS = "libcodex_tools.so" // codex-rs apply_patch + file search
    const val LLAMA = "libllama_server.so"      // llama.cpp server

    fun builder(args: List<String>, dir: File, env: Map<String, String> = emptyMap()): ProcessBuilder {
        val command = listOf(File(App.app.applicationInfo.nativeLibraryDir, args[0]).path) + args.drop(1)
        return ProcessBuilder(command).directory(dir).also { it.environment().putAll(baseEnv() + env) }
    }

    fun baseEnv() = mapOf(
        "HOME" to File(App.app.filesDir, "home").apply { mkdirs() }.path,
        "TMPDIR" to App.app.cacheDir.path,
    )

    class Result(val code: Int, val output: String)

    /** Runs to completion and returns stdout and stderr together, bounded in size and time. */
    fun run(
        builder: ProcessBuilder, input: String = "", cancel: Cancel = Cancel(),
        timeoutSeconds: Long = 60, limit: Int = 40_000, onOutput: (String) -> Unit = {},
    ): Result {
        val process = builder.redirectErrorStream(true).start()
        cancel.attach(process)
        val watchdog = App.pool.submit {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) process.destroyForcibly()
        }
        try {
            App.pool.execute {
                try {
                    process.outputStream.use { it.write(input.toByteArray()) }
                } catch (_: IOException) {
                    // the program exited without reading its input
                }
            }
            val out = StringBuilder()
            val reader = process.inputStream.bufferedReader()
            val buffer = CharArray(4096)
            try {
                while (true) {
                    val n = reader.read(buffer)
                    if (n < 0) break
                    if (out.length < limit) {
                        val text = String(buffer, 0, minOf(n, limit - out.length))
                        out.append(text)
                        onOutput(text)
                        if (out.length >= limit) out.append("\n… (output truncated)")
                    }
                }
            } catch (_: IOException) {
                // killed by cancel or timeout
            }
            return Result(process.waitFor(), out.toString())
        } finally {
            cancel.detach(process)
            watchdog.cancel(true)
            process.destroy()
        }
    }
}

class AiException(message: String) : Exception(message)

/** [extra] is data of the provider that must be sent back with the call, such as Gemini's thought signature. */
class ToolCall(val id: String, val name: String, val arguments: String, val extra: JSONObject? = null)
class Reply(val text: String, val tools: List<ToolCall>, val finish: String, val tokens: Long, val prompt: Long)

/** Talks to the OpenAI API or to the local model through the openai-go bridge. */
object Ai {
    private fun connection(backend: Backend): Map<String, String> = when (backend) {
        Backend.LOCAL -> mapOf("OPENAI_BASE_URL" to Engine.baseUrl, "OPENAI_API_KEY" to Engine.key)
        Backend.API -> buildMap {
            if (Settings.baseUrl.isNotEmpty()) put("OPENAI_BASE_URL", Settings.baseUrl)
            if (Settings.apiKey.isNotEmpty()) put("OPENAI_API_KEY", Settings.apiKey)
        }
    }

    fun cliEnv(backend: Backend) = connection(backend) + mapOf("OPENAI_CLI_NO_UPDATE_CHECK" to "1", "NO_COLOR" to "1")

    /** Reason why the backend cannot be used right now, or null. */
    fun problem(backend: Backend): String? = when {
        backend == Backend.LOCAL && Engine.state != Engine.State.READY ->
            if (Engine.state == Engine.State.STARTING) "Local AI is still loading. Please wait."
            else "Local AI is not running. Open the Models tab and start a model."
        backend == Backend.API -> linkProblem() ?: if (Settings.model.isEmpty() && Settings.provider != Provider.CUSTOM) "No AI model chosen yet. Pick one in the Setup tab." else null
        else -> null
    }

    private fun linkProblem() = when {
        Settings.provider == Provider.CUSTOM -> if (Settings.baseUrl.isEmpty()) "No server address yet. Add one in the Setup tab." else null
        Settings.apiKey.isEmpty() -> "No API key for ${Settings.provider.title} yet. Add one in the Setup tab."
        else -> null
    }

    /** Images, speech and transcription exist only at OpenAI and at servers that copy all of its API. */
    fun mediaProblem() = if (Settings.provider.media) problem(Backend.API) else "${Settings.provider.title} has no images or audio here. Switch to OpenAI in the Setup tab."

    private fun request(backend: Backend, request: JSONObject, cancel: Cancel, onEvent: (JSONObject) -> Unit): JSONObject {
        (if (request.getString("op") == "models" && backend == Backend.API) linkProblem() else problem(backend))?.let { throw AiException(it) }
        val process = Native.builder(listOf(Native.BRIDGE), App.app.cacheDir, connection(backend)).start()
        cancel.attach(process)
        KeepAliveService.hold("request")
        try {
            var done: JSONObject? = null
            var error: String? = null
            try {
                process.outputStream.use { it.write(request.toString().toByteArray()) }
                process.inputStream.bufferedReader().forEachLine { line ->
                    val event = JSONObject(line)
                    when (event.getString("t")) {
                        "done" -> done = event
                        "error" -> error = event.optString("v")
                        else -> onEvent(event)
                    }
                }
            } catch (e: IOException) {
                error = error ?: e.message
            }
            if (cancel.cancelled) throw AiException("Stopped.")
            val stderr = process.errorStream.bufferedReader().readText().take(500)
            process.waitFor()
            return done ?: throw AiException(error ?: "The AI client failed. $stderr")
        } finally {
            process.destroy()
            cancel.detach(process)
            KeepAliveService.release("request")
        }
    }

    fun chat(
        backend: Backend, messages: JSONArray, tools: JSONArray?, cancel: Cancel,
        onThink: (String) -> Unit = {}, onText: (String) -> Unit = {}, maxTokens: Int = 0,
    ): Reply {
        val body = JSONObject().put("messages", signed(messages, backend))
            .put("model", if (backend == Backend.LOCAL) "local" else Settings.model)
            .put("stream_options", JSONObject().put("include_usage", true))
        if (backend == Backend.LOCAL) body.put("max_tokens", if (maxTokens > 0) maxTokens else Settings.context / 3).put("temperature", 0.6)
        if (tools != null && tools.length() > 0) body.put("tools", tools)
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        val done = request(backend, JSONObject().put("op", "chat").put("body", body), cancel) { event ->
            when (event.getString("t")) {
                "delta" -> event.getString("v").let { text.append(it); onText(it) }
                "think" -> onThink(event.getString("v"))
                "tool" -> calls += ToolCall(event.getString("id"), event.optString("name"), event.optString("v"), event.optJSONObject("extra"))
            }
        }
        Ops.log("REPLY RECEIVED", "${if (backend == Backend.LOCAL) "Local AI" else Settings.model}, ${done.optLong("tokens")} tokens.")
        return Reply(text.toString(), calls, done.optString("v"), done.optLong("tokens"), done.optLong("prompt"))
    }

    /**
     * Gemini wants its signature on the first call of a message. A chat that began with another AI has none, for which
     * Google defines the placeholder below. Other servers may reject the field, so they do not get it.
     */
    fun signed(messages: JSONArray, backend: Backend): JSONArray {
        val gemini = backend == Backend.API && Settings.provider == Provider.GEMINI
        val copy = JSONArray(messages.toString())
        for (i in 0 until copy.length()) {
            val calls = copy.getJSONObject(i).optJSONArray("tool_calls") ?: continue
            for (j in 0 until calls.length()) calls.getJSONObject(j).let {
                if (!gemini) it.remove("extra_content")
                else if (j == 0 && !it.has("extra_content"))
                    it.put("extra_content", JSONObject().put("google", JSONObject().put("thought_signature", "skip_thought_signature_validator")))
            }
        }
        return copy
    }

    fun models(backend: Backend): List<String> {
        val list = request(backend, JSONObject().put("op", "models"), Cancel()) {}.optJSONArray("list") ?: JSONArray()
        return Provider.sort(List(list.length()) { list.getString(it).removePrefix("models/") }) // Gemini adds the prefix
    }

    fun image(prompt: String, size: String, out: File, cancel: Cancel) {
        val body = JSONObject().put("model", Settings.imageModel).put("prompt", prompt).put("size", size)
        request(Backend.API, JSONObject().put("op", "image").put("output", out.path).put("body", body), cancel) {}
    }

    fun speech(text: String, voice: String, out: File, cancel: Cancel) {
        val body = JSONObject().put("model", Settings.speechModel).put("input", text.take(4000)).put("voice", voice)
        request(Backend.API, JSONObject().put("op", "speech").put("output", out.path).put("body", body), cancel) {}
    }

    fun transcribe(audio: File, cancel: Cancel): String {
        val body = JSONObject().put("model", Settings.transcribeModel)
        return request(Backend.API, JSONObject().put("op", "transcribe").put("file", audio.path).put("body", body), cancel) {}
            .optString("v")
    }
}
