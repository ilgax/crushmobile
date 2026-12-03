package dev.ilgax.crushmobile.api

import kotlinx.serialization.json.Json

/**
 * The one [Json] configuration used for every Crush payload.
 * - `ignoreUnknownKeys`: newer servers add fields.
 * - `explicitNulls = false`: Go `omitempty` fields are absent, not null.
 * - `coerceInputValues`: JSON null / unknown enum-ish values fall back to defaults.
 * - `encodeDefaults`: request bodies always carry every field (e.g. `false` flags).
 */
public val CrushJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
    encodeDefaults = true
}
