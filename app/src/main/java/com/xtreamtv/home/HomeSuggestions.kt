package com.xtreamtv.home

/**
 * Fileiras de sugestão da tela inicial: em alta, recém-chegados e algumas categorias.
 * Com a chave do TMDB, "em alta" são os títulos da semana no TMDB que existem na lista. Sem ela não
 * há como saber o que está em alta, então as fileiras usam nota e data (e o título diz isso).
 */
object HomeSuggestions {
    private const val PER_ROW = 20
    const val ROWS = 3                    // total de fileiras na tela inicial
    private const val MIN_ROW = 5
    private const val GOOD_SCORE = 7.0

    /**
     * Tela inicial enxuta, no estilo dos serviços de streaming: só 3 fileiras horizontais.
     * Filmes em alta, Séries em alta e Adicionados recentemente (sem repetir o que já apareceu acima).
     * Sem TMDB, "em alta" vira "bem avaliados" (filmes) e "atualizadas" (séries).
     * [movies] e [series] = catálogo das abas. Chamar fora da thread principal.
     */
    suspend fun build(movies: List<HomeRow>, series: List<HomeRow>): List<HomeRow> {
        val m = Catalog(movies)
        val s = Catalog(series)
        val out = ArrayList<HomeRow>()
        val used = HashSet<String>()
        fun add(title: String, highlight: String, items: List<HomeItem>) {
            val fresh = items.filter { it.id !in used }
            if (fresh.size >= MIN_ROW) {
                val row = fresh.take(PER_ROW)
                row.forEach { used += it.id }
                out += HomeRow(title, highlight, RowStyle.POSTER, row)
            }
        }

        val hotMovies = match(m.all, Tmdb.trendingCached(isSeries = false))
        if (hotMovies.size >= MIN_ROW) add("Filmes", "em alta", hotMovies)
        else add("Filmes", "bem avaliados", m.all.filter { score(it) >= GOOD_SCORE }.sortedByDescending { it.added })

        val hotSeries = match(s.all, Tmdb.trendingCached(isSeries = true))
        if (hotSeries.size >= MIN_ROW) add("Séries", "em alta", hotSeries)
        else add("Séries", "atualizadas", s.all.filter { it.added > 0 }.sortedByDescending { it.added })

        // listas M3U não informam a data: aí a terceira fileira some
        add("Adicionados", "recentemente", (m.all + s.all).filter { it.added > 0 }.sortedByDescending { it.added })
        return out.take(ROWS)
    }

    /** Catálogo sem nada adulto: a tela inicial é vista por todo mundo. */
    private class Catalog(rows: List<HomeRow>) {
        private val banned: Set<String> = rows.filter { isAdult(it.title) }.flatMapTo(HashSet()) { r -> r.items.map { it.id } }
        private fun safe(items: List<HomeItem>) = items.filter { it.id !in banned && !isAdult(it.title) }

        /** Categorias de verdade (sem a fileira de recentes, que tem [HomeRow.highlight]). */
        val categories = rows.filter { it.highlight.isBlank() && !isAdult(it.title) }
            .map { it.copy(items = safe(it.items)) }
        val all = categories.flatMap { it.items }.distinctBy { it.id }
    }

    private fun score(item: HomeItem): Double =
        if (item.description.startsWith("Nota ")) item.description.removePrefix("Nota ").replace(',', '.').toDoubleOrNull() ?: 0.0
        else 0.0

    /** Os títulos do catálogo que estão em [trending], na ordem do TMDB. */
    private fun match(items: List<HomeItem>, trending: List<Tmdb.Hot>): List<HomeItem> {
        if (trending.isEmpty()) return emptyList()
        val wanted = HashMap<String, Pair<Int, Int>>()          // título -> (posição, ano)
        trending.forEachIndexed { i, h -> h.titles.forEach { wanted.putIfAbsent(titleKey(it), i to h.year) } }
        wanted.remove("")
        val found = HashMap<Int, HomeItem>()
        for (item in items) {
            val (name, year) = Tmdb.clean(item.title)
            val (position, hotYear) = wanted[titleKey(name)] ?: continue
            val y = year.toIntOrNull()
            if (y != null && hotYear > 0 && Math.abs(y - hotYear) > 1) continue      // refilme ou homônimo
            found.putIfAbsent(position, item)
        }
        return found.toSortedMap().values.toList()
    }
}
