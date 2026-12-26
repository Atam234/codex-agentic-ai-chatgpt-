package dev.codexmobile

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.media.MediaPlayer
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.File
import java.io.IOException

private fun MainActivity.page(title: String, build: LinearLayout.() -> Unit): ScrollView {
    val body = column(16)
    body.add(label(title, 22f, bold = true))
    body.build()
    return ScrollView(this).apply { addView(body) }
}

private fun MainActivity.card(title: String, note: String, onClick: () -> Unit) = column(14).apply {
    background = box(R.color.surface, 12, true)
    add(label(title, 16f, bold = true))
    add(label(note, 14f, R.color.muted), top = 2)
    isFocusable = true
    setOnClickListener { onClick() }
}

private fun MainActivity.heading(text: String) = label(text, 15f, R.color.muted, true)

class TasksScreen(main: MainActivity) : Screen(main) {
    override val view = main.page("Mga gawain") {
        val where = if (Settings.backend == Backend.LOCAL) "Local AI" else "API"
        add(main.heading("Suriin ang files sa workspace ($where)"), top = 18)
        Task.values().forEach { task -> add(main.card(task.title, task.note) { start(task) }, top = 8) }
        add(main.heading("Gumawa"), top = 22)
        add(main.card("Larawan", "Gumawa ng larawan mula sa salita (API)") { main.show(ImageScreen(main)) }, top = 8)
        add(main.card("Boses", "Gawing audio ang text (API o boses ng telepono)") { main.show(SpeechScreen(main)) }, top = 8)
        add(main.heading("Iba pa"), top = 22)
        add(main.card("Skills", "${Skills.all.size} skills mula sa mga repo") { main.show(SkillsScreen(main)) }, top = 8)
        add(main.card("OpenAI CLI", "Buong command line ng OpenAI, para sa API at Local AI") { main.show(CliScreen(main)) }, top = 8)
    }

    private fun start(task: Task) {
        Ai.problem(Settings.backend)?.let { return main.toast(it) }
        if (ChatSession.running) return main.toast("Itigil muna ang tumatakbong sagot.")
        val workspace = Workspace(App.workspace)
        main.background({ workspace.textFiles().map(workspace::relative).sorted() }) { files ->
            if (files.isEmpty()) {
                main.toast("Walang file sa workspace. Mag-import muna sa tab na Files.")
                return@background
            }
            main.choose(task.title, listOf("Lahat ng files (${files.size})") + files.take(500)) { pick ->
                val path = if (pick == 0) "" else files[pick - 1]
                val target = path.ifEmpty { "lahat ng files sa workspace" }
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

class SkillsScreen(main: MainActivity) : Screen(main) {
    private val list = main.column()
    private val search = main.input("Maghanap ng skill")
    override val view = main.page("Skills") {
        add(main.label("Ang napiling skill ay idinadagdag sa instructions ng AI. Ang iba ay nangangailangan ng serbisyo sa computer at bilang gabay lang dito.", 14f, R.color.muted), top = 6)
        add(search, top = 12)
        add(list, top = 4)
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
        Skills.all.filter { it.name.contains(query, true) || it.description.contains(query, true) }.forEach { skill ->
            list.add(main.card(skill.name, skill.description.take(160)) {
                main.choose(skill.name, listOf("Gamitin sa chat", "Basahin ang skill")) {
                    if (it == 0) { ChatSession.skill = skill; main.open(0) }
                    else main.show(TextScreen(main, skill.name, skill.body()) { main.show(SkillsScreen(main)) })
                }
            }, top = 8)
        }
    }

    override fun back(): Boolean { main.open(1); return true }
}

class ImageScreen(main: MainActivity) : Screen(main) {
    private val prompt = main.input("Ilarawan ang gusto mong larawan", lines = 3)
    private val picture = ImageView(main).apply { adjustViewBounds = true }
    private val status = main.label("", 14f, R.color.muted)
    private val actions = main.row()
    private var cancel: Cancel? = null
    private val go = main.button("Gumawa", true) { if (cancel != null) cancel?.cancel() else create() }
    private var size = "1024x1024"
    override val view = main.page("Larawan") {
        add(main.label("Gumagamit ng API (${Settings.imageModel}). May bayad ito sa OpenAI account mo.", 14f, R.color.muted), top = 6)
        add(prompt, top = 12)
        val sizes = main.row()
        val options = listOf("1024x1024" to "Parisukat", "1024x1536" to "Patayo", "1536x1024" to "Pahiga")
        val pick = main.button("Hugis: Parisukat") {}
        pick.setOnClickListener { main.choose("Hugis", options.map { it.second }) { size = options[it].first; pick.text = "Hugis: ${options[it].second}" } }
        sizes.add(pick, width = 0, weight = 1f)
        sizes.add(go, width = 0, weight = 1f, start = 8)
        add(sizes, top = 10)
        add(status, top = 10)
        add(picture, top = 10)
        add(actions, top = 10)
    }

    private fun create() {
        val text = prompt.text.toString().trim()
        if (text.isEmpty()) return main.toast("Ilagay muna ang paglalarawan")
        Ai.problem(Backend.API)?.let { return main.toast(it) }
        val token = Cancel()
        cancel = token
        go.text = "Itigil"
        status.text = "Ginagawa… karaniwang wala pang isang minuto."
        val file = File(main.cacheDir, "image.png")
        App.pool.execute {
            val error = runCatching { Ai.image(text, size, file, token) }.exceptionOrNull()
            // Decoded at half size: a full 1536 px bitmap is wasteful on a 720p screen.
            val bitmap = if (error == null) BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 2 }) else null
            App.ui.post {
                cancel = null
                go.text = "Gumawa"
                status.text = error?.message ?: ""
                if (bitmap == null) return@post
                picture.setImageBitmap(bitmap)
                actions.removeAllViews()
                actions.add(main.button("I-save") {
                    main.saveAs("larawan.png", "image/png") { uri ->
                        main.background({ main.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } } }) { main.toast("Na-save") }
                    }
                }, width = WRAP)
            }
        }
    }

    override fun closed() { cancel?.cancel() }
    override fun back(): Boolean { main.open(1); return true }
}

class SpeechScreen(main: MainActivity) : Screen(main) {
    private val text = main.input("Text na babasahin", lines = 5)
    private val status = main.label("", 14f, R.color.muted)
    private val file = File(main.cacheDir, "speech.mp3")
    private var player: MediaPlayer? = null
    private var cancel: Cancel? = null
    private var voice = "alloy"
    override val view = main.page("Boses") {
        add(text, top = 12)
        add(main.button("Basahin gamit ang telepono (offline)") { if (text.text.isNotBlank()) main.speakLocally(text.text.toString()) }, top = 10)
        val voices = listOf("alloy", "ash", "coral", "echo", "nova", "sage", "shimmer")
        val row = main.row()
        val pick = main.button("Boses: alloy") {}
        pick.setOnClickListener { main.choose("Boses ng API", voices) { voice = voices[it]; pick.text = "Boses: $voice" } }
        row.add(pick, width = 0, weight = 1f)
        row.add(main.button("Gamitin ang API", true) { create() }, width = 0, weight = 1f, start = 8)
        add(row, top = 10)
        add(status, top = 10)
        add(main.button("I-save ang huling audio (MP3)") {
            if (!file.exists()) main.toast("Wala pang audio") else main.saveAs("boses.mp3", "audio/mpeg") { uri ->
                main.background({ main.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } } }) { main.toast("Na-save") }
            }
        }, top = 10)
    }

    private fun create() {
        if (cancel != null || text.text.isBlank()) return
        Ai.problem(Backend.API)?.let { return main.toast(it) }
        val token = Cancel()
        cancel = token
        status.text = "Ginagawa ang audio…"
        val words = text.text.toString()
        App.pool.execute {
            val error = runCatching { Ai.speech(words, voice, file, token) }.exceptionOrNull()
            App.ui.post {
                cancel = null
                status.text = error?.message ?: if (words.length > 4000) "Unang 4000 letra lang ang nabasa." else ""
                if (error == null && !token.cancelled) try {
                    player?.release()
                    player = MediaPlayer().apply { setDataSource(file.path); prepare(); start() }
                } catch (e: IOException) {
                    status.text = "Hindi mapatugtog: ${e.message}"
                }
            }
        }
    }

    override fun closed() { cancel?.cancel(); player?.release() }
    override fun back(): Boolean { main.open(1); return true }
}

class CliScreen(main: MainActivity) : Screen(main) {
    private val command = main.input("models list")
    private val output = main.label("", 12f).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }
    private var cancel: Cancel? = null
    private val go = main.button("Patakbuhin", true) { if (cancel != null) cancel?.cancel() else run() }
    override val view = main.page("OpenAI CLI") {
        val where = if (Settings.backend == Backend.LOCAL) "Local AI" else "API"
        add(main.label("Kumokonekta sa: $where. Isulat ang command nang walang \"openai\". Ang mga file ay galing sa workspace.", 14f, R.color.muted), top = 6)
        add(command, top = 12)
        val row = main.row()
        row.add(main.button("Halimbawa") {
            val model = if (Settings.backend == Backend.LOCAL) "local" else Settings.model
            val samples = listOf(
                "--help", "models list", "explore files",
                "chat completions create --model $model --message '{role: user, content: Kumusta}'",
                "tokenizer --help", "responses create --help",
            )
            main.choose("Mga halimbawa", samples) { command.setText(samples[it]) }
        }, width = 0, weight = 1f)
        row.add(go, width = 0, weight = 1f, start = 8)
        add(row, top = 10)
        add(output, top = 14)
    }

    private fun run() {
        val args = try { split(command.text.toString().trim().removePrefix("openai ")) } catch (e: IOException) { return main.toast(e.message!!) }
        if (args.isEmpty()) return
        if (Settings.backend == Backend.LOCAL && "--help" !in args) Ai.problem(Backend.LOCAL)?.let { return main.toast(it) }
        val token = Cancel()
        cancel = token
        go.text = "Itigil"
        output.text = "Tumatakbo…"
        val env = Ai.cliEnv(Settings.backend)
        App.pool.execute {
            val text = StringBuilder()
            val problem = try {
                val result = Native.run(
                    Native.builder(listOf(Native.OPENAI_CLI) + args, App.workspace, env), cancel = token, timeoutSeconds = 600,
                ) { part -> synchronized(text) { text.append(part) }; App.ui.post { output.text = synchronized(text) { text.toString() } } }
                if (token.cancelled) "\n[itinigil]" else if (result.code != 0) "\n[exit code ${result.code}]" else ""
            } catch (e: Exception) {
                "\n${e.message}"
            }
            App.ui.post {
                cancel = null
                go.text = "Patakbuhin"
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
            if (quote != ' ') throw IOException("Kulang ang panipi (quote) sa command")
            if (open) out += word.toString()
            return out
        }
    }
}

class FilesScreen(main: MainActivity, private val path: String = "") : Screen(main) {
    private val workspace = Workspace(App.workspace)
    override val view: View = main.page(if (path.isEmpty()) "Files" else path) {
        if (path.isEmpty()) add(main.label("Ang mga file dito ang nababasa at nababago ng Agent.", 14f, R.color.muted), top = 6)
        val row = main.row()
        row.add(main.button("Bago") {
            main.ask("Bagong file", "halimbawa: index.html") { name ->
                if (name.isNotEmpty()) main.background({
                    val file = workspace.resolve("$path/$name")
                    file.parentFile?.mkdirs()
                    if (!file.createNewFile()) throw IOException("Mayroon nang ganyang file")
                    workspace.relative(file)
                }) { main.show(EditorScreen(main, it)) }
            }
        }, width = 0, weight = 1f)
        row.add(main.button("Import") {
            main.pickFile { uri ->
                val name = main.nameOf(uri)
                main.background({
                    val stream = main.contentResolver.openInputStream(uri) ?: throw IOException("Hindi mabuksan ang file")
                    if (name.endsWith(".zip", true)) workspace.unzip(stream) else {
                        val file = workspace.resolve("$path/${name.replace('/', '_')}")
                        if (file.exists()) throw IOException("Mayroon nang $name")
                        stream.use { input -> file.outputStream().use { input.copyTo(it) } }
                    }
                }) { main.show(FilesScreen(main, path)) }
            }
        }, width = 0, weight = 1f, start = 6)
        row.add(main.button("Export") {
            main.saveAs("workspace.zip", "application/zip") { uri ->
                main.background({ workspace.zip(main.contentResolver.openOutputStream(uri)!!) }) { main.toast("Na-export bilang zip") }
            }
        }, width = 0, weight = 1f, start = 6)
        add(row, top = 12)
        val entries = workspace.resolve(path).listFiles().orEmpty().sortedWith(compareBy({ it.isFile }, { it.name.lowercase() }))
        if (entries.isEmpty()) add(main.label("Walang file. Gumawa ng bago o mag-import ng file o zip.", 15f, R.color.muted), top = 20)
        entries.take(500).forEach { file ->
            val relative = workspace.relative(file)
            add(main.card(if (file.isDirectory) "${file.name}/" else file.name, if (file.isDirectory) "Folder" else "%,d bytes".format(file.length())) {
                if (file.isDirectory) main.show(FilesScreen(main, relative)) else main.show(EditorScreen(main, relative))
            }.apply {
                setOnLongClickListener {
                    main.confirm("Burahin?", relative, "Burahin") {
                        main.background({ file.deleteRecursively() }) { main.show(FilesScreen(main, path)) }
                    }
                    true
                }
            }, top = 8)
        }
        if (entries.isNotEmpty()) add(main.label("Pindutin nang matagal para magbura.", 13f, R.color.muted), top = 12)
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
        typeface = Typeface.MONOSPACE
        textSize = 13f
        setText(original)
    }
    override val view: View = main.column(12).apply {
        val top = main.row()
        top.add(main.label(path, 16f, bold = true), width = 0, weight = 1f)
        top.add(main.button("Kunin") {
            main.saveAs(file.name, "application/octet-stream") { uri ->
                main.background({ main.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } } }) { main.toast("Na-save") }
            }
        }, width = WRAP)
        if (editable) top.add(main.button("I-save", true) { file.writeText(field.text.toString()); main.toast("Na-save"); leave() }, width = WRAP, start = 6)
        add(top)
        if (editable) add(field, top = 8, height = 0, weight = 1f)
        else add(main.label("Hindi ma-edit dito ang file na ito (binary o masyadong malaki).", 15f, R.color.muted), top = 16)
    }

    private fun leave() = main.show(FilesScreen(main, path.substringBeforeLast('/', "")))

    override fun back(): Boolean {
        if (editable && field.text.toString() != original) main.confirm("Itapon ang mga binago?", path, "Itapon") { leave() } else leave()
        return true
    }
}

class ModelsScreen(main: MainActivity) : Screen(main) {
    private val body = main.column()
    private val progress = main.label("", 14f, R.color.muted)
    private var open = true
    override val view = main.page("Local AI") { add(body) }

    init {
        Engine.onChange = ::draw
        Models.onChange = ::draw
        draw()
        tick()
    }

    override fun closed() {
        open = false
        Engine.onChange = {}
        Models.onChange = {}
    }

    private fun tick() {
        if (!open) return
        Models.download?.let {
            progress.text = it.status.ifEmpty { "${it.info.title}: ${Models.size(it.bytes)} / ${Models.size(it.info.bytes)} (${it.bytes * 100 / it.info.bytes}%)" }
        }
        App.ui.postDelayed(::tick, 700)
    }

    private fun draw() {
        if (!open) return
        body.removeAllViews()
        val running = Engine.model?.name ?: ""
        val status = when (Engine.state) {
            Engine.State.READY -> "Tumatakbo: $running"
            Engine.State.STARTING -> "Nilo-load ang $running…"
            Engine.State.FAILED -> "Hindi tumakbo: ${Engine.error}"
            Engine.State.STOPPED -> "Nakapatay. Kapag may modelo na, gagana ito kahit walang internet."
        }
        body.add(main.label(status, 15f, if (Engine.state == Engine.State.FAILED) R.color.danger else R.color.text), top = 8)
        if (Engine.state == Engine.State.READY || Engine.state == Engine.State.STARTING) {
            val row = main.row()
            row.add(main.button("Patayin") { App.pool.execute { Engine.stop() } }, width = 0, weight = 1f)
            row.add(main.button("Mag-chat", true) { Settings.backend = Backend.LOCAL; main.open(0) }, width = 0, weight = 1f, start = 8)
            body.add(row, top = 10)
        }
        if (Engine.state != Engine.State.STOPPED) body.add(main.button("Tingnan ang log") {
            main.show(TextScreen(main, "Log", Engine.logText()) { main.open(3) })
        }, top = 8)

        val installed = Models.installed()
        if (installed.isNotEmpty()) body.add(main.heading("Nasa telepono"), top = 22)
        installed.forEach { file ->
            body.add(main.card(file.name, "${Models.size(file.length())} · I-tap para paandarin o burahin") {
                main.choose(file.name, listOf("Paandarin", "Burahin")) { if (it == 0) start(file) else delete(file) }
            }, top = 8)
        }

        Models.download?.let { job ->
            body.add(main.heading("Nagda-download"), top = 22)
            body.add(progress, top = 8)
            body.add(main.button("I-pause") { job.cancelled = true }, top = 8)
        }
        if (Models.message.isNotEmpty()) body.add(main.label(Models.message, 15f), top = 14)

        val names = installed.map { it.name }
        val missing = Models.catalog.filter { it.file !in names }
        if (missing.isNotEmpty()) body.add(main.heading("Puwedeng i-download"), top = 22)
        missing.forEach { info ->
            val started = File(Models.dir, info.file + ".part").length()
            val note = if (started > 0) " Naka-${started * 100 / info.bytes}% na." else ""
            body.add(main.card("${info.title} · ${Models.size(info.bytes)}", info.note + note) {
                if (Models.download != null) main.toast("May dina-download pa") else
                    main.confirm("I-download ang ${info.title}?", "${Models.size(info.bytes)} mula sa Hugging Face. Mas mabuting naka-Wi-Fi.", "I-download") { Models.startDownload(info) }
            }, top = 8)
        }
        body.add(main.button("Mag-import ng GGUF file") {
            main.pickFile { uri ->
                Models.message = "Kinokopya ang file…"
                draw()
                val name = main.nameOf(uri)
                App.pool.execute {
                    Models.message = try {
                        "Na-import: " + Models.import(name, main.contentResolver.openInputStream(uri) ?: throw IOException("hindi mabuksan")).name
                    } catch (e: Exception) {
                        e.message ?: "Hindi na-import"
                    }
                    App.ui.post(::draw)
                }
            }
        }, top = 16)
    }

    private fun start(file: File) {
        val go = { Models.message = ""; Settings.backend = Backend.LOCAL; App.pool.execute { Engine.start(file) }; Unit }
        if (file.length() > Engine.totalRam() * 45 / 100) {
            main.confirm("Malaki para sa RAM", "Maaaring bumagal o mag-hang ang telepono (${Models.size(Engine.totalRam())} ang RAM).", "Ituloy", go)
        } else go()
    }

    private fun delete(file: File) {
        if (Engine.model == file && Engine.state in listOf(Engine.State.READY, Engine.State.STARTING)) return main.toast("Patayin muna ang modelo")
        main.confirm("Burahin ang modelo?", file.name, "Burahin") { file.delete(); draw() }
    }
}

class SettingsScreen(main: MainActivity) : Screen(main) {
    private val key = main.input(if (Settings.apiKey.isEmpty()) "sk-…" else "Naka-save na ang key (i-type para palitan)", secret = true)
    private val url = main.input("https://api.openai.com/v1", Settings.baseUrl)
    private val model = main.input("Model", Settings.model)
    private val image = main.input("Model", Settings.imageModel)
    private val speech = main.input("Model", Settings.speechModel)
    private val transcribe = main.input("Model", Settings.transcribeModel)
    private val contextSize = main.input("2048", Settings.context.toString()).number()
    private val threads = main.input("4", Settings.threads.toString()).number()

    private fun android.widget.EditText.number() = apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }

    override val view = main.page("Settings") {
        fun row(title: String, field: View, note: String = "") {
            add(main.label(title, 15f, bold = true), top = 16)
            if (note.isNotEmpty()) add(main.label(note, 13f, R.color.muted))
            add(field, top = 6)
        }
        add(main.heading("API"), top = 18)
        row("API key", key, "Naka-encrypt sa telepono. Sa server lang na nasa ibaba ipinapadala.")
        if (Settings.apiKey.isNotEmpty()) add(main.button("Alisin ang key") { Settings.apiKey = ""; main.open(4) }, top = 6)
        row("Base URL", url, "Iwanang blangko para sa OpenAI. Puwede rin ang ibang OpenAI-compatible server, o Ollama sa Wi-Fi: http://192.168.x.x:11434/v1 (walang key).")
        row("Model sa chat", model)
        add(main.button("Kunin ang listahan ng models") {
            save()
            Ai.problem(Backend.API)?.let { return@button main.toast(it) }
            main.background({ Ai.models(Backend.API) }) { list -> main.choose("Models", list) { model.setText(list[it]); save() } }
        }, top = 6)
        row("Model sa larawan", image)
        row("Model sa boses", speech)
        row("Model sa transcription", transcribe)
        add(main.heading("Local AI"), top = 26)
        row("Context (tokens)", contextSize, "1024 hanggang 8192. Mas mataas, mas maraming RAM.")
        row("CPU threads", threads, "4 ang inirerekomenda sa Vivo Y12s; subukan ang 8.")
        add(main.button("I-save", true) { if (save()) main.toast("Na-save. I-restart ang modelo kung binago ang Local AI.") }, top = 20)
        add(main.button("Mga lisensya") {
            val names = main.assets.list("licenses")!!.toList()
            main.choose("Mga lisensya", names) { main.show(TextScreen(main, names[it], App.asset("licenses/${names[it]}")) { main.open(4) }) }
        }, top = 10)
    }

    private fun save(): Boolean {
        val newUrl = url.text.toString().trim()
        val typedKey = key.text.toString().trim()
        val apply = {
            Settings.baseUrl = newUrl
            Settings.model = model.text.toString()
            Settings.imageModel = image.text.toString()
            Settings.speechModel = speech.text.toString()
            Settings.transcribeModel = transcribe.text.toString()
            contextSize.text.toString().toIntOrNull()?.let { Settings.context = it }
            threads.text.toString().toIntOrNull()?.let { Settings.threads = it }
        }
        // A saved key belongs to the server it was entered for.
        if (newUrl.trimEnd('/') != Settings.baseUrl && typedKey.isEmpty() && Settings.apiKey.isNotEmpty()) {
            main.confirm("Palitan ang server?", "Aalisin ang naka-save na API key para hindi ito mapunta sa bagong server. Ilagay muli ang key kung kailangan.", "Palitan") {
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
