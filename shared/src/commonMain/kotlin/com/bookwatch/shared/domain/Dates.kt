package com.bookwatch.shared.domain

import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

fun todayIso(tz: TimeZone = TimeZone.currentSystemDefault()): String = Clock.System.now().toLocalDateTime(tz).date.toString()
fun addDays(iso: String, days: Int): String = LocalDate.parse(iso).plus(days, DateTimeUnit.DAY).toString()
fun addMonths(iso: String, months: Int): String = LocalDate.parse(iso).plus(months, DateTimeUnit.MONTH).toString()
fun daysBetween(from: String, to: String): Int = LocalDate.parse(to).toEpochDays() - LocalDate.parse(from).toEpochDays()
fun isIsoDate(text: String): Boolean = Regex("""\d{4}-\d{2}-\d{2}""").matches(text) && runCatching { LocalDate.parse(text) }.isSuccess

/** "Dec 21", for texts made here rather than on a screen. */
fun shortDay(iso: String): String = LocalDate.parse(iso).let { "${it.month.name.take(3).lowercase().replaceFirstChar(Char::uppercase)} ${it.dayOfMonth}" }
