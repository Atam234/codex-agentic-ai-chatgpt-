package dev.codexmobile

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        Settings.init(this)
    }

    companion object {
        lateinit var app: App
        val ui = Handler(Looper.getMainLooper())
        val pool = Executors.newCachedThreadPool()!!

        fun asset(path: String): String = app.assets.open(path).bufferedReader().use { it.readText() }
        val workspace: File get() = File(app.filesDir, "workspace").apply { mkdirs() }
    }
}

/** What really happened in the app, newest first. */
object Ops {
    class Entry(val time: String, val tag: String, val text: String)
    private val list = ArrayDeque<Entry>()

    @Synchronized fun log(tag: String, text: String) {
        list.addFirst(Entry(java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()), tag, text))
        if (list.size > 50) list.removeLast()
    }

    @Synchronized fun recent(count: Int) = list.take(count)
}

enum class Backend { LOCAL, API }

object Settings {
    private lateinit var prefs: android.content.SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    var backend: Backend
        get() = if (prefs.getString("backend", "LOCAL") == "API") Backend.API else Backend.LOCAL
        set(v) = put("backend", v.name)
    @Volatile private var cached: Palette? = null
    var palette: Palette
        get() = cached ?: (Palette.values().find { it.name == prefs.getString("palette", "") } ?: Palette.ICE).also { cached = it }
        set(v) { cached = v; put("palette", v.name) }
    var baseUrl: String
        get() = prefs.getString("base_url", "")!!
        set(v) = put("base_url", v.trim().trimEnd('/'))
    var model: String
        get() = prefs.getString("model", "gpt-5.4-mini")!!
        set(v) = put("model", v.trim())
    var imageModel: String
        get() = prefs.getString("image_model", "gpt-image-1-mini")!!
        set(v) = put("image_model", v.trim())
    var speechModel: String
        get() = prefs.getString("speech_model", "gpt-4o-mini-tts")!!
        set(v) = put("speech_model", v.trim())
    var transcribeModel: String
        get() = prefs.getString("transcribe_model", "gpt-4o-mini-transcribe")!!
        set(v) = put("transcribe_model", v.trim())
    var localModel: String
        get() = prefs.getString("local_model", "")!!
        set(v) = put("local_model", v)
    var context: Int
        get() = prefs.getInt("context", 2048)
        set(v) = prefs.edit().putInt("context", v.coerceIn(1024, 8192)).apply()
    /** Tokens of history the API may see. Lower costs less and suits small self-hosted servers. */
    var apiWindow: Int
        get() = prefs.getInt("api_window", 128_000)
        set(v) = prefs.edit().putInt("api_window", v.coerceIn(4096, 1_000_000)).apply()
    /** Let the local model write summaries itself: better text, but minutes of work on a slow phone. */
    var aiMemory: Boolean
        get() = prefs.getBoolean("ai_memory", false)
        set(v) = prefs.edit().putBoolean("ai_memory", v).apply()
    var threads: Int
        get() = prefs.getInt("threads", 4)
        set(v) = prefs.edit().putInt("threads", v.coerceIn(1, 8)).apply()

    private fun put(key: String, value: String) = prefs.edit().putString(key, value).apply()

    /** The API key is stored encrypted; the AES key never leaves the Android Keystore. */
    var apiKey: String
        get() {
            val stored = prefs.getString("api_key", null) ?: return ""
            return try {
                val raw = Base64.decode(stored, Base64.NO_WRAP)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, raw, 0, 12))
                String(cipher.doFinal(raw, 12, raw.size - 12))
            } catch (e: Exception) {
                "" // the Keystore entry is gone; the user has to enter the key again
            }
        }
        set(v) {
            val value = v.trim()
            if (value.isEmpty()) {
                prefs.edit().remove("api_key").apply()
                return
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secret())
            put("api_key", Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP))
        }

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("api_key", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder("api_key", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }
}
