package dev.codexmobile

import org.json.JSONArray
import java.io.IOException

class Skill(val id: String, val source: String, val name: String, val description: String, val files: List<String>) {
    fun body(): String = App.asset("skills/$id/SKILL.md").substringAfter("---").substringAfter("---").trim()

    fun read(path: String): String {
        if (path !in files) throw IOException("Walang ganitong file sa skill. Mayroon: ${files.take(60).joinToString(", ")}")
        return App.asset("skills/$id/$path").take(30_000)
    }
}

object Skills {
    val all: List<Skill> by lazy {
        val index = JSONArray(App.asset("skills/index.json"))
        List(index.length()) { i ->
            index.getJSONObject(i).run {
                val files = getJSONArray("files")
                Skill(
                    getString("id"), getString("source"), getString("name"), getString("description"),
                    List(files.length()) { files.getString(it) },
                )
            }
        }
    }

    fun find(id: String?) = all.find { it.id == id }
}
