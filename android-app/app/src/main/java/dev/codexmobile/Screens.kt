package dev.codexmobile

import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.File
import java.io.IOException

fun MainActivity.page(kicker: String, title: String, build: LinearLayout.() -> Unit): ScrollView {
    val body = column(12)
    body.add(label(kicker.uppercase(), 11f, tone.muted), top = 4)
    body.add(headline(title), top = 2)
    body.build()
    return ScrollView(this).apply { addView(body) }
}

class TasksScreen(main: MainActivity) : Screen(main) {
    private class Slot(val icon: Int, val title: String, val note: String, val needs: Backend?, val media: Boolean = false, val run: () -> Unit)

    private val slots = listOf(R.drawable.ic_review, R.drawable.ic_adversarial, R.drawable.ic_security, R.drawable.ic_threat)
        .zip(Task.values()) { icon, task -> Slot(icon, task.title, task.note, Settings.backend) { start(task) } } + listOf(
        Slot(R.drawable.ic_image, "Image", "Create a picture from a description. Needs OpenAI.", Backend.API, media = true) { main.show(ImageScreen(main)) },
        Slot(R.drawable.ic_speech, "Speech", "Turn text into audio with the phone or the API.", null) { main.show(SpeechScreen(main)) },
        Slot(R.drawable.ic_skills, "Skills", "Browse ${Skills.all.size} instruction sets for the AI.", null) { main.show(SkillsScreen(main)) },
        Slot(R.drawable.ic_cli, "OpenAI CLI", "Run the full OpenAI command line against either AI.", null) { main.show(CliScreen(main)) },
    )
    private fun problem(slot: Slot) = if (slot.media) Ai.mediaProblem() else slot.needs?.let(Ai::problem)
    private var selected = 0
    private val body = main.column()
    override val view = main.page("Workspace / ${if (Settings.backend == Backend.LOCAL) "Local AI" else "API"}", "Pick a task.") { add(body, top = 14) }

    init { draw() }

    override fun engineChanged() = draw()

    private fun draw() {
        body.removeAllViews()
        val open = slots.count { problem(it) == null }
        body.add(main.panel("Task manifest", "$open / ${slots.size} ready") {
            slots.chunked(4).forEachIndexed { r, line ->
                val row = main.row()
                line.forEachIndexed { c, slot ->
                    val index = r * 4 + c
                    val on = index == selected
                    val locked = problem(slot) != null
                    row.add(main.column().apply {
                        gravity = android.view.Gravity.CENTER
                        add(main.icon(slot.icon, if (locked) tone.muted else tone.text), width = main.dp(28), height = main.dp(28))
                        if (locked) add(main.icon(R.drawable.ic_lock, tone.muted), top = 4, width = main.dp(12), height = main.dp(12))
                        contentDescription = slot.title + if (locked) ", locked" else ""
                        isSelected = on
                        pressable(main.frame(Frame.SLOT, if (on) tone.accent else tone.line, tone.slot, if (on) tone.accent else 0)) { selected = index; draw() }
                    }, width = 0, height = main.dp(72), weight = 1f, start = if (c == 0) 0 else 8)
                }
                add(row, top = if (r == 0) 12 else 8)
            }
            val slot = slots[selected]
            val problem = problem(slot)
            val detail = main.row()
            detail.add(main.icon(slot.icon), width = main.dp(28), height = main.dp(28))
            detail.add(main.column().apply {
                add(main.label(slot.title, 15f))
                add(main.label(slot.note, 12f, tone.muted), top = 2)
            }, width = 0, weight = 1f, start = 12)
            add(detail, top = 16)
            if (problem != null) add(main.label(problem, 12f, tone.accent), top = 10)
            add(main.button(if (problem == null) "Open task" else "Unlock", true) {
                when {
                    problem == null -> slot.run()
                    slot.needs == Backend.API -> main.open(4)
                    else -> main.open(3)
                }
            }, top = 14)
        })
        body.add(operationsLog(main), top = 12)
    }

    private fun start(task: Task) {
        if (ChatSession.running) return main.toast("Stop the running reply first.")
        val workspace = Workspace(App.workspace)
        main.background({ workspace.textFiles().map(workspace::relative).sorted() }) { files ->
            if (files.isEmpty()) {
                main.toast("The workspace is empty. Import files in the Files tab first.")
                return@background
            }
            main.choose(task.title, listOf("All files (${files.size})") + files.take(500)) { pick ->
                val path = if (pick == 0) "" else files[pick - 1]
                val target = path.ifEmpty { "all files in the workspace" }
                main.background({
                    val request = "${task.title}: $target"
                    // The local model gets the text directly; small models are poor at exploring with tools.
                    if (Settings.backend == Backend.API) request else "$request\n\n${workspace.bundle(path, Settings.context * 3 / 2)}"
                }) { text ->
                    ChatSession.open(Conversation.create())
                    ChatSession.send(text, task)
                    main.open(0)
                }
            }
        }
    }
}

private fun operationsLog(main: MainActivity) = main.panel("Operations log", "this session") {
    val entries = Ops.recent(6)
    if (entries.isEmpty()) add(main.label("Nothing has run yet.", 12f, tone.muted), top = 10)
    entries.forEachIndexed { i, entry ->
        val line = main.row().apply { gravity = android.view.Gravity.TOP; setPadding(0, main.dp(9), 0, main.dp(9)) }
        line.add(main.label(entry.time, 11f, tone.muted), width = WRAP)
        line.add(main.column().apply {
            add(main.label(entry.tag, 11f, tone.accent))
            if (entry.text.isNotBlank()) add(main.label(entry.text.take(120), 11f), top = 1)
        }, width = 0, weight = 1f, start = 12)
        addEntry(line, i == 0)
    }
}

class SkillsScreen(main: MainActivity) : Screen(main) {
    private val list = main.column()
    private val search = main.input("Search skills")
    override val view = main.page("Tasks / Skills", "Add a skill.") {
        add(main.label("A skill is added to the AI's instructions. Some need desktop tools and only serve as a guide here.", 12f, tone.muted), top = 6)
        add(search, top = 12)
        add(list, top = 12)
    }

    init {
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) = draw()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        draw()
    }

    private fun draw() {
        list.removeAllViews()
        val query = search.text.toString().trim()
        val found = Skills.all.filter { it.name.contains(query, true) || it.description.contains(query, true) }
        list.add(main.panel("Skill manifest", "${found.size} / ${Skills.all.size}") {
            add(View(main), height = main.dp(6))
            found.forEachIndexed { i, skill ->
                addEntry(main.entry(skill.name, skill.description.let { if (it.length > 110) it.take(110) + "…" else it }, R.drawable.ic_skills) {
                    main.choose(skill.name, listOf("Use in chat", "Read the skill")) {
                        if (it == 0) { ChatSession.skill = skill; main.open(0) }
                        else main.show(TextScreen(main, skill.name, skill.body()) { main.show(SkillsScreen(main)) })
                    }
                }, i == 0)
            }
        })
    }

    override fun back(): Boolean { main.open(1); return true }
}

class ImageScreen(main: MainActivity) : Screen(main) {
    private val prompt = main.input("Describe the picture you want", lines = 3)
    private val picture = ImageView(main).apply { adjustViewBounds = true }
    private val status = main.label("", 12f, tone.muted)
    private val actions = main.row()
    private var cancel: Cancel? = null
    private val go = main.button("Create", true) { if (cancel != null) cancel?.cancel() else create() }
    private var size = "1024x1024"
    override val view = main.page("Tasks / Image", "Create an image.") {
        add(main.label("Uses the API (${Settings.imageModel}) and is billed to your OpenAI account.", 12f, tone.muted), top = 6)
        add(prompt, top = 12)
        val sizes = main.row()
        val options = listOf("1024x1024" to "Square", "1024x1536" to "Portrait", "1536x1024" to "Landscape")
        val pick = main.button("Shape: Square") {}
        pick.setOnClickListener { main.choose("Shape", options.map { it.second }) { size = options[it].first; pick.text = "Shape: ${options[it].second}" } }
        sizes.add(pick, width = 0, weight = 1f)
        sizes.add(go, width = 0, weight = 1f, start = 8)
        add(sizes, top = 10)
        add(status, top = 10)
        add(picture, top = 10)
        add(actions, top = 10)
    }

    private fun create() {
        val text = prompt.text.toString().trim()
        if (text.isEmpty()) return main.toast("Enter a description first")
        Ai.mediaProblem()?.let { return main.toast(it) }
        val token = Cancel()
        cancel = token
        go.text = "Stop"
        status.text = "Creating… this usually takes under a minute."
        val file = File(main.cacheDir, "image.png")
        App.pool.execute {
            val error = runCatching { Ai.image(text, size, file, token) }.exceptionOrNull()
            // Decoded at half size: a full 1536 px bitmap is wasteful on a 720p screen.
            val bitmap = if (error == null) BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 2 }) else null
            App.ui.post {
                cancel = null
                go.text = "Create"
                status.text = error?.message ?: ""
                if (bitmap == null) return@post
                picture.setImageBitmap(bitmap)
                actions.removeAllViews()
                actions.add(main.button("Save") {
                    main.saveAs("image.png", "image/png") { uri ->
                        main.background({ main.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } } }) { main.toast("Saved") }
                    }
                }, width = WRAP)
            }
        }
    }

    override fun closed() { cancel?.cancel() }
    override fun back(): Boolean { main.open(1); return true }
}

class SpeechScreen(main: MainActivity) : Screen(main) {
    private val text = main.input("Text to speak", lines = 5)
    private val status = main.label("", 12f, tone.muted)
    private val file = File(main.cacheDir, "speech.mp3")
    private var player: MediaPlayer? = null
    private var cancel: Cancel? = null
    private var voice = "alloy"
    override val view = main.page("Tasks / Speech", "Speak a text.") {
        add(text, top = 12)
        add(main.button("Speak with the phone (offline)") { if (text.text.isNotBlank()) main.speakLocally(text.text.toString()) }, top = 10)
        val voices = listOf("alloy", "ash", "coral", "echo", "nova", "sage", "shimmer")
        val row = main.row()
        val pick = main.button("Voice: alloy") {}
        pick.setOnClickListener { main.choose("API voice", voices) { voice = voices[it]; pick.text = "Voice: $voice" } }
        row.add(pick, width = 0, weight = 1f)
        row.add(main.button("Use the API", true) { create() }, width = 0, weight = 1f, start = 8)
        add(row, top = 10)
        add(status, top = 10)
        add(main.button("Save last audio (MP3)") {
            if (!file.exists()) main.toast("No audio yet") else main.saveAs("speech.mp3", "audio/mpeg") { uri ->
                main.background({ main.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } } }) { main.toast("Saved") }
            }
        }, top = 10)
    }

    private fun create() {
        if (cancel != null || text.text.isBlank()) return
        Ai.mediaProblem()?.let { return main.toast(it) }
        val token = Cancel()
        cancel = token
        status.text = "Creating the audio…"
        val words = text.text.toString()
        App.pool.execute {
            val error = runCatching { Ai.speech(words, voice, file, token) }.exceptionOrNull()
            App.ui.post {
                cancel = null
                status.text = error?.message ?: if (words.length > 4000) "Only the first 4,000 characters were spoken." else ""
                if (error == null && !token.cancelled) try {
                    player?.release()
                    player = MediaPlayer().apply { setDataSource(file.path); prepare(); start() }
                } catch (e: IOException) {
                    status.text = "Could not play: ${e.message}"
                }
            }
        }
    }

    override fun closed() { cancel?.cancel(); player?.release() }
    override fun back(): Boolean { main.open(1); return true }
}

class CliScreen(main: MainActivity) : Screen(main) {
    private val command = main.input("models list")
    private val output = main.label("", 11f).apply { setTextIsSelectable(true) }
    private var cancel: Cancel? = null
    private val go = main.button("Run", true) { if (cancel != null) cancel?.cancel() else run() }
    override val view = main.page("Tasks / OpenAI CLI", "Run a command.") {
        val where = if (Settings.backend == Backend.LOCAL) "Local AI" else "API"
        add(main.label("Connects to $where. Type the command without \"openai\". File paths are relative to the workspace.", 12f, tone.muted), top = 6)
        add(command, top = 12)
        val row = main.row()
        row.add(main.button("Examples") {
            val model = if (Settings.backend == Backend.LOCAL) "local" else Settings.model
            val samples = listOf(
                "--help", "models list", "explore files",
                "chat completions create --model $model --message '{role: user, content: Hello}'",
                "tokenizer --help", "responses create --help",
            )
            main.choose("Examples", samples) { command.setText(samples[it]) }
        }, width = 0, weight = 1f)
        row.add(go, width = 0, weight = 1f, start = 8)
        add(row, top = 10)
        add(main.panel("Output") { add(output, top = 10) }, top = 14)
    }

    private fun run() {
        val args = try { split(command.text.toString().trim().removePrefix("openai ")) } catch (e: IOException) { return main.toast(e.message!!) }
        if (args.isEmpty()) return
        if (Settings.backend == Backend.LOCAL && "--help" !in args) Ai.problem(Backend.LOCAL)?.let { return main.toast(it) }
        val token = Cancel()
        cancel = token
        go.text = "Stop"
        output.text = "Running…"
        val env = Ai.cliEnv(Settings.backend)
        App.pool.execute {
            val text = StringBuilder()
            val problem = try {
                val result = Native.run(
                    Native.builder(listOf(Native.OPENAI_CLI) + args, App.workspace, env), cancel = token, timeoutSeconds = 600,
                ) { part -> synchronized(text) { text.append(part) }; App.ui.post { output.text = synchronized(text) { text.toString() } } }
                if (token.cancelled) "\n[stopped]" else if (result.code != 0) "\n[exit code ${result.code}]" else ""
            } catch (e: Exception) {
                "\n${e.message}"
            }
            App.ui.post {
                cancel = null
                go.text = "Run"
                output.text = synchronized(text) { text.toString() } + problem
            }
        }
    }

    override fun closed() { cancel?.cancel() }
    override fun back(): Boolean { main.open(1); return true }

    companion object {
        /** Splits a command line like a shell does, without running a shell. */
        fun split(line: String): List<String> {
            val out = mutableListOf<String>()
            val word = StringBuilder()
            var quote = ' '
            var open = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    quote != ' ' && c == quote -> quote = ' '
                    c == '\\' && quote != '\'' && i + 1 < line.length -> { word.append(line[++i]); open = true }
                    quote != ' ' -> word.append(c)
                    c == '\'' || c == '"' -> { quote = c; open = true }
                    c.isWhitespace() -> if (open) { out += word.toString(); word.clear(); open = false }
                    else -> { word.append(c); open = true }
                }
                i++
            }
            if (quote != ' ') throw IOException("The command has an unclosed quote")
            if (open) out += word.toString()
            return out
        }
    }
}

class FilesScreen(main: MainActivity, private val path: String = "") : Screen(main) {
    private val workspace = Workspace(App.workspace)
    override val view: View = main.page("Workspace / ${path.ifEmpty { "root" }}", if (path.isEmpty()) "Your files." else path.substringAfterLast('/')) {
        if (path.isEmpty()) add(main.label("The Agent can read and change what is stored here.", 12f, tone.muted), top = 6)
        val row = main.row()
        row.add(main.button("New", true) {
            main.ask("New file", "for example: index.html") { name ->
                if (name.isNotEmpty()) main.background({
                    val file = workspace.resolve("$path/$name")
                    file.parentFile?.mkdirs()
                    if (!file.createNewFile()) throw IOException("That file already exists")
                    workspace.relative(file)
                }) { main.show(EditorScreen(main, it)) }
            }
        }, width = 0, weight = 1f)
        row.add(main.button("Import") {
            main.pickFile { uri ->
                val name = main.nameOf(uri)
                main.background({
                    val stream = main.contentResolver.openInputStream(uri) ?: throw IOException("Could not open the file")
                    if (name.endsWith(".zip", true)) workspace.unzip(stream) else {
                        val file = workspace.resolve("$path/${name.replace('/', '_')}")
                        if (file.exists()) throw IOException("$name already exists")
                        stream.use { input -> file.outputStream().use { input.copyTo(it) } }
                    }
                }) { main.show(FilesScreen(main, path)) }
            }
        }, width = 0, weight = 1f, start = 6)
        row.add(main.button("Export") {
            main.saveAs("workspace.zip", "application/zip") { uri ->
                main.background({ workspace.zip(main.contentResolver.openOutputStream(uri)!!) }) { main.toast("Exported as zip") }
            }
        }, width = 0, weight = 1f, start = 6)
        add(row, top = 12)
        val entries = workspace.resolve(path).listFiles().orEmpty().sortedWith(compareBy({ it.isFile }, { it.name.lowercase() }))
        val used = entries.filter { it.isFile }.sumOf { it.length() }
        add(main.panel("File manifest", "${entries.size} items / ${"%,d".format(used)} B") {
            if (entries.isEmpty()) add(main.label("Empty. Create a file, or import a file or zip.", 13f, tone.muted), top = 12)
            else add(View(main), height = main.dp(6))
            entries.take(500).forEachIndexed { i, file ->
                val relative = workspace.relative(file)
                addEntry(main.entry(if (file.isDirectory) "${file.name}/" else file.name, if (file.isDirectory) "Folder" else "%,d bytes".format(file.length()),
                    if (file.isDirectory) R.drawable.ic_files else R.drawable.ic_file) {
                    if (file.isDirectory) main.show(FilesScreen(main, relative)) else main.show(EditorScreen(main, relative))
                }.apply {
                    setOnLongClickListener {
                        main.confirm("Delete?", relative, "Delete") {
                            main.background({ file.deleteRecursively() }) { main.show(FilesScreen(main, path)) }
                        }
                        true
                    }
                }, i == 0)
            }
        }, top = 12)
        if (entries.isNotEmpty()) add(main.label("Press and hold an item to delete it.", 11f, tone.muted), top = 10)
    }

    override fun back(): Boolean {
        if (path.isEmpty()) return false
        main.show(FilesScreen(main, path.substringBeforeLast('/', "")))
        return true
    }
}

class EditorScreen(main: MainActivity, private val path: String) : Screen(main) {
    private val file = Workspace(App.workspace).resolve(path)
    private val editable = file.length() < 200_000 && Workspace.isText(file)
    private val original = if (editable) file.readText() else ""
    private val field = main.input("", lines = 10).apply {
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        textSize = 13f
        setText(original)
    }
    override val view: View = main.column(12).apply {
        val top = main.row()
        top.add(main.label(path, 14f), width = 0, weight = 1f)
        top.add(main.button("Export") {
            main.saveAs(file.name, "application/octet-stream") { uri ->
                main.background({ main.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } } }) { main.toast("Saved") }
            }
        }, width = WRAP)
        if (editable) top.add(main.button("Save", true) { file.writeText(field.text.toString()); main.toast("Saved"); leave() }, width = WRAP, start = 6)
        add(top)
        if (editable) add(field, top = 8, height = 0, weight = 1f)
        else add(main.label("This file cannot be edited here because it is binary or too large.", 13f, tone.muted), top = 16)
    }

    private fun leave() = main.show(FilesScreen(main, path.substringBeforeLast('/', "")))

    override fun back(): Boolean {
        if (editable && field.text.toString() != original) main.confirm("Discard changes?", path, "Discard") { leave() } else leave()
        return true
    }
}

fun MainActivity.startModel(file: File, started: () -> Unit) {
    val go = {
        Models.message = ""
        Settings.backend = Backend.LOCAL
        if (Engine.model != file || Engine.state != Engine.State.READY) App.pool.execute { Engine.start(file) }
        started()
    }
    val total = Engine.ram().second
    if (file.length() > total * 45 / 100) {
        confirm("Large for this phone", "The phone may slow down or freeze. It has ${Models.size(total)} of RAM.", "Start anyway", go)
    } else go()
}

/** Loads the provider's current model list and lets the user search it. */
fun MainActivity.pickModel(done: () -> Unit) {
    toast("Loading the ${Settings.provider.title} models…")
    background({ Ai.models(Backend.API) }) { all ->
        if (all.isEmpty()) return@background toast("The server listed no models. Type the name in the Setup tab.")
        val search = input("Search ${all.size} models")
        var shown = all
        val names = android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1)
        val list = android.widget.ListView(this).apply { adapter = names }
        fun draw() {
            shown = all.filter { it.contains(search.text.toString().trim(), true) }
            names.clear()
            names.addAll(shown.map { if (Provider.isFree(it)) "$it  FREE" else it })
        }
        draw()
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) = draw()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        val box = column(16).apply { add(search); add(list, top = 8, height = dp(360)) }
        val dialog = android.app.AlertDialog.Builder(this).setTitle("${Settings.provider.title} models").setView(box).setNegativeButton("Close", null).show()
        list.setOnItemClickListener { _, _, i, _ ->
            Settings.model = shown[i]
            ContextWindow.reset()
            dialog.dismiss()
            done()
        }
    }
}

class ModelsScreen(main: MainActivity) : Screen(main) {
    private val body = main.column()
    private val progress = main.column()
    private var open = true
    override val view = main.page("On-device / no internet needed", "Run it locally.") { add(body, top = 14) }

    init {
        Models.onChange = ::draw
        draw()
        tick()
    }

    override fun engineChanged() = draw()

    override fun closed() {
        open = false
        Models.onChange = {}
    }

    private fun tick() {
        if (!open) return
        Models.download?.let {
            progress.removeAllViews()
            val part = it.bytes.toFloat() / it.info.bytes
            progress.add(main.meter(it.status.ifEmpty { it.info.title }, "${Models.size(it.bytes)} / ${Models.size(it.info.bytes)}", part))
        }
        App.ui.postDelayed(::tick, 700)
    }

    private fun draw() {
        if (!open) return
        body.removeAllViews()
        val running = Engine.state == Engine.State.READY || Engine.state == Engine.State.STARTING
        body.add(main.panel("Engine", Engine.state.name) {
            val status = when (Engine.state) {
                Engine.State.READY -> "Running ${Engine.model?.name}"
                Engine.State.STARTING -> "Loading ${Engine.model?.name}…"
                Engine.State.FAILED -> "Failed: ${Engine.error}"
                Engine.State.STOPPED -> "No model is running. Start one below, or download one first."
            }
            add(main.label(status, 13f, if (Engine.state == Engine.State.FAILED) tone.danger else tone.text), top = 10)
            if (running) {
                val row = main.row()
                row.add(main.button("Open chat", true) { Settings.backend = Backend.LOCAL; main.open(0) }, width = 0, weight = 1f)
                row.add(main.button("Stop") { App.pool.execute { Engine.stop() } }, width = 0, weight = 1f, start = 8)
                add(row, top = 12)
            }
            if (Engine.state != Engine.State.STOPPED) add(main.button("View log") {
                main.show(TextScreen(main, "Engine log", Engine.logText()) { main.open(3) })
            }, top = 8)
        })

        val installed = Models.installed()
        val names = installed.map { it.name }
        val missing = Models.catalog.filter { it.file !in names }
        body.add(main.panel("Model manifest", "${installed.size} installed") {
            Models.download?.let { job ->
                add(progress.apply { (parent as? android.view.ViewGroup)?.removeView(this) }, top = 12)
                add(main.button("Pause download") { job.cancelled = true }, top = 10)
            }
            if (Models.message.isNotEmpty()) add(main.label(Models.message, 13f, tone.accent), top = 10)
            add(View(main), height = main.dp(6))
            installed.forEachIndexed { i, file ->
                addEntry(main.entry(file.name, "Installed / ${Models.size(file.length())}", R.drawable.ic_models) {
                    main.choose(file.name, listOf("Start", "Delete")) { if (it == 0) start(file) else delete(file) }
                }, i == 0)
            }
            missing.forEachIndexed { i, info ->
                val done = File(Models.dir, info.file + ".part").length()
                val note = if (done > 0) " ${done * 100 / info.bytes}% downloaded." else ""
                addEntry(main.entry("${info.title} / ${Models.size(info.bytes)}", info.note + note, R.drawable.ic_storage) {
                    if (Models.download != null) main.toast("Another download is running") else
                        main.confirm("Download ${info.title}?", "${Models.size(info.bytes)} from Hugging Face. Wi-Fi recommended.", "Download") { Models.startDownload(info) }
                }, i == 0 && installed.isEmpty())
            }
            add(main.button("Import GGUF file") { import() }, top = 10)
        }, top = 12)

        body.add(main.panel("Device diagnostics", "Android ${android.os.Build.VERSION.RELEASE}") {
            val (free, total) = Engine.ram()
            add(main.meter("RAM in use", "${Models.size(total - free)} / ${Models.size(total)}", 1f - free.toFloat() / maxOf(total, 1), R.drawable.ic_ram), top = 12)
            val disk = main.filesDir
            val used = disk.totalSpace - disk.usableSpace
            add(main.meter("Storage in use", "${Models.size(used)} / ${Models.size(disk.totalSpace)}", used.toFloat() / maxOf(disk.totalSpace, 1), R.drawable.ic_storage), top = 12)
            val charge = main.getSystemService(android.os.BatteryManager::class.java).getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (charge in 0..100) add(main.meter("Battery", "$charge%", charge / 100f, R.drawable.ic_battery), top = 12)
        }, top = 12)
        body.add(operationsLog(main), top = 12)
    }

    private fun import() = main.pickFile { uri ->
        Models.message = "Copying the file…"
        draw()
        val name = main.nameOf(uri)
        App.pool.execute {
            Models.message = try {
                "Imported " + Models.import(name, main.contentResolver.openInputStream(uri) ?: throw IOException("Could not open the file")).name
            } catch (e: Exception) {
                e.message ?: "Import failed"
            }
            App.ui.post(::draw)
        }
    }

    private fun start(file: File) = main.startModel(file) {}

    private fun delete(file: File) {
        if (Engine.model == file && Engine.state in listOf(Engine.State.READY, Engine.State.STARTING)) return main.toast("Stop the model first")
        main.confirm("Delete model?", file.name, "Delete") { file.delete(); draw() }
    }
}

class SettingsScreen(main: MainActivity) : Screen(main) {
    private val key = main.input(if (Settings.apiKey.isEmpty()) "Paste your key" else "Key saved. Type to replace it", secret = true)
    private val url = main.input("https://", Settings.customUrl)
    private val model = main.input("Pick one below", Settings.model)
    private val image = main.input("Model", Settings.imageModel)
    private val speech = main.input("Model", Settings.speechModel)
    private val transcribe = main.input("Model", Settings.transcribeModel)
    private val contextSize = main.input("2048", Settings.context.toString()).number()
    private val window = main.input("2048", Settings.apiWindow.toString()).number()
    private val threads = main.input("4", Settings.threads.toString()).number()

    private fun android.widget.EditText.number() = apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }

    override val view = main.page("Configuration", "Set it up.") {
        fun LinearLayout.field(title: String, field: View, note: String = "") {
            add(main.label(title.uppercase(), 11f, tone.muted), top = 14)
            add(field, top = 5)
            if (note.isNotEmpty()) add(main.label(note, 11f, tone.muted), top = 4)
        }
        add(main.panel("Palette", tone.title) {
            val row = main.row()
            Palette.values().forEachIndexed { i, palette ->
                row.add(main.toggle(palette.title, palette == tone) {
                    Settings.palette = palette
                    main.recreate()
                }.apply { if (palette != tone) setTextColor(palette.accent) }, width = 0, weight = 1f, start = if (i == 0) 0 else 6)
            }
            add(row, top = 12)
        }, top = 14)
        val provider = Settings.provider
        add(main.panel("Online AI", if (Settings.apiKey.isEmpty()) "no key" else "key saved") {
            add(main.button("Provider: ${provider.title}") {
                val all = Provider.values()
                main.choose("Provider", all.map { it.title + if (Settings.hasKey(it)) "  (key saved)" else "" }) { pick ->
                    if (all[pick] == provider || !save()) return@choose
                    Settings.provider = all[pick]
                    main.open(4)
                }
            }, top = 12)
            add(main.label(provider.note, 12f, tone.muted), top = 6)
            if (provider == Provider.CUSTOM) field("Server address", url, "For Ollama, no key is needed: http://192.168.x.x:11434/v1")
            field("API key", key, "Encrypted on this phone. Sent only to ${if (provider == Provider.CUSTOM) "the server above" else provider.title}.")
            if (provider.keyPage.isNotEmpty() || Settings.apiKey.isNotEmpty()) {
                val row = main.row()
                if (provider.keyPage.isNotEmpty()) row.add(main.button("Get a key") {
                    try { main.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(provider.keyPage))) }
                    catch (_: android.content.ActivityNotFoundException) { main.toast("Open ${provider.keyPage} in a browser") }
                }, width = 0, weight = 1f)
                if (Settings.apiKey.isNotEmpty()) row.add(main.button("Remove key") { Settings.apiKey = ""; main.open(4) }, width = 0, weight = 1f, start = if (row.childCount == 0) 0 else 8)
                add(row, top = 8)
            }
            field("Chat model", model)
            add(main.button("Choose a model", true) { if (save()) main.pickModel { main.open(4) } }, top = 8)
            if (provider.media) {
                field("Image model", image)
                field("Speech model", speech)
                field("Transcription model", transcribe)
            } else add(main.label("Free services may log your chats or use them for training. Do not send private data.", 11f, tone.muted), top = 10)
        }, top = 12)
        add(main.panel("History", "context window") {
            field("API history in tokens", window, "4096 to 1000000. Lower costs less. For Ollama, use its context size.")
            add(main.label("SUMMARIES ON LOCAL AI", 11f, tone.muted), top = 14)
            val row = main.row()
            fun draw() {
                row.removeAllViews()
                row.add(main.toggle("Fast", !Settings.aiMemory) { Settings.aiMemory = false; draw() }, width = 0, weight = 1f)
                row.add(main.toggle("By the AI", Settings.aiMemory) { Settings.aiMemory = true; draw() }, width = 0, weight = 1f, start = 6)
            }
            draw()
            add(row, top = 5)
            add(main.label("Fast keeps the key sentences at once. By the AI reads better but can take minutes on this phone. The API always writes its own.", 11f, tone.muted), top = 4)
        }, top = 12)
        add(main.panel("Local engine", "applies on restart") {
            field("Context in tokens", contextSize, "1024 to 8192. Higher values use more RAM.")
            field("CPU threads", threads, "4 suits the Vivo Y12s. Try 8 to compare.")
        }, top = 12)
        add(main.button("Save settings", true) { if (save()) { main.toast("Saved"); main.refreshStatus() } }, top = 14)
        add(main.button("Licenses") {
            val names = main.assets.list("licenses")!!.toList()
            main.choose("Licenses", names) { main.show(TextScreen(main, names[it], App.asset("licenses/${names[it]}")) { main.open(4) }) }
        }, top = 8)
    }

    private fun save(): Boolean {
        val newUrl = url.text.toString().trim()
        val typedKey = key.text.toString().trim()
        val apply = {
            if (Settings.provider == Provider.CUSTOM) Settings.baseUrl = newUrl
            Settings.model = model.text.toString()
            ContextWindow.reset()
            Settings.imageModel = image.text.toString()
            Settings.speechModel = speech.text.toString()
            Settings.transcribeModel = transcribe.text.toString()
            window.text.toString().toIntOrNull()?.let { Settings.apiWindow = it }
            contextSize.text.toString().toIntOrNull()?.let { Settings.context = it }
            threads.text.toString().toIntOrNull()?.let { Settings.threads = it }
        }
        // A saved key belongs to the server it was entered for.
        if (Settings.provider == Provider.CUSTOM && newUrl.trimEnd('/') != Settings.baseUrl && typedKey.isEmpty() && Settings.apiKey.isNotEmpty()) {
            main.confirm("Change server?", "The saved API key will be removed so it is not sent to the new server. Enter a key again if you need one.", "Change") {
                Settings.apiKey = ""
                apply()
                main.open(4)
            }
            return false
        }
        apply()
        if (typedKey.isNotEmpty()) Settings.apiKey = typedKey
        return true
    }
}
