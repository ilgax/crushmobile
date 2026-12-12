package dev.ilgax.crushmobile.domain.mention

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * Expected values recorded from the real code: Crush v1.0.0 `fsext.ListDirectory` (with go-git v5.19.3 and fastwalk), Go's
 * `filepath.Match` and `http.DetectContentType`, and sahilm/fuzzy v0.1.3 with the completions' tiers. The generator ran each
 * on the inputs in the files; the JSON files in src/test/resources/mention.
 */
object Golden {
    fun load(name: String): JsonElement =
        Json.parseToJsonElement(Golden::class.java.getResourceAsStream("/mention/$name.json")!!.readBytes().decodeToString())
}
