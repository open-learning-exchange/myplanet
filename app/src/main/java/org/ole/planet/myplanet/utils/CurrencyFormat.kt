package org.ole.planet.myplanet.utils

import java.util.Currency
import java.util.Locale

data class CurrencyFormat(val code: String, val symbol: String, val thousandsSeparator: String = ",", val decimalSeparator: String = ".") {
    val hasDistinctSeparators: Boolean get() = thousandsSeparator != decimalSeparator

    companion object {
        fun symbolFor(code: String): String {
            return Locale.getAvailableLocales()
                .filter { it.country.length == 2 && runCatching { Currency.getInstance(it)?.currencyCode }.getOrNull() == code }
                .mapNotNull { locale -> runCatching { Currency.getInstance(code).getSymbol(locale) }.getOrNull()?.takeIf { it.isNotBlank() } }
                .minWithOrNull(compareBy({ it.length }, { it }))
                ?: code
        }

        fun availableCurrencies(locale: Locale = Locale.getDefault()): Map<String, String> {
            return Currency.getAvailableCurrencies()
                .sortedBy { it.currencyCode }
                .associate { it.currencyCode to "${it.currencyCode} - ${it.getDisplayName(locale)}" }
        }
    }
}
