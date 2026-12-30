package com.bookwatch.shared.domain

import com.bookwatch.shared.money.formatDecimal
import com.bookwatch.shared.schema.Asset
import com.bookwatch.shared.schema.AssetEvent
import com.bookwatch.shared.schema.Document
import com.bookwatch.shared.schema.Line
import com.bookwatch.shared.schema.Tables
import com.bookwatch.shared.store.Store

/** Which one it is, for lists, pickers and prints: year, make and model, plate, VIN or serial number. */
fun Asset.about(name: Boolean = true, serial: Boolean = true): String =
    listOf(if (name) this.name else "", listOf(year, make, model).filter { it.isNotBlank() }.joinToString(" "), plate, if (serial && this.serial.isNotBlank()) (if (category == "vehicle" || category == "trailer") "VIN " else "Serial ") + this.serial else "").filter { it.isNotBlank() }.distinct().joinToString(" · ")

/** The small print of a line: its part number, purchase order, vehicle and meter. */
fun Line.about(asset: String?): String =
    listOfNotNull(partNumber.takeIf { it.isNotBlank() }?.let { "Part $it" }, poNumber.takeIf { it.isNotBlank() }?.let { "PO $it" }, asset, meter?.let { "${formatDecimal(it, 1, 0)} $meterUnit" }).joinToString(" · ")

/** What a document has to do with one vehicle: the lines for it, their sum before tax, and the meter reading in tenths of the vehicle's own unit. */
class VehicleWork(val document: Document, val lines: List<Line>, val cents: Long, val meter: Long?)

/** Work done on vehicles and other assets, ours or a customer's, found through the documents that name them. */
class Vehicles(private val store: Store) {

    /** Quotes, work orders, invoices and purchases for [asset], newest first. A document can be for it as a whole or by line. */
    fun work(asset: Asset): List<VehicleWork> {
        val mine = store.list(Tables.line, "asset_id = ?", listOf(asset.id)).map { it.documentId }.toSet()
        val whole = store.list(Tables.document, "asset_id = ?", listOf(asset.id))
        val others = (mine - whole.map { it.id }.toSet()).mapNotNull { store.get(Tables.document, it) }.filter { it.deletedAt == null }
        return (whole + others).map { d ->
            val lines = store.list(Tables.line, "document_id = ?", listOf(d.id), "position, created_at").filter { it.assetId == asset.id || it.assetId == null && d.assetId == asset.id }
            val readings = lines.filter { it.assetId == asset.id }.mapNotNull { l -> l.meter?.let { Units.distance(it, l.meterUnit, asset.meterUnit) } } +
                listOfNotNull(d.meter?.takeIf { d.assetId == asset.id }?.let { Units.distance(it, d.meterUnit, asset.meterUnit) })
            VehicleWork(d, lines, lines.sumOf { it.amountCents }, readings.maxOrNull())
        }.sortedWith(compareByDescending<VehicleWork> { it.document.date.orEmpty() }.thenByDescending { it.document.createdAt })
    }

    /** The highest reading known, from its log and from the documents about it. A cancelled document doesn't count, nor does a quote. */
    fun meter(asset: Asset, events: List<AssetEvent>, work: List<VehicleWork> = work(asset)): Long? =
        (events.mapNotNull { it.meter } + work.filter { it.document.status != "cancelled" && it.document.type != "quote" }.mapNotNull { it.meter }).maxOrNull()

    companion object {
        /** What the reading of [asset] is called on a form: "Miles", "Kilometers", "Hours"; empty for things without a meter. */
        fun reading(unit: String): String = when (unit) { "" -> ""; "hr" -> "Hours"; else -> Units.many(unit).replaceFirstChar(Char::uppercase) }
    }
}
