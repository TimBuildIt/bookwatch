package com.bookwatch.shared.domain

import com.bookwatch.shared.money.formatPrice
import com.bookwatch.shared.money.roundDiv
import com.bookwatch.shared.schema.Company

/**
 * What new trips, fuel and vehicles of a company are measured in. Every trip and fill-up keeps the unit it was entered
 * in, so switching never converts, rounds or relabels what is already recorded.
 */
enum class Units(val key: String, val label: String, val distance: String, val fuel: String, val hint: String) {
    Imperial("imperial", "Imperial", MILE, GALLON, "Miles, US gallons and miles per gallon."),
    Metric("metric", "Metric", KILOMETER, LITER, "Kilometers, liters and liters per 100 km.");

    /** Shown before [c] switches to this. */
    fun warning(c: Company): String {
        val from = of(c)
        val price = if (c.mileagePrice == 0L) "" else " The price per ${one(from.distance)}, ${formatPrice(c.mileagePrice, c.currency)}, becomes ${formatPrice(price(c.mileagePrice, from.distance, distance), c.currency)} per ${one(distance)}; check that it's what you want to charge."
        return "New trips, fuel and vehicles are entered in ${many(distance)} and ${many(fuel)}. What is already recorded keeps its own units, and so do the meters of your vehicles.$price"
    }

    companion object {
        fun of(c: Company?) = entries.firstOrNull { it.key == c?.units } ?: Imperial

        fun one(unit: String) = when (unit) { MILE -> "mile"; KILOMETER -> "kilometer"; GALLON -> "gallon"; LITER -> "liter"; else -> unit }
        fun many(unit: String) = one(unit) + if (one(unit) == unit) "" else "s"

        /** A price for each [from] as a price for each [to]. */
        fun price(price: Long, from: String, to: String): Long = when {
            from == MILE && to == KILOMETER -> roundDiv(price * 1_000_000, 1_609_344)
            from == KILOMETER && to == MILE -> roundDiv(price * 1_609_344, 1_000_000)
            else -> price
        }

        fun distance(amount: Long, from: String, to: String): Long = when {
            from == MILE && to == KILOMETER -> roundDiv(amount * 1_609_344, 1_000_000)
            from == KILOMETER && to == MILE -> roundDiv(amount * 1_000_000, 1_609_344)
            else -> amount
        }

        fun fuel(amount: Long, from: String, to: String): Long = when {
            from == GALLON && to == LITER -> roundDiv(amount * 3_785_412, 1_000_000)
            from == LITER && to == GALLON -> roundDiv(amount * 1_000_000, 3_785_412)
            else -> amount
        }
    }
}

const val MILE = "mi"
const val KILOMETER = "km"
const val GALLON = "gal"
const val LITER = "L"
