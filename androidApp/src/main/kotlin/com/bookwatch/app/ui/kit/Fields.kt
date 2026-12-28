package com.bookwatch.app.ui.kit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.bookwatch.app.ui.Fmt
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.money.formatDecimal
import com.bookwatch.shared.money.parseDecimal
import kotlinx.datetime.LocalDate
import kotlin.reflect.KMutableProperty0

fun Modifier.clickableRow(onClick: () -> Unit) = clickable(onClick = onClick)
val gap = Modifier.fillMaxWidth().padding(vertical = 4.dp)

/** Two or three fields next to each other. */
@Composable
fun Side(content: @Composable RowScope.() -> Unit) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically, content)

// The fields write straight into the record being edited; [Form.changes] redraws what depends on them.

@Composable
fun Form.Text(label: String, to: KMutableProperty0<String>, modifier: Modifier = gap, lines: Int = 1, type: KeyboardType = KeyboardType.Text, caps: KeyboardCapitalization = KeyboardCapitalization.Sentences, hint: String? = null) {
    changes
    val secret = type == KeyboardType.Password
    OutlinedTextField(
        to.get(), { to.set(it); touched() }, modifier, label = { Text(label, maxLines = 1) }, singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 8, supportingText = hint?.let { { Text(it) } },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(if (type == KeyboardType.Text) caps else KeyboardCapitalization.None, keyboardType = type, imeAction = if (lines == 1) ImeAction.Next else ImeAction.Default),
    )
}

/** Any number, kept as whole units of [digits] decimals: 2 for money, 4 for prices, 3 for quantities and percentages, 1 for miles. */
@Composable
fun Form.Number(label: String, digits: Int, get: () -> Long?, set: (Long?) -> Unit, modifier: Modifier = gap, min: Int = if (digits == 2 || digits == 4) 2 else 0, enabled: Boolean = true, zero: Boolean = false, minus: Boolean = false) {
    changes
    val value = get()
    fun show(v: Long?) = if (v == null || v == 0L && !zero) "" else formatDecimal(v, digits, min)
    var text by remember { mutableStateOf(show(value)) }
    // Something else changed the value (picking an item fills in its price): show that.
    val typed = if (text.isBlank()) null else parseDecimal(text, digits)
    if (text.isBlank() && (value ?: 0L) != 0L || typed != null && typed != value) text = show(value)
    val bad = text.isNotBlank() && (typed == null || typed < 0 && !minus)
    wrong[label] = bad
    DisposableEffect(Unit) { onDispose { wrong.remove(label) } }
    OutlinedTextField(
        text, { t -> text = t; if (t.isBlank()) set(null) else parseDecimal(t, digits)?.let { set(it) }; touched() }, modifier, enabled = enabled, isError = bad, label = { Text(label, maxLines = 1) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (digits == 0) KeyboardType.Number else KeyboardType.Decimal, imeAction = ImeAction.Next),
    )
}

@Composable
fun Form.Number(label: String, digits: Int, to: KMutableProperty0<Long>, modifier: Modifier = gap, minus: Boolean = false) = Number(label, digits, { to.get() }, { to.set(it ?: 0) }, modifier, minus = minus)
@Composable
fun Form.Money(label: String, to: KMutableProperty0<Long>, modifier: Modifier = gap, minus: Boolean = false) = Number(label, 2, to, modifier, minus)
@Composable
fun Form.Optional(label: String, digits: Int, to: KMutableProperty0<Long?>, modifier: Modifier = gap) = Number(label, digits, { to.get() }, { to.set(it) }, modifier)

@Composable
fun Form.Check(label: String, to: KMutableProperty0<Boolean>, modifier: Modifier = Modifier.fillMaxWidth()) {
    changes
    Row(modifier.clickable { to.set(!to.get()); touched() }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(to.get(), { to.set(it); touched() }); Text(label)
    }
}

/** A day, or none when [optional]: swipe or use the arrows to step, tap for a calendar. */
@Composable
fun Form.Day(label: String, to: KMutableProperty0<String?>, modifier: Modifier = gap, optional: Boolean = true) {
    changes
    val iso = to.get()?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }
    var pick by remember { mutableStateOf(false) }
    if (iso != null && !optional) DateBox(label, LocalDate.parse(iso), { to.set(it.toString()); touched() }, modifier)
    else {
        OutlinedTextField(
            iso?.let { Fmt.date(LocalDate.parse(it)) }.orEmpty(), {}, modifier.clickable { pick = true }, enabled = false, label = { Text(label, maxLines = 1) }, singleLine = true,
            trailingIcon = { if (iso == null) Icon(Icons.Filled.CalendarMonth, null) else IconButton({ to.set(null); touched() }) { Icon(Icons.Filled.Close, "No date") } },
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                disabledTextColor = MaterialTheme.colorScheme.onSurface, disabledBorderColor = MaterialTheme.colorScheme.outline, disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant, disabledTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        )
        if (pick) DatePickerDialogFor(LocalDate.parse(iso ?: todayIso()), { to.set(it.toString()); touched() }, { pick = false })
    }
}
@Composable
fun Form.On(label: String, to: KMutableProperty0<String>, modifier: Modifier = gap) = DateBox(label, LocalDate.parse(to.get().ifBlank { todayIso() }).also { if (to.get().isBlank()) to.set(it.toString()) }.also { changes }, { to.set(it.toString()); touched() }, modifier)

/** One of a short fixed list. */
@Composable
fun Form.Choice(label: String, options: List<Pair<String, String>>, to: KMutableProperty0<String>, modifier: Modifier = gap) {
    changes
    PickerField(label = label, selectedLabel = options.firstOrNull { it.first == to.get() }?.second ?: to.get(), options = options.map { PickerOption(it.first, it.second) }, selectedId = to.get(), onSelect = { if (it != null) { to.set(it); touched() } }, modifier = modifier)
}

/** Another record, or none. [was] names one that isn't offered any more; [onAdd] makes a new one from a typed name. */
@Composable
fun Form.Pick(label: String, options: List<PickerOption>, to: KMutableProperty0<String?>, modifier: Modifier = gap, none: String? = "None", was: String? = null, onAdd: ((String) -> Unit)? = null, onChange: (String?) -> Unit = {}) {
    changes
    PickerField(
        label = label, selectedLabel = to.get()?.let { id -> options.firstOrNull { it.id == id }?.label ?: was ?: "No longer listed" }, options = options, selectedId = to.get(),
        onSelect = { to.set(it); onChange(it); touched() }, modifier = modifier, noneLabel = none, onAdd = onAdd?.let { add -> { name -> add(name); touched() } },
    )
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier, error: Boolean = false) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
