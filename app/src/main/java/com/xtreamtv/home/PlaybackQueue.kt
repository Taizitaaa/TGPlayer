package com.xtreamtv.home

/**
 * Lista de canais (a categoria aberta na Home) para trocar de canal dentro do player.
 * Fica em memória: a lista é grande demais para passar por Intent.
 */
object PlaybackQueue {
    var items: List<HomeItem> = emptyList()
        private set
    var index: Int = -1
    var repo: ContentRepository? = null
        private set

    fun set(list: List<HomeItem>, start: Int, repository: ContentRepository?) {
        items = list; index = start; repo = repository
    }

    fun clear() { items = emptyList(); index = -1 }
}
