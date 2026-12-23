package org.ole.planet.myplanet.utils

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

object AmountUtils {
    fun parse(text: CharSequence?): Double? =
        text?.toString()?.trim()?.replace(',', '.')?.toDoubleOrNull()

    fun toPlainString(value: Double): String =
        BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    fun format(value: Double, currency: CurrencyFormat? = null): String {
        val rounded = BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP)
        if (currency != null) return formatCurrency(rounded, currency)
        return if (rounded.stripTrailingZeros().scale() <= 0) {
            String.format(Locale.getDefault(), "%d", rounded.toLong())
        } else {
            String.format(Locale.getDefault(), "%.2f", rounded)
        }
    }

    private fun formatCurrency(rounded: BigDecimal, currency: CurrencyFormat): String {
        val (whole, fraction) = rounded.abs().toPlainString().split('.')
        val grouped = whole.reversed().chunked(3).joinToString(currency.thousandsSeparator).reversed()
        val sign = if (rounded.signum() < 0) "-" else ""
        val decimals = if (fraction == "00") "" else "${currency.decimalSeparator}$fraction"
        return "$sign${currency.symbol}$grouped$decimals"
    }
}
