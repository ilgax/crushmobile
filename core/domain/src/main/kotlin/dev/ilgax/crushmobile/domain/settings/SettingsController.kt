package dev.ilgax.crushmobile.domain.settings

import dev.ilgax.crushmobile.api.ConfigPath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.IOException

/** Where a change is saved (D40). [wire] is `config.Scope` as the server takes it. */
public enum class ConfigScope(public val wire: Int, public val label: String, public val badge: String, public val hint: String) {
    Global(0, "Global", "Global", "Saved in Crush's global config; applies to every project."),
    Project(1, "This project", "Project", "Saved in .crush/crush.json of this folder; applies only here."),
}

/** What the controller needs from a workspace: its merged config and the two write calls. */
public interface ConfigBackend {
    /** The merged config (`GET config`); null until fetched. */
    public val config: StateFlow<JsonElement?>
    public suspend fun set(scope: ConfigScope, key: String, value: JsonElement)
    public suspend fun remove(scope: ConfigScope, key: String)

    /** Fetches the config again. */
    public suspend fun refresh()
}

/**
 * Reads and writes Crush config for the settings screens (D39-D41): validates against the schema
 * before sending, writes at the chosen [scope], refetches, and keeps Crush's error text for the UI.
 */
public class SettingsController(private val backend: ConfigBackend, private val files: ConfigFileSource? = null) {
    private val _scope = MutableStateFlow(ConfigScope.Global)
    public val scope: StateFlow<ConfigScope> = _scope.asStateFlow()
    public fun setScope(s: ConfigScope) { _scope.value = s }

    private val _error = MutableStateFlow<String?>(null)

    /** The last write error (validation or Crush's own message); cleared by the next successful write. */
    public val error: StateFlow<String?> = _error.asStateFlow()
    public fun clearError() { _error.value = null }

    public val config: StateFlow<JsonElement?> get() = backend.config

    private val _scopeConfigs = MutableStateFlow<Map<ConfigScope, JsonObject>>(emptyMap())

    /** What each scope's own file holds (D43); empty until [reloadScopes] has succeeded. */
    public val scopeConfigs: StateFlow<Map<ConfigScope, JsonObject>> = _scopeConfigs.asStateFlow()

    /** False when the global file was located through the login shell, not the running server. */
    public val globalVerified: Boolean get() = files?.globalVerified ?: true

    /** Reads both scope files again (after a write, and when a screen opens). Failures leave the last copy. */
    public suspend fun reloadScopes() {
        val f = files ?: return
        try {
            _scopeConfigs.value = ConfigScope.entries.associateWith { f.read(it) }
        } catch (e: IOException) {
            // origins stay as they were; the merged config is still right
        }
    }

    /** The value at [template] in [scope]'s own file only; null when that file does not set it. */
    public fun scopeValue(scope: ConfigScope, template: String, vararg keys: String): JsonElement? =
        valueAt(_scopeConfigs.value[scope], template, keys.toList())

    /** Which file sets [template]: Project wins over Global; null when neither does (the default applies) or the files are unknown. */
    public fun origin(template: String, vararg keys: String): ConfigScope? =
        listOf(ConfigScope.Project, ConfigScope.Global).firstOrNull { scopeValue(it, template, *keys) != null }

    /** The value shown for the selected scope: its own file's, else the merged one. */
    public fun ownValue(template: String, vararg keys: String): JsonElement? =
        if (_scopeConfigs.value.isEmpty()) value(template, *keys) else scopeValue(_scope.value, template, *keys)

    /** The merged value at [template] with `*` bound to [keys]; null when unset. */
    public fun value(template: String, vararg keys: String): JsonElement? =
        valueAt(backend.config.value, template, keys.toList())

    /** Settings paths that need a restart which changed since the last [consumeRestarts] (for the "Restart" prompts). */
    private val pending = MutableStateFlow<Set<Restart>>(emptySet())
    public val pendingRestarts: StateFlow<Set<Restart>> = pending.asStateFlow()
    public fun consumeRestarts(r: Restart) { pending.value = pending.value - r }

    /** Validates then writes. Returns true on success; on failure [error] says why. */
    public suspend fun set(template: String, keys: List<String>, value: JsonElement, restart: Restart = Restart.None): Boolean {
        validate(template, value)?.let { _error.value = it; return false }
        return write(restart) { backend.set(_scope.value, ConfigPath.bind(template, *keys.toTypedArray()), value) }
    }

    /** Writes at an explicit already-escaped [key] (array elements, whole sub-objects). */
    public suspend fun setRaw(key: String, value: JsonElement, restart: Restart = Restart.None): Boolean =
        write(restart) { backend.set(_scope.value, key, value) }

    /** Removes the key so Crush falls back to its default (or the other scope). */
    public suspend fun remove(template: String, keys: List<String>, restart: Restart = Restart.None): Boolean =
        removeRaw(ConfigPath.bind(template, *keys.toTypedArray()), restart)

    public suspend fun removeRaw(key: String, restart: Restart = Restart.None): Boolean =
        write(restart) { backend.remove(_scope.value, key) }

    /** Runs another write call (preferred model, provider key, ...), then refetches; errors go to [error] like any write. */
    public suspend fun perform(restart: Restart = Restart.None, block: suspend () -> Unit): Boolean = write(restart, block)

    private suspend fun write(restart: Restart, block: suspend () -> Unit): Boolean = try {
        block()
        backend.refresh()
        reloadScopes()
        _error.value = null
        if (restart != Restart.None && restart != Restart.TuiOnly) pending.value = pending.value + restart
        true
    } catch (e: IOException) {
        _error.value = e.message ?: "Crush rejected the change"
        false
    }

    public companion object {
        /** Type, enum and range checks from the schema; null when [value] is acceptable. */
        public fun validate(template: String, value: JsonElement): String? {
            val f = ConfigSchema.field(template) ?: return null
            val p = value as? JsonPrimitive
            return when (f.type) {
                FieldType.Boolean -> if (p?.booleanOrNull == null || p.isString) "Must be on or off" else null
                FieldType.Integer -> {
                    val n = p?.takeIf { !it.isString }?.longOrNull ?: return "Must be a whole number"
                    range(f, n.toDouble())
                }
                FieldType.Number -> {
                    val n = p?.takeIf { !it.isString }?.doubleOrNull ?: return "Must be a number"
                    range(f, n)
                }
                FieldType.String -> when {
                    p == null || !p.isString -> "Must be text"
                    f.enum.isNotEmpty() && p.content !in f.enum -> "Must be one of: " + f.enum.joinToString(", ")
                    else -> null
                }
                FieldType.StringList -> if (value is JsonArray && value.all { (it as? JsonPrimitive)?.isString == true }) null else "Must be a list of text values"
                FieldType.StringMap -> if (value is JsonObject && value.values.all { (it as? JsonPrimitive)?.isString == true }) null else "Must be key/value pairs of text"
                FieldType.Json -> null
            }
        }

        private fun range(f: SchemaField, n: Double): String? = when {
            f.min != null && n < f.min -> "Must be at least ${fmt(f.min)}"
            f.max != null && n > f.max -> "Must be at most ${fmt(f.max)}"
            else -> null
        }

        private fun fmt(d: Double) = if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString()

        public fun valueAt(root: JsonElement?, template: String, keys: List<String>): JsonElement? {
            var cur = root
            var k = 0
            for (seg in template.split('.')) {
                val o = cur as? JsonObject ?: return null
                cur = o[if (seg == "*") keys.getOrNull(k++) ?: return null else seg]
            }
            return cur?.takeIf { it !is JsonNull }
        }
    }
}
