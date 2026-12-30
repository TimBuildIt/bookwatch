package com.bookwatch.shared

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.bookwatch.shared.domain.Billing
import com.bookwatch.shared.domain.Books
import com.bookwatch.shared.domain.Documents
import com.bookwatch.shared.domain.Reminders
import com.bookwatch.shared.domain.Reports
import com.bookwatch.shared.domain.TimeBook
import com.bookwatch.shared.domain.recalculate
import com.bookwatch.shared.schema.Line
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.Store
import com.bookwatch.shared.store.createLocalCompany
import com.bookwatch.shared.store.link
import com.bookwatch.shared.time.Periods
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/** A device with one company, at noon on 2026-12-28 in New York unless a test moves the clock. */
class World(driver: JdbcSqliteDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)) {
    val tz = TimeZone.of("America/New_York")
    var clock = at(28, 12)
    var today = "2026-12-28"
    val store = Store(driver) { clock }
    val documents = Documents(store) { today }
    val time = TimeBook(store) { clock }
    val billing = Billing(store, documents, time)
    val books = Books(store, documents) { today }
    val reports = Reports(store, time)
    val reminders = Reminders(store, books, documents) { today }
    val periods = Periods(tz)
    val company = store.createLocalCompany("Mine", "Me", false).id
    val me = store.link(company)!!.memberId!!
    val bank = store.get(Tables.company, company)!!.moneyAccountId!!
    val customer = Tables.party.new(company) { name = "Acme"; isCustomer = true }.also { store.save(it) }

    fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime(2026, 12, day, hour, minute).toInstant(tz).toEpochMilliseconds()

    fun line(description: String, quantity: Long, price: Long, tax: Boolean = false, more: Line.() -> Unit = {}) = Tables.line.new(company) {
        this.description = description; qty = quantity; unitPrice = price; taxable = tax; more(); recalculate()
    }

    fun rate(cents: Long, daily: Long? = null) = Tables.rate.new(company) { name = "Std"; hourlyCents = cents; overtimeDailyMinutes = daily }.also { store.save(it) }

    fun order(title: String, company: String = this.company, party: String? = customer.id) = documents.new(company, com.bookwatch.shared.schema.DocType.WORK_ORDER) { this.title = title; partyId = party }.also { documents.save(it, emptyList()) }

    fun worked(order: String?, day: Int, from: Int, to: Int, party: String? = customer.id, task: String? = null) = Tables.timeEntry.new(company) {
        memberId = me; startAt = at(day, from); endAt = at(day, to); time.assign(this, party, order, taskId = task)
        // Time from before work orders were a must.
        if (order == null) importKey = "older"
    }.also { time.save(it) }
}
