package com.xtreamtv.home

import android.content.Context

/** Marcas do perfil atual em filmes e séries: assistido, minha lista e favorito (SharedPreferences). */
class UserMarks(ctx: Context) {
    private val sp = ctx.getSharedPreferences(
        "user_marks_" + (ProfileStore(ctx).currentId ?: "default"), Context.MODE_PRIVATE
    )

    enum class Kind(val key: String) { WATCHED("w"), LIST("l"), FAV("f") }

    fun has(kind: Kind, id: String) = sp.getStringSet(kind.key, emptySet())?.contains(id) == true

    /** Liga/desliga a marca e devolve o novo estado. */
    fun toggle(kind: Kind, id: String): Boolean {
        val set = HashSet(sp.getStringSet(kind.key, emptySet()).orEmpty())
        val on = set.add(id)
        if (!on) set.remove(id)
        sp.edit().putStringSet(kind.key, set).apply()
        return on
    }
}
