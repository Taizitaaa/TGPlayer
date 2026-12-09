package com.xtreamtv.home

import java.text.Normalizer

private val ADULT = Regex("adult(?!\\s*swim)|xxx|porn|erotic|\\bsex(o|y)?\\b|\\+\\s*18(?!\\d)|(?<!\\d)18\\s*\\+")

/** Nome de categoria ou canal com conteúdo adulto ("ADULTOS", "XXX", "+18"...). */
internal fun isAdult(name: String): Boolean {
    // isAdult roda para cada título do catálogo (dezenas de milhares): Regex compilado uma vez e atalho para texto ASCII
    val plain = if (name.all { it.code < 128 }) name else Normalizer.normalize(name, Normalizer.Form.NFKD).replace(DIACRITICS, "")
    return ADULT.containsMatchIn(plain.lowercase())
}

private val DIACRITICS = Regex("\\p{Mn}+")

/** Categorias adultas vão para o fim; as outras mantêm a ordem. */
internal fun List<HomeRow>.adultLast(): List<HomeRow> = sortedBy { isAdult(it.title) }
