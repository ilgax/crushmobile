package dev.ilgax.crushmobile.domain.settings

import dev.ilgax.crushmobile.api.CrushApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonElement

/** [ConfigBackend] over the REST API for one workspace. */
public class ApiConfigBackend(private val api: CrushApi, private val workspaceId: String) : ConfigBackend {
    private val _config = MutableStateFlow<JsonElement?>(null)
    override val config: StateFlow<JsonElement?> = _config.asStateFlow()

    override suspend fun set(scope: ConfigScope, key: String, value: JsonElement) = api.setConfigField(workspaceId, scope.wire, key, value)
    override suspend fun remove(scope: ConfigScope, key: String) = api.removeConfigField(workspaceId, scope.wire, key)
    override suspend fun refresh() { _config.value = api.getWorkspaceConfig(workspaceId) }
}
