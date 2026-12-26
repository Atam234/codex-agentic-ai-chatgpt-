package dev.codexmobile

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Opens every screen at the size of a Vivo Y12s (720x1600). Saves pictures to CODEXMOBILE_SHOTS if set. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = App::class, qualifiers = "w360dp-h800dp-xhdpi")
class ScreenTest {
    private fun texts(view: View): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun shoot(main: MainActivity, name: String): List<TextView> {
        shadowOf(Looper.getMainLooper()).idle()
        val root = main.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        System.getenv("CODEXMOBILE_SHOTS")?.let { dir ->
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val all = texts(root).filter { it.isShown }
        assertTrue(name, all.any { it.text.isNotEmpty() })
        return all
    }

    private fun screens(suffix: String) {
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        File(App.workspace, "src").mkdirs()
        File(App.workspace, "index.html").writeText("<h1>Kumusta</h1>\n")
        shoot(main, "models$suffix")
        main.open(0)
        shoot(main, "chat-empty$suffix")
        val chat = Conversation.create()
        fun add(json: String) { chat.messages += JSONObject(json) }
        add("""{"role":"user","content":"Gumawa ng button sa index.html"}""")
        add("""{"role":"assistant","content":"Titingnan ko muna ang file.","tool_calls":[{"id":"1","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"index.html\"}"}}]}""")
        add("""{"role":"tool","tool_call_id":"1","content":"1| <h1>Kumusta</h1>"}""")
        chat.messages += JSONObject().put("role", "assistant").put("content", "## Tapos na\nNagdagdag ako ng **button** sa `index.html`:\n```\n<button>Pindutin</button>\n```\n- Gumagana sa lahat ng browser\n- Walang JavaScript")
        ChatSession.open(chat)
        val shown = shoot(main, "chat$suffix").map { it.text.toString() }
        assertTrue(shown.any { it.contains("• Gumagana") })
        main.open(1); shoot(main, "tasks$suffix")
        main.open(2); shoot(main, "files$suffix")
        main.open(4); shoot(main, "settings$suffix")
        main.show(SkillsScreen(main)); shoot(main, "skills$suffix")
        main.show(ImageScreen(main)); shoot(main, "image$suffix")
        main.show(SpeechScreen(main)); shoot(main, "speech$suffix")
        main.show(CliScreen(main)); shoot(main, "cli$suffix")
        main.show(EditorScreen(main, "index.html")); shoot(main, "editor$suffix")
        ChatSession.open(Conversation.create())
    }

    @Test fun light() = screens("")
    @Test @Config(qualifiers = "w360dp-h800dp-night-xhdpi") fun dark() = screens("-dark")
}
