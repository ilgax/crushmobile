package dev.ilgax.crushmobile.feature.crushsettings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ilgax.crushmobile.api.ConfigPath
import dev.ilgax.crushmobile.domain.settings.Restart
import dev.ilgax.crushmobile.domain.settings.Setting
import dev.ilgax.crushmobile.domain.settings.SettingsController
import dev.ilgax.crushmobile.domain.settings.SettingsScreenSpec
import dev.ilgax.crushmobile.ui.components.GroupHeader
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A new map entry's name and, optionally, its first field (a command, a URL): what Crush needs to accept the entry. */
class NewEntity(val title: String, val firstField: String? = null, val firstLabel: String = "", val extra: Map<String, JsonElement> = emptyMap(),
    /** Builds the stored value from the first field when it is not an object (a hook event holds an array). */
    val build: ((String) -> JsonElement)? = null,
)

/**
 * The entries of a config map (providers, MCP servers, language servers, custom tools, hook events)
 * with a row to open each and an Add dialog. [mapPath] is the unescaped config key of the map.
 */
@Composable
fun EntityList(
    env: SettingsEnv, mapPath: String, spec: SettingsScreenSpec, add: NewEntity,
    subtitle: (String, JsonObject?) -> String = { _, _ -> "" },
) {
    val names = (env.controller.value(mapPath) as? JsonObject)?.keys?.toList().orEmpty()
    var adding by remember { mutableStateOf(false) }
    names.forEach { name ->
        val body = env.controller.value(mapPath)?.let { (it as? JsonObject)?.get(name) as? JsonObject }
        Card(colors = settingsCardColors(), shape = SettingsCardShape, modifier = Modifier.fillMaxWidth().clickable { env.navigate("entity/${spec.id}/$name") }) {
            Column(Modifier.padding(12.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall)
                subtitle(name, body).takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
    if (names.isEmpty()) Text("None", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedButton({ adding = true }) { Icon(Icons.Filled.Add, null); Text(add.title, Modifier.padding(start = 6.dp)) }
    if (adding) AddEntityDialog(add, onDismiss = { adding = false }) { name, first ->
        val body: JsonElement = add.build?.invoke(first.trim()) ?: JsonObject(buildMap {
            putAll(add.extra)
            if (add.firstField != null && first.isNotBlank()) put(add.firstField, JsonPrimitive(first.trim()))
        })
        env.scope.launch { if (env.controller.setRaw(ConfigPath.of(mapPath, name), body, Restart.Agent)) { adding = false; env.navigate("entity/${spec.id}/$name") } }
    }
}

@Composable
private fun AddEntityDialog(add: NewEntity, onDismiss: () -> Unit, onCreate: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var first by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(add.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") })
                if (add.firstField != null) OutlinedTextField(first, { first = it }, singleLine = true, label = { Text(add.firstLabel) })
            }
        },
        confirmButton = { TextButton({ onCreate(name.trim(), first) }, enabled = name.isNotBlank()) { Text("Add") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** Removes the entry at [mapPath]/[name] after confirmation and goes back. */
@Composable
fun RemoveEntityButton(env: SettingsEnv, mapPath: String, name: String, what: String, onGone: () -> Unit) {
    var ask by remember { mutableStateOf(false) }
    OutlinedButton({ ask = true }, Modifier.fillMaxWidth()) { Text("Remove $what") }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false }, title = { Text("Remove $name?") },
        text = { Text("Can't be undone.") },
        confirmButton = { TextButton({ ask = false; env.scope.launch { if (env.controller.removeRaw(ConfigPath.of(mapPath, name), Restart.Agent)) onGone() } }) { Text("Remove") } },
        dismissButton = { TextButton({ ask = false }) { Text("Cancel") } },
    )
}

// ---- elements of an array of objects (hook lists, a provider's models) ----

private fun JsonObject.getAt(path: List<String>): JsonElement? =
    path.fold(this as JsonElement?) { cur, seg -> (cur as? JsonObject)?.get(seg) }?.takeIf { it !is JsonNull }

private fun JsonObject.putAt(path: List<String>, v: JsonElement?): JsonObject {
    if (path.size == 1) return JsonObject(if (v == null) this - path[0] else this + (path[0] to v))
    val child = (this[path[0]] as? JsonObject) ?: JsonObject(emptyMap())
    val updated = child.putAt(path.drop(1), v)
    return JsonObject(if (updated.isEmpty()) this - path[0] else this + (path[0] to updated))
}

/**
 * Edits `[arrayTemplate]` (e.g. `hooks.*`, bound with [keys]) as a list of objects. Each element is
 * edited in a dialog from [settings] (paths under `<arrayTemplate>.[].`); the array is written back whole.
 */
@Composable
fun ObjectArrayEditor(
    env: SettingsEnv, arrayTemplate: String, keys: List<String>, settings: List<Setting>,
    title: (JsonObject) -> String, addLabel: String, newElement: () -> JsonObject, restart: Restart = Restart.Agent,
) {
    val prefix = "$arrayTemplate.[]."
    // The selected scope's own elements only (D43): the array is written whole, so the other scope's must not be copied in.
    val items = (env.controller.ownValue(arrayTemplate, *keys.toTypedArray()) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    val inEffect = (env.controller.value(arrayTemplate, *keys.toTypedArray()) as? JsonArray)?.size ?: 0
    val arrayKey = ConfigPath.bind(arrayTemplate, *keys.toTypedArray())
    var editing by remember { mutableStateOf<Int?>(null) }
    fun save(list: List<JsonObject>) = env.scope.launch { env.controller.setRaw(arrayKey, JsonArray(list), restart) }
    if (inEffect > items.size) Text("Also in effect from the other scope: ${inEffect - items.size}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    items.forEachIndexed { i, el ->
        Card(colors = settingsCardColors(), shape = SettingsCardShape, modifier = Modifier.fillMaxWidth().clickable { editing = i }) {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title(el).ifBlank { "(unnamed)" }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                IconButton({ save(items.take(i) + items.drop(i + 1)) }) { Icon(Icons.Filled.Close, "Remove") }
            }
        }
    }
    OutlinedButton({ save(items + newElement()); editing = items.size }) { Icon(Icons.Filled.Add, null); Text(addLabel, Modifier.padding(start = 6.dp)) }
    editing?.let { idx ->
        val start = items.getOrNull(idx) ?: return@let
        var draft by remember(idx) { mutableStateOf(start) }
        AlertDialog(
            onDismissRequest = { editing = null }, title = { Text(title(draft).ifBlank { addLabel }) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val scalar = settings.filter { it.path.startsWith(prefix) && !it.path.substring(prefix.length).contains("[]") }
                    scalar.forEach { st ->
                        val rel = st.path.removePrefix(prefix).split('.')
                        SettingRow(st, RowActions(draft.getAt(rel), { v -> draft = draft.putAt(rel, v) }, { draft = draft.putAt(rel, null) }))
                    }
                    settings.filter { it.path.startsWith(prefix) && it.path.substring(prefix.length).contains("[]") }
                        .groupBy { it.path.substring(prefix.length).substringBefore(".[]") }
                        .forEach { (arrRel, subs) ->
                            val arrPath = arrRel.split('.')
                            GroupHeader(arrRel.substringAfterLast('.').replace('_', ' ').replaceFirstChar { it.uppercase() })
                            val rows = (draft.getAt(arrPath) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
                            val subKeys = subs.map { it.path.substringAfterLast('.') to it }
                            rows.forEachIndexed { r, row ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    subKeys.forEach { (k, st) ->
                                        OutlinedTextField(
                                            (row[k] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                                            { t -> draft = draft.putAt(arrPath, JsonArray(rows.mapIndexed { j, x -> if (j == r) JsonObject(x + (k to JsonPrimitive(t))) else x })) },
                                            Modifier.weight(1f), singleLine = true, label = { Text(st.label) },
                                        )
                                    }
                                    IconButton({ draft = draft.putAt(arrPath, JsonArray(rows.filterIndexed { j, _ -> j != r })) }) { Icon(Icons.Filled.Close, "Remove") }
                                }
                            }
                            OutlinedButton({ draft = draft.putAt(arrPath, JsonArray(rows + JsonObject(subKeys.associate { it.first to JsonPrimitive("") }))) }) { Text("Add") }
                        }
                }
            },
            confirmButton = { TextButton({ save(items.mapIndexed { j, x -> if (j == idx) draft else x }); editing = null }) { Text("Save") } },
            dismissButton = { TextButton({ editing = null }) { Text("Cancel") } },
        )
    }
}
