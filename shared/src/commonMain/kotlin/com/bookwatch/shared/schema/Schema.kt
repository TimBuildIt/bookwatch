package com.bookwatch.shared.schema

import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty
import kotlin.uuid.Uuid

/** How a column is stored. Whole numbers are 64-bit; yes/no is 0 or 1. */
enum class ColType { Text, Number }

class Column(val name: String, val type: ColType, val nullable: Boolean, val default: Any?, /** A yes or no, stored as 1 or 0. */ val flag: Boolean = false) {
    override fun toString() = name
}

/**
 * One row of a table. The properties declared in a subclass *are* the table's columns: each delegate
 * registers its column with the [TableDef], and the phone's database, the server's database and the sync
 * format are all made from that list.
 */
abstract class Entity(val table: TableDef<*>) {
    val values: MutableMap<String, Any?> = HashMap()

    /** What the row was when it was read. Saving only writes what is different from this, see Store.save. Null for a new row. */
    internal var loaded: MutableMap<String, Any?>? = null

    var id: String
        get() = values["id"] as String
        set(v) { values["id"] = v }
    var companyId: String
        get() = values["company_id"] as String
        set(v) { values["company_id"] = v }
    val createdAt: Long get() = values["created_at"] as? Long ?: 0
    val updatedAt: Long get() = values["updated_at"] as? Long ?: 0
    val deletedAt: Long? get() = values["deleted_at"] as? Long

    protected fun text(default: String = "") = ColumnDelegate(ColType.Text, false, default, { it as String }, { it })
    protected fun optText() = ColumnDelegate(ColType.Text, true, null, { it as String? }, { it?.takeIf { s -> s.isNotEmpty() } })
    protected fun number(default: Long = 0) = ColumnDelegate(ColType.Number, false, default, { it as Long }, { it })
    protected fun optNumber() = ColumnDelegate(ColType.Number, true, null, { it as Long? }, { it })
    protected fun flag(default: Boolean = false) =
        ColumnDelegate(ColType.Number, false, if (default) 1L else 0L, { it as Long != 0L }, { if (it) 1L else 0L }, isFlag = true)

    override fun equals(other: Any?) = other is Entity && other.table === table && other.values == values
    override fun hashCode() = values["id"].hashCode()
    override fun toString() = "${table.name}$values"
}

class ColumnDelegate<T>(
    private val type: ColType,
    private val nullable: Boolean,
    private val default: Any?,
    private val read: (Any?) -> T,
    private val write: (T) -> Any?,
    private val isFlag: Boolean = false,
) {
    operator fun provideDelegate(entity: Entity, property: KProperty<*>): ReadWriteProperty<Entity, T> {
        val name = snake(property.name)
        entity.table.register(Column(name, type, nullable, default, isFlag))
        return object : ReadWriteProperty<Entity, T> {
            override fun getValue(thisRef: Entity, property: KProperty<*>): T = read(thisRef.values[name] ?: default)
            override fun setValue(thisRef: Entity, property: KProperty<*>, value: T) { thisRef.values[name] = write(value) }
        }
    }
}

internal fun snake(name: String) = buildString {
    name.forEach { c -> if (c.isUpperCase()) { append('_'); append(c.lowercaseChar()) } else append(c) }
}

class TableDef<E : Entity>(val name: String, private val make: (TableDef<E>) -> E) {
    private val registered = LinkedHashMap<String, Column>()
    private var sealed = false

    /** The table's own columns, without the ones every table has ([SYSTEM]). */
    val columns: List<Column>

    init {
        make(this)
        sealed = true
        columns = registered.values.toList()
    }

    private val byName = (SYSTEM + columns).associateBy { it.name }
    fun column(name: String): Column? = byName[name]

    internal fun register(c: Column) { if (!sealed) registered[c.name] = c }

    /** A new row with an id made on this device, not saved yet. */
    fun new(companyId: String, id: String = newId(), fill: E.() -> Unit = {}): E = make(this).also {
        it.id = id
        it.companyId = companyId
        columns.forEach { c -> it.values[c.name] = c.default }
        it.fill()
    }

    fun of(values: Map<String, Any?>): E = make(this).also { it.values.putAll(values) }

    @Suppress("UNCHECKED_CAST")
    fun copy(e: Entity): E = of(e.values).also { it.loaded = e.loaded?.toMutableMap() }

    companion object {
        /** Columns every table has. Times are UTC milliseconds; a set deleted_at marks a deleted row. */
        val SYSTEM = listOf(
            Column("id", ColType.Text, false, ""),
            Column("company_id", ColType.Text, false, ""),
            Column("created_at", ColType.Number, false, 0L),
            Column("updated_at", ColType.Number, false, 0L),
            Column("deleted_at", ColType.Number, true, null),
        )
    }
}

fun newId(): String = Uuid.random().toString()

fun isUuid(text: String): Boolean =
    text.length == 36 && text.withIndex().all { (i, c) -> if (i == 8 || i == 13 || i == 18 || i == 23) c == '-' else c in '0'..'9' || c in 'a'..'f' }
