package dev.codexmobile

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class Mode { CHAT, AGENT }

/** A ready-made job whose instructions come from the repositories. */
enum class Task(val title: String, val note: String, val prompts: List<String>, val short: String) {
    REVIEW(
        "Code review", "Find bugs with the Codex review rubric.", listOf("review.md"),
        "You are a code reviewer. List only real bugs, each with file, line, why it fails, and the fix.",
    ),
    ADVERSARIAL(
        "Adversarial review", "Challenge the code with the Codex plugin's skeptical reviewer.", listOf("adversarial.md"),
        "You are a skeptical reviewer. Find the strongest reasons this code should not ship: data loss, auth, races, bad input. Cite file and line.",
    ),
    SECURITY(
        "Security scan", "Find exploitable weaknesses with Codex Security.", listOf("security.md", "severity.md", "guidance.md"),
        "You are a security auditor. Report only exploitable vulnerabilities: file, line, attack, severity, fix.",
    ),
    THREAT(
        "Threat model", "Map attackers and entry points with Codex Security.", listOf("threat.md"),
        "Write a short threat model: assets, entry points, attackers, main threats, mitigations.",
    ),
}

object Agent {
    private val readTools = listOf(
        tool("list_files", "List workspace files.", "path" to "Folder, empty for all"),
        tool("read_file", "Read a text file with line numbers.", "path" to "File", "first_line" to "First line number, default 1", required = 1),
        tool("search_text", "Find text in workspace files.", "text" to "Text to find", "path" to "Folder or file, optional", required = 1),
        tool("find_file", "Fuzzy search for a file name.", "query" to "Part of the name"),
    )
    private val skillTool = tool("read_skill_file", "Read a reference file of the active skill.", "path" to "File path inside the skill")
    private val writeTool = tool("write_file", "Create or replace a whole file.", "path" to "File", "content" to "Full new content", required = 2)
    private val patchTool = tool(
        "apply_patch",
        "Edit files with a patch. Format:\n*** Begin Patch\n*** Update File: path\n@@ optional context line\n unchanged line\n-old line\n+new line\n" +
            "*** Add File: path\n+line\n*** Delete File: path\n*** End Patch\nPaths are relative. Keep 3 unchanged lines around each change.",
        "patch" to "The whole patch",
    )
    private val shellTool = tool("run_command", "Run an Android shell (toybox) command in the workspace.", "command" to "Command")

    private fun tool(name: String, description: String, vararg params: Pair<String, String>, required: Int = 0): JSONObject {
        val properties = JSONObject()
        params.forEach { (key, about) ->
            properties.put(key, JSONObject().put("type", if (key == "first_line") "integer" else "string").put("description", about))
        }
        val needed = params.take(if (required == 0 && name != "list_files") params.size else required).map { it.first }
        return JSONObject().put("type", "function").put(
            "function", JSONObject().put("name", name).put("description", description).put(
                "parameters", JSONObject().put("type", "object").put("properties", properties).put("required", JSONArray(needed))
            )
        )
    }

    fun tools(backend: Backend, mode: Mode, task: Task?, skill: Skill?): JSONArray {
        val list = mutableListOf<JSONObject>()
        if (mode == Mode.AGENT || task != null) list += readTools
        if (backend == Backend.LOCAL) {
            // Every schema costs reading time on this CPU, so small models get the essentials only.
            if (task != null) return JSONArray()
            return JSONArray(if (mode == Mode.AGENT) list.take(3) + writeTool else emptyList<JSONObject>())
        }
        if (skill != null) list += skillTool
        if (mode == Mode.AGENT && task == null) list += listOf(patchTool, writeTool, shellTool)
        return JSONArray(list)
    }

    fun systemPrompt(backend: Backend, mode: Mode, task: Task?, skill: Skill?): String {
        val out = StringBuilder()
        val language = "Reply in the language the user writes in."
        if (backend == Backend.LOCAL) {
            out.append(task?.short ?: "You are Codex Mobile, a helpful assistant on an Android phone. Be brief.").append(' ').append(language)
            if (mode == Mode.AGENT && task == null) out.append(" Use the tools to look at and change files in the workspace.")
            if (skill != null) out.append("\n\nSkill \"${skill.name}\":\n").append(skill.body().take(Settings.context))
            return out.toString()
        }
        when {
            task != null -> {
                task.prompts.forEach { out.append(App.asset("prompts/$it")).append("\n\n") }
                out.replace(0, out.length, fill(out.toString()))
                out.append(
                    "\n\n# Running on a phone\nThese instructions were written for the desktop tools. Here you review the workspace with " +
                        "list_files, read_file, search_text and find_file only; there are no subagents, SDK, scripts or git. " +
                        "Do not change anything. Report in readable Markdown instead of JSON. "
                )
            }
            mode == Mode.AGENT -> out.append(App.asset("prompts/codex.md")).append(
                "\n\n# Running on a phone\nYou run inside the Codex Mobile Android app. Use the given tools; the workspace is their root. " +
                    "run_command is a plain Android shell without git, rg, python or node. The user approves every change and command. "
            )
            else -> out.append("You are Codex Mobile, a helpful assistant on an Android phone. Use Markdown. ")
        }
        out.append(language)
        if (skill != null) {
            out.append("\n\n# Active skill: ${skill.name}\nFiles for read_skill_file: ${skill.files.take(100).joinToString(", ")}\n\n")
                .append(skill.body())
        }
        return out.toString()
    }

    private fun fill(prompt: String) = prompt
        .replace("{{TARGET_LABEL}}", "the files the user names in the workspace")
        .replace("{{USER_FOCUS}}", "see the user's message")
        .replace("{{REVIEW_COLLECTION_GUIDANCE}}", "Read the files with the tools before you judge them.")
        .replace("{{REVIEW_INPUT}}", "Use the tools to read the workspace.")

    interface Listener {
        fun onThink(text: String)
        fun onText(text: String)
        fun onMessage(message: JSONObject)
        /** Older messages are being folded into the memory. */
        fun onCompact() {}
        fun onMemory(memory: Memory) {}
        /** Blocks until the user answers. */
        fun approve(title: String, detail: String): Boolean
    }

    /** Runs the model and its tools until it answers. New messages are added to [history] and reported. */
    fun run(
        history: MutableList<JSONObject>, backend: Backend, mode: Mode, task: Task?, skill: Skill?,
        workspace: Workspace, cancel: Cancel, listener: Listener, start: Memory = Memory(),
    ) {
        val system = systemPrompt(backend, mode, task, skill)
        val tools = tools(backend, mode, task, skill)
        var memory = start
        fun ask(retries: Int): Reply {
            val request = ContextWindow.prepare(system, tools, history, memory, backend, cancel, listener::onCompact)
            if (request.memory != memory) {
                memory = request.memory
                listener.onMemory(memory)
            }
            val reply = try {
                Ai.chat(backend, JSONArray(request.messages), tools, cancel, listener::onThink, listener::onText)
            } catch (e: AiException) {
                if (retries == 0 || cancel.cancelled || !OVERFLOW.containsMatchIn(e.message ?: "")) throw e
                ContextWindow.tooLong(backend, request.messages, tools)
                return ask(retries - 1)
            }
            ContextWindow.learn(backend, request.messages, tools, reply.prompt)
            return reply
        }
        repeat(if (backend == Backend.LOCAL) 8 else 40) {
            val reply = ask(3)
            val message = JSONObject().put("role", "assistant")
            if (reply.text.isNotEmpty() || reply.tools.isEmpty()) message.put("content", reply.text)
            if (reply.tools.isNotEmpty()) message.put("tool_calls", JSONArray(reply.tools.map {
                JSONObject().put("id", it.id).put("type", "function")
                    .put("function", JSONObject().put("name", it.name).put("arguments", it.arguments)).putOpt("extra_content", it.extra)
            }))
            history += message
            listener.onMessage(message)
            if (reply.tools.isEmpty()) return
            for (call in reply.tools) {
                // Every call needs a result, also after a stop, or the next request is rejected.
                val result = if (cancel.cancelled) "Stopped by the user." else execute(call, tools, skill, workspace, cancel, listener)
                val limit = if (backend == Backend.LOCAL) Settings.context else 60_000
                val answer = JSONObject().put("role", "tool").put("tool_call_id", call.id).put("content", result.take(limit))
                history += answer
                listener.onMessage(answer)
            }
            if (cancel.cancelled) throw AiException("Stopped.")
        }
        throw AiException("Step limit reached. Say \"continue\" to go on.")
    }

    private fun execute(
        call: ToolCall, tools: JSONArray, skill: Skill?, workspace: Workspace, cancel: Cancel, listener: Listener,
    ): String = try {
        val offered = (0 until tools.length()).any { tools.getJSONObject(it).getJSONObject("function").getString("name") == call.name }
        val args = JSONObject(call.arguments.ifBlank { "{}" })
        val path = args.optString("path")
        when {
            !offered -> "Error: unknown tool ${call.name}"
            call.name == "list_files" -> workspace.list(path)
            call.name == "read_file" -> workspace.read(path, args.optInt("first_line", 1))
            call.name == "search_text" -> workspace.search(args.getString("text"), path)
            call.name == "find_file" -> findFile(args.getString("query"), workspace, cancel)
            call.name == "read_skill_file" -> skill!!.read(path)
            call.name == "write_file" -> {
                val file = workspace.resolve(path)
                val content = args.getString("content")
                val what = if (file.exists()) "Replace whole file" else "Create file"
                if (!listener.approve("$what: $path", content)) DENIED else {
                    file.parentFile?.mkdirs()
                    file.writeText(content)
                    Ops.log("FILE WRITTEN", path)
                    "Wrote ${content.length} characters to $path"
                }
            }
            call.name == "apply_patch" -> {
                val patch = args.getString("patch")
                if (!listener.approve("Edit files", patch)) DENIED else applyPatch(patch, workspace, cancel)
            }
            call.name == "run_command" -> {
                val command = args.getString("command")
                if (!listener.approve("Run command", command)) DENIED else shell(command, workspace, cancel)
            }
            else -> "Error: unknown tool ${call.name}"
        }
    } catch (e: Exception) {
        "Error: ${e.message}"
    }

    /** How servers say that a request is longer than the context. */
    private val OVERFLOW = Regex("context[_ ]length|exceeds? the (available )?context|maximum context|context window|prompt is too long|request too large", RegexOption.IGNORE_CASE)
    private const val DENIED = "The user declined this action. Ask what they want instead."

    fun findFile(query: String, workspace: Workspace, cancel: Cancel): String =
        Native.run(Native.builder(listOf(Native.CODEX_TOOLS, "search", "--limit", "40", "--", query), workspace.root), cancel = cancel)
            .output.ifBlank { "(nothing found)" }

    fun applyPatch(patch: String, workspace: Workspace, cancel: Cancel): String {
        val result = Native.run(
            Native.builder(listOf(Native.CODEX_TOOLS, "apply_patch"), workspace.root, mapOf("CODEX_TOOLS_ROOT" to workspace.root.path)),
            patch, cancel,
        )
        if (result.code == 0) Ops.log("PATCH APPLIED", result.output.lines().drop(1).joinToString(" ").trim())
        return if (result.code == 0) result.output else "Error: ${result.output}"
    }

    private fun shell(command: String, workspace: Workspace, cancel: Cancel): String {
        val builder = ProcessBuilder("/system/bin/sh", "-c", command).directory(workspace.root)
        builder.environment().putAll(Native.baseEnv())
        val result = Native.run(builder, cancel = cancel)
        return "exit code ${result.code}\n${result.output}"
    }
}

/** A saved conversation. */
class Conversation(val file: File) {
    val messages = mutableListOf<JSONObject>()
    var title = ""
    var memory = Memory()

    fun save() {
        val json = JSONObject().put("title", title).put("memory", memory.text).put("covered", memory.covered).put("messages", JSONArray(messages.toList()))
        val temp = File(file.path + ".tmp")
        temp.writeText(json.toString())
        temp.renameTo(file)
    }

    companion object {
        private val dir get() = File(App.app.filesDir, "chats").apply { mkdirs() }
        fun create() = Conversation(File(dir, "${System.currentTimeMillis()}.json"))
        fun files() = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedByDescending { it.lastModified() }

        /** Every saved chat that mentions [query], with the passage that does. */
        fun search(query: String): List<Pair<Conversation, String>> = files().mapNotNull { file ->
            val chat = runCatching { load(file) }.getOrNull() ?: return@mapNotNull null
            val texts = chat.messages.asSequence().map { it.optString("content") } + chat.memory.text
            texts.firstNotNullOfOrNull { ContextWindow.excerpt(it, listOf(query), 160) }?.let { chat to it }
                ?: if (chat.title.contains(query, true)) chat to "" else null
        }

        fun load(file: File) = Conversation(file).apply {
            val json = JSONObject(file.readText())
            title = json.optString("title")
            val list = json.getJSONArray("messages")
            for (i in 0 until list.length()) messages += list.getJSONObject(i)
            memory = Memory(json.optString("memory"), json.optInt("covered").coerceIn(0, messages.size))
        }
    }
}
