package dev.ilgax.crushmobile.feature.crushsettings

import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import dev.ilgax.crushmobile.ui.components.StatusChip
import dev.ilgax.crushmobile.ui.components.rememberHaptics
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.domain.settings.ConfigScope
import dev.ilgax.crushmobile.domain.settings.Control
import dev.ilgax.crushmobile.domain.settings.FieldType
import dev.ilgax.crushmobile.domain.settings.Setting
import dev.ilgax.crushmobile.domain.settings.SettingsController
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** What a row needs to read and write one setting: the value source and the two write actions. */
class RowActions(
    /** The merged value Crush uses. */
    val value: JsonElement?,
    val write: (JsonElement) -> Unit,
    val reset: (() -> Unit)?,
    /** What the selected scope's own file holds (D43); lists and maps are edited and written from this, never from [value]. */
    val own: JsonElement? = value,
    /** Which file the value comes from; null when unset or unknown. */
    val origin: ConfigScope? = null,
)

/** Draft text of a number field to a JSON number (integers stay integers), or null if it is not one. */
internal fun parseNumber(text: String, integer: Boolean): JsonElement? {
    val t = text.trim()
    return if (integer) t.toLongOrNull()?.let { JsonPrimitive(it) } else t.toDoubleOrNull()?.let { JsonPrimitive(it) }
}

private val prettyJson = Json { prettyPrint = true }

/**
 * One setting as a Material row: label, schema description as supporting text, the control the
 * schema type and [Setting.control] call for, and Reset (removes the key at the chosen scope).
 */
@Composable
fun SettingRow(setting: Setting, actions: RowActions, modifier: Modifier = Modifier, label: String = setting.label, card: Boolean = true) {
    val f = setting.schema
    val current = actions.value
    val shell = if (card) Modifier.clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer) else Modifier
    Column(modifier.fillMaxWidth().then(shell).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            setting.control == Control.Managed -> ReadOnlyValue(label, current, f.description)
            setting.control == Control.Theme -> ThemeRow(label, f.description, current, f.default, actions)
            f.type == FieldType.Boolean -> BooleanRow(label, f.description, setting.control == Control.Inverted, current, f.default, actions)
            f.type == FieldType.String && f.enum.isNotEmpty() -> ChoiceRow(label, f.description, f.enum, current, f.default, actions)
            f.type == FieldType.Integer || f.type == FieldType.Number ->
                TextValueRow(label, f.description, current, f.default, actions, number = f.type)
            f.type == FieldType.String ->
                TextValueRow(label, f.description, current, f.default, actions, secret = setting.control == Control.Secret, multiline = setting.control == Control.Multiline)
            f.type == FieldType.StringList -> ListRow(label, f.description, current, actions, f.default)
            f.type == FieldType.StringMap -> MapRow(label, f.description, current, actions)
            else -> JsonRow(label, f.description, current, actions)
        }
    }
}

@Composable
private fun Caption(text: String) {
    if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun OriginBadge(origin: ConfigScope?) {
    if (origin == null) return
    StatusChip(
        origin.badge, if (origin == ConfigScope.Global) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
        Modifier.padding(horizontal = 4.dp),
    )
}

@Composable
private fun Header(label: String, help: String, actions: RowActions) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        OriginBadge(actions.origin)
        actions.reset?.let { r -> if (actions.own != null) IconButton(r, Modifier.padding(0.dp)) { Icon(Icons.Filled.Refresh, "Reset $label to its default") } }
    }
    Caption(help)
}

@Composable
private fun ReadOnlyValue(label: String, v: JsonElement?, help: String) {
    Text(label, style = MaterialTheme.typography.titleSmall)
    Text(
        if (v == null) "Not set" else "Set (hidden)",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Caption(help)
}

@Composable
private fun BooleanRow(label: String, help: String, inverted: Boolean, v: JsonElement?, default: String?, actions: RowActions) {
    val raw = (v as? JsonPrimitive)?.booleanOrNull ?: default?.toBooleanStrictOrNull() ?: false
    val shown = if (inverted) !raw else raw
    val haptics = rememberHaptics()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall)
                OriginBadge(actions.origin)
            }
            Caption(help)
        }
        actions.reset?.let { r -> if (actions.own != null) IconButton(r) { Icon(Icons.Filled.Refresh, "Reset $label to its default") } }
        Switch(shown, { on -> haptics.tap(); actions.write(JsonPrimitive(if (inverted) !on else on)) })
    }
}

@Composable
private fun ChoiceRow(label: String, help: String, choices: List<String>, v: JsonElement?, default: String?, actions: RowActions) {
    var open by remember { mutableStateOf(false) }
    val cur = (v as? JsonPrimitive)?.contentOrNull
    val dflt = default?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }?.let { (it as? JsonPrimitive)?.contentOrNull }
    Header(label, help, actions)
    Row {
        OutlinedButton({ open = true }, shape = RoundedCornerShape(14.dp)) { Text((cur ?: dflt?.let { "$it (default)" } ?: "Not set")) }
        DropdownMenu(open, { open = false }) {
            choices.forEach { c ->
                DropdownMenuItem({ Text(if (c == dflt) "$c (default)" else c) }, { open = false; actions.write(JsonPrimitive(c)) })
            }
        }
    }
}

@Composable
private fun TextValueRow(
    label: String, help: String, v: JsonElement?, default: String?, actions: RowActions,
    number: FieldType? = null, secret: Boolean = false, multiline: Boolean = false,
) {
    val stored = (v as? JsonPrimitive)?.contentOrNull.orEmpty()
    var text by remember(stored) { mutableStateOf(stored) }
    var show by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    val dflt = default?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }?.let { (it as? JsonPrimitive)?.contentOrNull }
    Header(label, help, actions)
    OutlinedTextField(
        text, { text = it; localError = null }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
        singleLine = !multiline, minLines = if (multiline) 3 else 1,
        placeholder = { Text(dflt?.let { "Default: $it" } ?: if (secret && v != null) "Set" else "Not set") },
        isError = localError != null, supportingText = localError?.let { { Text(it) } },
        visualTransformation = if (secret && !show) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (number != null) KeyboardType.Decimal else KeyboardType.Text),
        trailingIcon = if (secret) ({ TextButton({ show = !show }) { Text(if (show) "Hide" else "Show") } }) else null,
    )
    if (text != stored) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({
                if (number != null) {
                    val n = parseNumber(text, number == FieldType.Integer)
                    if (n == null) localError = if (number == FieldType.Integer) "Must be a whole number" else "Must be a number" else actions.write(n)
                } else actions.write(JsonPrimitive(text))
            }) { Text("Save") }
            TextButton({ text = stored; localError = null }) { Text("Cancel") }
        }
    }
}

@Composable
private fun ListRow(label: String, help: String, v: JsonElement?, actions: RowActions, default: String?) {
    // Only this scope's own entries are listed and written back (D43): the other scope's stay in its file.
    val items = (actions.own as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
    val others = (v as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty().filter { it !in items }
    var add by remember { mutableStateOf("") }
    Header(label, help, actions)
    if (others.isNotEmpty()) Caption("Also in effect from the other scope: " + others.joinToString())
    if (v == null && default != null) Caption("Default: " + (runCatching { Json.parseToJsonElement(default) as JsonArray }.getOrNull()?.joinToString { (it as JsonPrimitive).content } ?: default))
    items.forEachIndexed { i, s ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            IconButton({ actions.write(JsonArray((items.take(i) + items.drop(i + 1)).map(::JsonPrimitive))) }) { Icon(Icons.Filled.Close, "Remove $s") }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(add, { add = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Add") })
        IconButton({
            if (add.isNotBlank()) { actions.write(JsonArray((items + add.trim()).map(::JsonPrimitive))); add = "" }
        }) { Icon(Icons.Filled.Add, "Add to $label") }
    }
}

@Composable
private fun MapRow(label: String, help: String, v: JsonElement?, actions: RowActions) {
    val entries = (actions.own as? JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.contentOrNull.orEmpty() } ?: emptyMap()
    val others = (v as? JsonObject)?.keys.orEmpty().filter { it !in entries }
    var key by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    fun emit(m: Map<String, String>) = actions.write(JsonObject(m.mapValues { JsonPrimitive(it.value) }))
    Header(label, help, actions)
    if (others.isNotEmpty()) Caption("Also in effect from the other scope: " + others.joinToString())
    entries.forEach { (k, vv) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(k, Modifier.weight(0.4f), style = MaterialTheme.typography.bodyMedium)
            Text(vv, Modifier.weight(0.6f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton({ emit(entries - k) }) { Icon(Icons.Filled.Close, "Remove $k") }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(key, { key = it }, Modifier.weight(0.4f), singleLine = true, placeholder = { Text("Name") })
        OutlinedTextField(value, { value = it }, Modifier.weight(0.6f), singleLine = true, placeholder = { Text("Value") })
        IconButton({ if (key.isNotBlank()) { emit(entries + (key.trim() to value)); key = ""; value = "" } }) { Icon(Icons.Filled.Add, "Add to $label") }
    }
}

@Composable
private fun JsonRow(label: String, help: String, v: JsonElement?, actions: RowActions) {
    val stored = v?.let { prettyJson.encodeToString(JsonElement.serializer(), it) }.orEmpty()
    var text by remember(stored) { mutableStateOf(stored) }
    var err by remember { mutableStateOf<String?>(null) }
    Header(label, help, actions)
    OutlinedTextField(
        text, { text = it; err = null }, Modifier.fillMaxWidth(), minLines = 3,
        placeholder = { Text("JSON") }, isError = err != null, supportingText = err?.let { { Text(it) } },
    )
    if (text != stored) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({
                runCatching { Json.parseToJsonElement(text) }.fold({ actions.write(it) }, { err = "Not valid JSON: ${it.message}" })
            }) { Text("Save") }
            TextButton({ text = stored; err = null }) { Text("Cancel") }
        }
    }
}

/** The theme picker: each built-in theme with a swatch strip of its own palette, so the choice can be judged before saving. */
@Composable
private fun ThemeRow(label: String, help: String, v: JsonElement?, default: String?, actions: RowActions) {
    val dflt = default?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }?.let { (it as? JsonPrimitive)?.contentOrNull }
    val cur = (v as? JsonPrimitive)?.contentOrNull ?: dflt
    Header(label, help, actions)
    dev.ilgax.crushmobile.theme.CrushThemes.names.forEach { name ->
        val p = dev.ilgax.crushmobile.theme.ThemeResolver.resolve(name)
        Row(
            Modifier.fillMaxWidth().clickable { actions.write(JsonPrimitive(name)) }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            androidx.compose.material3.RadioButton(cur == name, { actions.write(JsonPrimitive(name)) })
            Row(
                Modifier.background(androidx.compose.ui.graphics.Color(p.bgBase), RoundedCornerShape(8.dp)).padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(p.primary, p.secondary, p.accent, p.success, p.error, p.fgBase).forEach {
                    Spacer(Modifier.size(14.dp).background(androidx.compose.ui.graphics.Color(it), CircleShape))
                }
            }
            Text(if (name == dflt) "$name (default)" else name, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (v != null && cur !in dev.ilgax.crushmobile.theme.CrushThemes.names) Caption("Custom theme: $cur")
}

/** Card colours and shape shared by the settings lists: the same rounded surfaceContainer as [dev.ilgax.crushmobile.ui.components.SettingsGroup]. */
@Composable
internal fun settingsCardColors() = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)

internal val SettingsCardShape: Shape = RoundedCornerShape(20.dp)
