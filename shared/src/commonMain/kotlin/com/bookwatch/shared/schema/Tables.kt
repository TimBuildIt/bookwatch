package com.bookwatch.shared.schema

/*
 * Every table in BookWatch. This file is the only definition: SQLite, PostgreSQL and sync all follow it.
 *
 * Units: *Cents = whole cents. unitPrice / *Price = ten-thousandths of a dollar (so $3.459 a gallon and $0.0375
 * a screw are exact). qty = thousandths. *Percent = thousandths of a percent (6.25% = 6250). *At = UTC milliseconds.
 * *On and date = a calendar day, "yyyy-mm-dd". *Id = the id of another row.
 *
 * Never rename, remove or reuse a column: older apps still sync with it.
 */

/** A set of books. Its id is also its [companyId]. */
class Company(t: TableDef<Company>) : Entity(t) {
    var name by text()
    var address by text()
    var phone by text()
    var email by text()
    var logoId by optText()
    var currency by text("$")
    /** Printed at the bottom of quotes and invoices. */
    var quoteTerms by text()
    var invoiceTerms by text()
    var dueDays by number(30)
    var taxRateId by optText()
    var rateId by optText()
    var moneyAccountId by optText()
    /** "imperial" or "metric": what new trips, fuel and vehicles are measured in. See domain/Units. */
    var units by text("imperial")
    /** Ten-thousandths of a dollar per mile, or per kilometer when [units] is metric. */
    var mileagePrice by number()
    var defaultMarkupPercent by number()
    var personal by flag()
    /** "cash" or "accrual": when income and spending count in the summary. Changes no records. See domain/Reports. */
    var accounting by text("cash")
    /** Years that are finished, like "2024,2025". See domain/ClosedYears. */
    var closedYears by text()
}

/**
 * Someone money or work is exchanged with. The same business can be a customer and a supplier; saving a sale or a
 * purchase ticks the right one by itself, see domain/People.
 */
class Party(t: TableDef<Party>) : Entity(t) {
    var name by text()
    var isCustomer by flag()
    var isSupplier by flag()
    var contact by text()
    var phone by text()
    var email by text()
    var website by text()
    var address by text()
    /** Our account number with this supplier. */
    var accountNumber by text()
    var notes by text()
    var dueDays by optNumber()
    var taxExempt by flag()
    /** For customers where another place's sales tax applies. */
    var taxRateId by optText()
    var rateId by optText()
    /** What buying from this supplier usually is; new receipts start with it. */
    var categoryId by optText()
    var archived by flag()
}

class Rate(t: TableDef<Rate>) : Entity(t) {
    var name by text()
    var hourlyCents by number()
    var overtimeDailyMinutes by optNumber()
    var overtimeWeeklyMinutes by optNumber()
    /** Whole percent: 150 is time and a half. */
    var overtimePercent by number(150)
}

/** A sales tax with what it applies to, because that differs from state to state. */
class TaxRate(t: TableDef<TaxRate>) : Entity(t) {
    var name by text()
    var percent by number()
    var taxMaterials by flag(true)
    var taxLabor by flag()
    /** Purchases charged on to a customer. */
    var taxPurchases by flag()
    var taxMileage by flag()
}

/** Groups work orders, purchases and time to see what something cost. */
class Project(t: TableDef<Project>) : Entity(t) {
    var name by text()
    var partyId by optText()
    var status by text("active")
    var budgetCents by number()
    var startOn by optText()
    var dueOn by optText()
    var notes by text()
    var archived by flag()
}

object DocType {
    const val QUOTE = "quote"
    const val WORK_ORDER = "work_order"
    const val INVOICE = "invoice"
    const val PURCHASE_ORDER = "purchase_order"
    const val GOODS_RECEIPT = "goods_receipt"
    const val BILL = "bill"
    val SALES = listOf(QUOTE, WORK_ORDER, INVOICE)
    val PURCHASING = listOf(PURCHASE_ORDER, GOODS_RECEIPT, BILL)
}

/** A quote, work order, invoice, purchase order, goods receipt or purchase invoice ("bill"). See [DocType]. */
class Document(t: TableDef<Document>) : Entity(t) {
    var type by text()
    var number by text()
    var status by text("draft")
    var partyId by optText()
    var projectId by optText()
    var title by text()
    var description by text()
    var siteAddress by text()
    var date by optText()
    var dueOn by optText()
    var scheduledOn by optText()
    var assignedTo by optText()
    /** The document this one was made from. */
    var sourceId by optText()
    var assetId by optText()
    var rateId by optText()
    var taxRateId by optText()
    var taxPercent by number()
    var discountCents by number()
    var notes by text()
    var terms by text()
    /** The supplier's own invoice or slip number. */
    var theirNumber by text()
    /** The customer's purchase order; a line can have its own. */
    var poNumber by text()
    /** What the meter of the vehicle ([assetId]) showed, in tenths of a [meterUnit]. */
    var meter by optNumber()
    /** "mi", "km" or "hr". */
    var meterUnit by text("mi")
    /** Worked out from the lines on every save, so lists and reports don't have to load them. */
    var totalCents by number()
    var taxCents by number()
}

/** A part of a work order, such as Electrical or Mechanical. Time, lines and purchases can be put under one. */
class Task(t: TableDef<Task>) : Entity(t) {
    var documentId by text()
    var position by number()
    var name by text()
    var notes by text()
    var done by flag()
    /** For work that is charged differently from the rest of the work order. */
    var rateId by optText()
}

object LineKind {
    const val LABOR = "labor"
    const val ITEM = "item"
    const val MILEAGE = "mileage"
    const val EXPENSE = "expense"
    const val OTHER = "other"
}

class Line(t: TableDef<Line>) : Entity(t) {
    var documentId by text()
    var position by number()
    var kind by text(LineKind.OTHER)
    var itemId by optText()
    /** The line this one was copied from (work order → invoice, purchase order → goods receipt …). */
    var sourceLineId by optText()
    /** The purchase this line bills on to the customer. */
    var sourceTxnId by optText()
    var date by optText()
    var description by text()
    var qty by number(1000)
    var unit by text()
    var unitPrice by number()
    /** What one costs us, for profit. */
    var unitCost by number()
    var markupPercent by number()
    var taxable by flag()
    var amountCents by number()
    var projectId by optText()
    var categoryId by optText()
    var partNumber by text()
    /** These three are only set when they differ from the whole document's. */
    var poNumber by text()
    var assetId by optText()
    var meter by optNumber()
    var meterUnit by text("mi")
    /** The part of the work order it belongs to; an invoice line keeps it, to show the same parts. A deleted one counts as none. */
    var taskId by optText()
    /** More about it, also printed for the customer. */
    var note by text()
}

/** Time worked. No end means the timer is running. */
class TimeEntry(t: TableDef<TimeEntry>) : Entity(t) {
    var memberId by optText()
    var startAt by number()
    var endAt by optNumber()
    var note by text()
    var breakMinutes by number()
    var partyId by optText()
    /** Always set on new time, see [com.bookwatch.shared.domain.TimeBook.problem]; older and mirrored time can lack it. */
    var workOrderId by optText()
    var taskId by optText()
    var projectId by optText()
    var billable by flag(true)
    var rateId by optText()
    /** Copies of the rate, so changing a rate later never changes past work. */
    var rateCents by optNumber()
    var overtimeDailyMinutes by optNumber()
    var overtimeWeeklyMinutes by optNumber()
    var overtimePercent by optNumber()
    /** Tenths of a [mileageUnit]. */
    var mileageTenths by number()
    /** "mi" or "km"; [mileagePrice] is for one of these. */
    var mileageUnit by text("mi")
    var mileagePrice by number()
    var invoiceId by optText()
    /** The invoice line it is part of, so removing the line frees the time again. */
    var invoiceLineId by optText()
    /** What the entry came to on its invoice. */
    var lockedCents by optNumber()
    /** Set on the copy kept in your own company of time worked for another one. */
    var mirrorOf by optText()
    var mirrorCompany by text()
    var importKey by optText()
}

class TimePause(t: TableDef<TimePause>) : Entity(t) {
    var entryId by text()
    var startAt by number()
    var endAt by optNumber()
}

/** A bank account, credit card, cash or loan. */
class MoneyAccount(t: TableDef<MoneyAccount>) : Entity(t) {
    var name by text()
    var kind by text("bank")
    var lastFour by text()
    var openingCents by number()
    var openingOn by optText()
    var notes by text()
    var archived by flag()
}

class Category(t: TableDef<Category>) : Entity(t) {
    var name by text()
    var income by flag()
    /** The line of the tax return this goes on. */
    var taxLine by text()
    var archived by flag()
}

object TxnType {
    const val INCOME = "income"
    const val EXPENSE = "expense"
    const val TRANSFER = "transfer"
}

/** Money moving: in, out, or between two of our own accounts. The amount is never negative unless it's a refund. */
class Txn(t: TableDef<Txn>) : Entity(t) {
    var type by text(TxnType.EXPENSE)
    var date by text()
    var accountId by optText()
    /** Transfers: where the money went. */
    var toAccountId by optText()
    var partyId by optText()
    var amountCents by number()
    var taxCents by number()
    var categoryId by optText()
    var method by text()
    var checkNumber by text()
    var memo by text()
    /** The invoice or purchase invoice this pays. */
    var documentId by optText()
    var projectId by optText()
    var workOrderId by optText()
    var taskId by optText()
    var assetId by optText()
    /** To be charged on to the customer of [workOrderId]. */
    var billable by flag()
    var cleared by flag()
    var importKey by optText()
    var poNumber by text()
    /** The number on their invoice or receipt. */
    var theirNumber by text()
}

/**
 * What was paid too much on one invoice, or given back with a credit note, and then used to pay another of the same
 * customer. No money moves, so it isn't a [Txn]. What is left of a credit is worked out, never stored.
 */
class Credit(t: TableDef<Credit>) : Entity(t) {
    var date by text()
    var partyId by optText()
    var fromDocumentId by text()
    var toDocumentId by text()
    var amountCents by number()
}

/** Splits a transaction. When a transaction has splits, they add up to it and reports use them. */
class TxnSplit(t: TableDef<TxnSplit>) : Entity(t) {
    var txnId by text()
    var position by number()
    var description by text()
    var categoryId by optText()
    var projectId by optText()
    var assetId by optText()
    var itemId by optText()
    /** Below zero when an item left, as on income. */
    var qty by number(1000)
    var amountCents by number()
    var partNumber by text()
    var poNumber by text()
}

class Item(t: TableDef<Item>) : Entity(t) {
    var name by text()
    var description by text()
    var partNumber by text()
    var barcode by text()
    var size by text()
    var weight by text()
    var unit by text("ea")
    var category by text()
    var location by text()
    var costPrice by number()
    /** Used when [markupPercent] is 0; otherwise the price is cost plus markup. */
    var sellPrice by number()
    var markupPercent by number()
    var taxable by flag(true)
    var trackStock by flag(true)
    var minQty by number()
    var archived by flag()
}

/** What an item is called and costs at one supplier. */
class ItemVendor(t: TableDef<ItemVendor>) : Entity(t) {
    var itemId by text()
    var partyId by text()
    var partNumber by text()
    var price by number()
    var lastOn by optText()
}

/** A stock count correction or anything else that isn't a purchase or a sale. */
class StockMove(t: TableDef<StockMove>) : Entity(t) {
    var itemId by text()
    var date by text()
    var qty by number()
    var note by text()
}

class Asset(t: TableDef<Asset>) : Entity(t) {
    var category by text("vehicle")
    var name by text()
    var make by text()
    var model by text()
    var year by text()
    var serial by text()
    var plate by text()
    var location by text()
    var purchasedOn by optText()
    var priceCents by number()
    var valueCents by number()
    /** The customer it belongs to; empty when it's ours. */
    var partyId by optText()
    /** "mi", "km", "hr" or empty for things without a meter. */
    var meterUnit by text()
    var notes by text()
    var archived by flag()
}

object EventKind {
    const val FUEL = "fuel"
    const val SERVICE = "service"
    const val REPAIR = "repair"
    const val INSURANCE = "insurance"
    const val REGISTRATION = "registration"
    const val INSPECTION = "inspection"
    const val TAX = "tax"
    const val WARRANTY = "warranty"
    const val NOTE = "note"
    val ALL = listOf(FUEL, SERVICE, REPAIR, INSURANCE, REGISTRATION, INSPECTION, TAX, WARRANTY, NOTE)
}

/** Something that happened to an asset. Its cost, if any, is a [Txn]. */
class AssetEvent(t: TableDef<AssetEvent>) : Entity(t) {
    var assetId by text()
    var kind by text()
    var date by text()
    var description by text()
    /** Tenths of the asset's meterUnit. */
    var meter by optNumber()
    /** Fuel, thousandths of a [fuelUnit]. */
    var qty by number()
    /** "gal" or "L". */
    var fuelUnit by text("gal")
    var fullTank by flag(true)
    var costCents by number()
    var txnId by optText()
    var partyId by optText()
    /** Insurance, registration, inspection, tax, warranty: when it runs out or is due again. */
    var expiresOn by optText()
    var planId by optText()
}

/** "Oil change every 5,000 miles or 6 months". */
class ServicePlan(t: TableDef<ServicePlan>) : Entity(t) {
    var assetId by text()
    var name by text()
    /** Tenths, like [AssetEvent.meter]. */
    var everyMeter by number()
    var everyMonths by number()
    var lastOn by optText()
    var lastMeter by optNumber()
}

/** A picture, video or PDF belonging to another row. The file itself is stored apart from the databases. */
class Attachment(t: TableDef<Attachment>) : Entity(t) {
    var ownerTable by text()
    var ownerId by text()
    var name by text()
    var mime by text()
    var size by number()
    var sha256 by text()
    var date by text()
    var projectId by optText()
}

/** A receipt, invoice or check that was read and waits for a person to approve it. */
class Receipt(t: TableDef<Receipt>) : Entity(t) {
    var status by text("review")
    var source by text()
    var vendorName by text()
    var partyId by optText()
    var date by optText()
    var totalCents by number()
    var taxCents by number()
    var categoryId by optText()
    var accountId by optText()
    var projectId by optText()
    var workOrderId by optText()
    var taskId by optText()
    var assetId by optText()
    var memo by text()
    /** The lines found on it, as JSON ([com.bookwatch.shared.domain.ReceiptLine]). */
    var lines by text("[]")
    var rawText by text()
    var fileHash by text()
    /** Who handed it in. */
    var memberId by optText()
    var txnId by optText()
    /** "expense" (we paid), "income" (we got it) or empty when that couldn't be told and a person has to say. */
    var direction by text(TxnType.EXPENSE)
    /** "receipt", "invoice" or "check". */
    var kind by text("receipt")
    var checkNumber by text()
    var theirNumber by text()
    var poNumber by text()
    /** The invoice or purchase invoice this pays. */
    var documentId by optText()
}

/** A person who can use this company, and what they may do ([com.bookwatch.shared.access.Access]). */
class Member(t: TableDef<Member>) : Entity(t) {
    var name by text()
    var userId by optText()
    var access by text()
    var active by flag(true)
    /** What this person is paid, for project costs. */
    var payCents by number()
}

/** Two devices changed the same thing. The later change was kept; this keeps the other one. */
class Conflict(t: TableDef<Conflict>) : Entity(t) {
    var tableName by text()
    var recordId by text()
    var columnName by text()
    var kept by optText()
    var lost by optText()
    var memberId by optText()
    var resolved by flag()
}

object Tables {
    val company = TableDef("company", ::Company)
    val party = TableDef("party", ::Party)
    val rate = TableDef("rate", ::Rate)
    val taxRate = TableDef("tax_rate", ::TaxRate)
    val project = TableDef("project", ::Project)
    val document = TableDef("document", ::Document)
    val task = TableDef("task", ::Task)
    val line = TableDef("line", ::Line)
    val timeEntry = TableDef("time_entry", ::TimeEntry)
    val timePause = TableDef("time_pause", ::TimePause)
    val moneyAccount = TableDef("money_account", ::MoneyAccount)
    val category = TableDef("category", ::Category)
    val txn = TableDef("txn", ::Txn)
    val credit = TableDef("credit", ::Credit)
    val txnSplit = TableDef("txn_split", ::TxnSplit)
    val item = TableDef("item", ::Item)
    val itemVendor = TableDef("item_vendor", ::ItemVendor)
    val stockMove = TableDef("stock_move", ::StockMove)
    val asset = TableDef("asset", ::Asset)
    val assetEvent = TableDef("asset_event", ::AssetEvent)
    val servicePlan = TableDef("service_plan", ::ServicePlan)
    val attachment = TableDef("attachment", ::Attachment)
    val receipt = TableDef("receipt", ::Receipt)
    val member = TableDef("member", ::Member)
    val conflict = TableDef("conflict", ::Conflict)

    /** Parents before the rows that point at them: this is the order changes are sent in, and the server checks each against its parent. */
    val all: List<TableDef<*>> = listOf(
        company, member, rate, taxRate, category, moneyAccount, party, project, item, itemVendor, stockMove, asset,
        document, task, line, timeEntry, timePause, txn, credit, txnSplit, servicePlan, assetEvent, receipt, attachment, conflict,
    )
    private val byName = all.associateBy { it.name }
    fun byName(name: String): TableDef<*>? = byName[name]

    /** Columns looked up often enough to need an index. */
    val indexed: Map<String, List<String>> = mapOf(
        "task" to listOf("document_id"),
        "line" to listOf("document_id", "source_line_id", "asset_id"),
        "time_entry" to listOf("start_at", "work_order_id", "invoice_id"),
        "time_pause" to listOf("entry_id"),
        "document" to listOf("type", "party_id", "project_id", "asset_id"),
        "txn" to listOf("date", "document_id"),
        "credit" to listOf("from_document_id", "to_document_id"),
        "txn_split" to listOf("txn_id"),
        "item_vendor" to listOf("item_id"),
        "stock_move" to listOf("item_id"),
        "asset_event" to listOf("asset_id"),
        "attachment" to listOf("owner_id"),
    )
}
