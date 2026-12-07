package com.xtreamtv.home

enum class RowStyle { POSTER, CARD }

/** Item genérico exibido nas fileiras. Mapeie Channel/filme/série para ele. */
data class HomeItem(
    val id: String,
    val title: String,
    val subtitle: String = "",        // gênero ou categoria
    val imageUrl: String? = null,     // logo / pôster
    val description: String = "",
    val progress: Int = -1,           // 0..100, -1 = sem barra
    val isSeries: Boolean = false,
    val added: Long = 0L,             // quando entrou no catálogo (segundos desde 1970); 0 = desconhecido
    val payload: Any? = null          // objeto original (ex.: Channel)
)

data class HomeRow(
    val title: String,
    val highlight: String = "",       // trecho em tom mais claro, ex.: "recentemente"
    val style: RowStyle = RowStyle.POSTER,
    val items: List<HomeItem>
)
