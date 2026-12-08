package com.xtreamtv.home

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Aviso "carregando a lista…" mostrado em Configurações (a Home publica aqui; ela mesma não mostra nada na tela). */
object LoadStatus {
    private val _text = MutableStateFlow<String?>(null)
    val text: StateFlow<String?> = _text
    fun set(v: String?) { _text.value = v }
}
