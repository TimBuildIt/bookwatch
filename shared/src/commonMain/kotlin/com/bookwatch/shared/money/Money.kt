package com.bookwatch.shared.money

import kotlin.math.abs

/** "$1,234.50". Money is whole cents everywhere; this is display only. */
fun formatMoney(cents: Long, currency: String = "$"): String {
    val value = abs(cents)
    val whole = (value / 100).toString().reversed().chunked(3).joinToString(",").reversed()
    return "${if (cents < 0) "-" else ""}$currency$whole.${(value % 100).toString().padStart(2, '0')}"
}

/** Reads a decimal number exactly into units of 10^-[digits]. Null when it isn't one or has more digits than that. */
fun parseDecimal(text: String, digits: Int): Long? {
    val cleaned = text.trim().trimStart('$', '€', '£').replace(",", "").trim()
    val negative = cleaned.startsWith("-")
    val body = cleaned.removePrefix("-").trimStart('$', '€', '£')
    if (body.isEmpty() || body == "." || body.count { it == '.' } > 1 || body.any { it !in '0'..'9' && it != '.' }) return null
    val whole = body.substringBefore('.').ifEmpty { "0" }
    val fraction = body.substringAfter('.', "").trimEnd('0')
    if (fraction.length > digits || whole.length > 12) return null
    val value = (whole + fraction.padEnd(digits, '0')).toLongOrNull() ?: return null
    return if (negative) -value else value
}

fun parseMoney(text: String): Long? = parseDecimal(text, 2)

/** The shortest text for a value in units of 10^-[digits], with at least [min] decimals. */
fun formatDecimal(value: Long, digits: Int, min: Int = 0): String {
    val body = abs(value).toString().padStart(digits + 1, '0')
    val fraction = body.takeLast(digits).trimEnd('0').padEnd(min, '0')
    return (if (value < 0) "-" else "") + body.dropLast(digits) + if (fraction.isEmpty()) "" else ".$fraction"
}

/** Unit prices are ten-thousandths of a dollar: "$3.459", "$0.0375", "$75.00". */
fun formatPrice(price: Long, currency: String = "$"): String =
    (if (price < 0) "-" else "") + currency + formatDecimal(abs(price), 4, 2)

fun formatQty(qty: Long): String = formatDecimal(qty, 3)
fun formatPercent(p: Long): String = formatDecimal(p, 3) + "%"

/** Division that rounds halves away from zero, the way people round money. */
fun roundDiv(value: Long, by: Long): Long = if (by < 0) roundDiv(-value, -by) else if (value >= 0) (value + by / 2) / by else -((-value + by / 2) / by)

/** Quantity (thousandths) × unit price (ten-thousandths) in cents, plus a markup. */
fun lineAmount(qty: Long, unitPrice: Long, markupPercent: Long = 0): Long {
    val base = roundDiv(qty * unitPrice, 100_000)
    return base + roundDiv(base * markupPercent, 100_000)
}

fun centsToPrice(cents: Long) = cents * 100
fun priceToCents(price: Long) = roundDiv(price, 100)
fun percentOf(cents: Long, percent: Long) = roundDiv(cents * percent, 100_000)
