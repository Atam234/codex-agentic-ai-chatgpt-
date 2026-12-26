package dev.codexmobile

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

abstract class Screen(val main: MainActivity) {
    abstract val view: View
    /** Returns true when the screen handled the back button itself. */
    open fun back() = false
    open fun closed() {}
    open fun engineChanged() {}
}

private val TABS = listOf("CHAT", "TASKS", "FILES", "MODELS", "SETUP")

class MainActivity : Activity() {
    private lateinit var content: FrameLayout
    private val tabs = mutableListOf<TextView>()
    private var current = 0
    private val engineChanged: () -> Unit = { refreshStatus(); screen?.engineChanged() }
    private val status by lazy { label("", 10f) }
    private var screen: Screen? = null
    private val results = mutableMapOf<Int, (Intent?) -> Unit>()
    private val permissions = mutableMapOf<Int, () -> Unit>()
    private var nextCode = 1
    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(tone.style)
        super.onCreate(savedInstanceState)
        val page = column().apply { setBackgroundColor(tone.bg) }
        val header = row().apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
        header.add(icon(R.drawable.ic_note, tone.accent).apply {
            background = frame(Frame.PLAIN, tone.accent, tone.bg)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }, width = dp(36), height = dp(36))
        header.add(column().apply {
            add(caps("Codex Mobile", 15f).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) })
            add(label("AI FIELD TERMINAL / ${packageManager.getPackageInfo(packageName, 0).versionName}", 10f, tone.muted), top = 1)
        }, width = 0, weight = 1f, start = 12)
        header.add(status, width = WRAP)
        page.add(header)
        page.add(rule(), height = 1)
        content = FrameLayout(this)
        page.add(content, height = 0, weight = 1f)
        val bar = row().apply { setPadding(dp(8), dp(6), dp(8), dp(6)) }
        TABS.forEachIndexed { i, name ->
            val tab = label("", 11f).apply {
                gravity = android.view.Gravity.CENTER
                setLineSpacing(0f, 1.05f)
                text = "%02d\n%s".format(i + 1, name)
                setPadding(0, 0, 0, dp(4))
            }
            tabs += tab
            bar.add(tab, width = 0, height = dp(52), weight = 1f, start = if (i == 0) 0 else 5)
        }
        page.add(bar)
        setContentView(page)
        Engine.onChange = engineChanged
        open(savedInstanceState?.getInt("tab") ?: if (Models.installed().isEmpty() && Settings.apiKey.isEmpty() && Settings.baseUrl.isEmpty()) 3 else 0)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putInt("tab", current)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        // A newer activity may already be listening.
        if (Engine.onChange === engineChanged) Engine.onChange = {}
        screen?.closed()
        tts?.shutdown()
        super.onDestroy()
    }

    /** The dot in the header: whether the chosen AI can answer right now. */
    fun refreshStatus() {
        val local = Settings.backend == Backend.LOCAL
        val ready = Ai.problem(Settings.backend) == null
        status.text = (if (ready) "● " else "○ ") + (if (local) "LOCAL AI" else "API") + when {
            ready -> if (local) " ONLINE" else " SET"
            local && Engine.state == Engine.State.STARTING -> " LOADING"
            else -> " OFFLINE"
        }
        status.setTextColor(if (ready) tone.accent else tone.muted)
    }

    fun open(tab: Int) {
        current = tab
        show(
            when (tab) {
                0 -> ChatScreen(this)
                1 -> TasksScreen(this)
                2 -> FilesScreen(this)
                3 -> ModelsScreen(this)
                else -> SettingsScreen(this)
            }
        )
        tabs.forEachIndexed { i, view ->
            view.setTextColor(if (i == tab) tone.accent else tone.text)
            view.pressable(frame(Frame.TAB, if (i == tab) tone.accent else tone.line)) { open(i) }
            view.isSelected = i == tab
        }
    }

    fun show(next: Screen) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(content.windowToken, 0)
        screen?.closed()
        screen = next
        content.removeAllViews()
        content.addView(next.view)
        refreshStatus()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (screen?.back() == true) return
        if (current != 0) open(0) else moveTaskToBack(true)
    }

    fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    fun confirm(title: String, message: String, action: String, onYes: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton(action) { _, _ -> onYes() }.setNegativeButton("Cancel", null).show()
    }

    fun choose(title: String, items: List<String>, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setItems(items.toTypedArray()) { _, i -> onPick(i) }
            .setNegativeButton("Close", null).show()
    }

    fun ask(title: String, hint: String, value: String = "", onDone: (String) -> Unit) {
        val field = input(hint, value)
        val box = column(20).apply { addView(field, LinearLayout.LayoutParams(MATCH, WRAP)) }
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ -> onDone(field.text.toString().trim()) }.setNegativeButton("Cancel", null).show()
    }

    fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Codex Mobile", text))
        toast("Copied")
    }

    /** Runs [work] off the UI thread and reports a failure as a toast. */
    fun <T> background(work: () -> T, done: (T) -> Unit) {
        App.pool.execute {
            val result = runCatching(work)
            App.ui.post {
                if (!isDestroyed) result.fold(done) { toast(it.message ?: it.toString()) }
            }
        }
    }

    fun launch(intent: Intent, onResult: (Intent?) -> Unit) {
        val code = nextCode++
        results[code] = onResult
        try {
            startActivityForResult(intent, code)
        } catch (_: android.content.ActivityNotFoundException) {
            results.remove(code)
            toast("No app on this phone can do this")
        }
    }

    fun pickFile(onPick: (Uri) -> Unit) =
        launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")) { it?.data?.let(onPick) }

    fun saveAs(name: String, type: String, onPick: (Uri) -> Unit) =
        launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_TITLE, name)) {
            it?.data?.let(onPick)
        }

    fun nameOf(uri: Uri): String = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file"

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        results.remove(requestCode)?.invoke(if (resultCode == RESULT_OK) data else null)
    }

    fun withMicrophone(action: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return action()
        val code = nextCode++
        permissions[code] = action
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), code)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, grants: IntArray) {
        val action = permissions.remove(code) ?: return
        if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) action() else toast("Microphone permission is required")
    }

    /** Reads text aloud with the phone's own voice, without the internet. */
    fun speakLocally(text: String) {
        val say = { engine: TextToSpeech ->
            val filipino = Locale("fil", "PH")
            engine.language = if (engine.isLanguageAvailable(filipino) >= TextToSpeech.LANG_AVAILABLE) filipino else Locale.getDefault()
            text.chunked(TextToSpeech.getMaxSpeechInputLength() - 1).forEachIndexed { i, part ->
                engine.speak(part, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "say$i")
            }
        }
        tts?.let { return say(it) }
        var engine: TextToSpeech? = null
        engine = TextToSpeech(this) { status ->
            App.ui.post {
                if (status == TextToSpeech.SUCCESS) { tts = engine; say(engine!!) } else toast("This phone has no text-to-speech engine")
            }
        }
    }
}
