package dev.ilgax.crushmobile.theme

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Picks the palette Crush itself would show (D26). Crush exposes no API for its theme, so
 * the app carries the resolved palettes of the built-in themes ([CrushThemes]) and reads
 * `options.tui.active_theme` from the workspace config.
 */
public object ThemeResolver {
    public const val DEFAULT_THEME: String = "charmtone-panther"

    /** Names Crush renamed; mirrors `deprecatedThemeNames` in internal/ui/styles/themes.go. */
    private val aliases = mapOf("charmtone" to DEFAULT_THEME)

    /** The default palette, used before any workspace is open. */
    public val default: CrushPalette get() = CrushThemes.CHARMTONE_PANTHER

    /** Resolves [name] (case-insensitive, aliases applied); unknown, user-defined or null falls back to [default]. */
    public fun resolve(name: String?): CrushPalette {
        val key = name?.trim()?.lowercase().orEmpty()
        return CrushThemes.byName[aliases[key] ?: key] ?: default
    }

    /** True when [name] is one of the built-in themes (or an alias of one). */
    public fun isBuiltin(name: String?): Boolean {
        val key = name?.trim()?.lowercase().orEmpty()
        return (aliases[key] ?: key) in CrushThemes.byName
    }

    /**
     * Reads the active theme name from a workspace config (`GET /v1/workspaces/{id}/config`, or the
     * `config` of the open-workspace response): `options.tui.active_theme`, then the legacy
     * `options.tui.theme` string. Null when neither is set.
     */
    public fun activeThemeName(config: JsonElement?): String? {
        val tui = (config as? JsonObject)?.get("options")?.asObjectOrNull()?.get("tui")?.asObjectOrNull() ?: return null
        (tui["active_theme"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        return (tui["theme"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    /** [activeThemeName] resolved to a palette. */
    public fun fromConfig(config: JsonElement?): CrushPalette = resolve(activeThemeName(config))

    private fun JsonElement.asObjectOrNull(): JsonObject? = runCatching { jsonObject }.getOrNull()
}
