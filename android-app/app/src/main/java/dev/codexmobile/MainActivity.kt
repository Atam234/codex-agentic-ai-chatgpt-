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
}

class MainActivity : Activity() {
    private lateinit var content: FrameLayout
    private val tabs = mutableListOf<TextView>()
    private var current = 0
    private var screen: Screen? = null
    private val results = mutableMapOf<Int, (Intent?) -> Unit>()
    private val permissions = mutableMapOf<Int, () -> Unit>()
    private var nextCode = 1
    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = column()
        content = FrameLayout(this)
        page.add(content, height = 0, weight = 1f)
        val bar = row().apply { setBackgroundColor(getColor(R.color.surface)) }
        listOf("Chat", "Gawain", "Files", "Modelo", "Settings").forEachIndexed { i, name ->
            val tab = label(name, 14f, R.color.muted, true).apply {
                gravity = android.view.Gravity.CENTER
                setOnClickListener { open(i) }
            }
            tabs += tab
            bar.add(tab, width = 0, height = dp(56), weight = 1f)
        }
        page.add(bar)
        setContentView(page)
        open(savedInstanceState?.getInt("tab") ?: if (Models.installed().isEmpty() && Settings.apiKey.isEmpty() && Settings.baseUrl.isEmpty()) 3 else 0)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putInt("tab", current)
    }

    override fun onDestroy() {
        screen?.closed()
        tts?.shutdown()
        super.onDestroy()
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
            view.setTextColor(getColor(if (i == tab) R.color.accent else R.color.muted))
            view.isSelected = i == tab
        }
    }

    fun show(next: Screen) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(content.windowToken, 0)
        screen?.closed()
        screen = next
        content.removeAllViews()
        content.addView(next.view)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (screen?.back() == true) return
        if (current != 0) open(0) else moveTaskToBack(true)
    }

    fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    fun confirm(title: String, message: String, action: String, onYes: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton(action) { _, _ -> onYes() }.setNegativeButton("Huwag", null).show()
    }

    fun choose(title: String, items: List<String>, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setItems(items.toTypedArray()) { _, i -> onPick(i) }
            .setNegativeButton("Isara", null).show()
    }

    fun ask(title: String, hint: String, value: String = "", onDone: (String) -> Unit) {
        val field = input(hint, value)
        val box = column(20).apply { addView(field, LinearLayout.LayoutParams(MATCH, WRAP)) }
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ -> onDone(field.text.toString().trim()) }.setNegativeButton("Huwag", null).show()
    }

    fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Codex Mobile", text))
        toast("Nakopya")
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
            toast("Walang app na kayang gumawa nito sa telepono")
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
        if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) action() else toast("Kailangan ang permiso sa mikropono")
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
                if (status == TextToSpeech.SUCCESS) { tts = engine; say(engine!!) } else toast("Walang text-to-speech sa telepono")
            }
        }
    }
}
