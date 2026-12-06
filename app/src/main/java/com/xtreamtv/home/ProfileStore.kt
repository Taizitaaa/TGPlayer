package com.xtreamtv.home

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Profile(val id: String, val name: String, val color: Int)

/** Perfis do aparelho (nome + cor). Cada perfil tem o próprio "Continuar assistindo". */
class ProfileStore(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    companion object {
        const val MAX = 4
        val COLORS = listOf(
            0xFFE5484D.toInt(), 0xFFF76B15.toInt(), 0xFFF5B400.toInt(), 0xFF30A46C.toInt(),
            0xFF12A594.toInt(), 0xFF3E63DD.toInt(), 0xFF8E4EC6.toInt(), 0xFFD6409F.toInt()
        )
    }

    fun all(): List<Profile> {
        val arr = JSONArray(sp.getString("list", "[]"))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Profile(o.getString("id"), o.getString("name"), o.getInt("color"))
        }
    }

    private fun save(list: List<Profile>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color)) }
        sp.edit().putString("list", arr.toString()).apply()
    }

    fun add(name: String, color: Int): Profile {
        val p = Profile(System.currentTimeMillis().toString(), name.trim(), color)
        save(all() + p)
        return p
    }

    fun update(id: String, name: String, color: Int) =
        save(all().map { if (it.id == id) it.copy(name = name.trim(), color = color) else it })

    fun delete(id: String) {
        save(all().filter { it.id != id })
        ctx.getSharedPreferences("watch_history_$id", Context.MODE_PRIVATE).edit().clear().apply()
        if (currentId == id) currentId = null
    }

    var currentId: String?
        get() = sp.getString("current", null)
        set(v) { sp.edit().putString("current", v).apply() }

    fun current(): Profile? = all().firstOrNull { it.id == currentId }
}
