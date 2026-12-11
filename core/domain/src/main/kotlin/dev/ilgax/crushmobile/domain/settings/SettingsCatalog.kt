package dev.ilgax.crushmobile.domain.settings

/** The four configuration areas of D41. */
public enum class SettingsArea(public val title: String) {
    Models("Models & providers"),
    Permissions("Permissions"),
    McpSkills("MCP & skills"),
    Options("Options & LSP"),
}

/** What a change needs before it takes effect (D41: marked, with a restart offered where the API allows). */
public enum class Restart(public val note: String?) {
    None(null),
    Agent("Applies to the next agent start. Use Restart agent to apply it now."),
    Lsp("Applies when the language servers restart. Use Restart language servers."),
    Crush("Read when Crush itself starts. Restart Crush on its machine to apply it."),
    TuiOnly("Only changes Crush's terminal UI, not this app."),
}

/** How a setting is edited. [Auto] picks from the schema type: switch, choice, number, text, list, key/value or JSON. */
public enum class Control {
    Auto, Secret, Multiline, Path, Theme, ModelPicker, ProviderPicker,
    /** Written by a sign-in flow, never typed: shown read-only with its own actions. */
    Managed,
    /** A boolean setting stored negated (`disable_*`), shown as its positive: on means the stored value is false. */
    Inverted,
}

/** D42: what a screen shows up front ([Primary]) and what waits behind its "Show more" button ([More]). */
public enum class Tier { Primary, More }

/** One schema path ([path] uses `*` for a map key and `[]` for an array element) and how the screen presents it. */
public data class Setting(
    val path: String,
    val label: String,
    val control: Control = Control.Auto,
    val restart: Restart = Restart.Agent,
    val tier: Tier = Tier.More,
) {
    public fun primary(): Setting = copy(tier = Tier.Primary)

    public val schema: SchemaField get() = requireNotNull(ConfigSchema.field(path)) { "not in the config schema: $path" }
}

public data class SettingsGroup(val title: String, val settings: List<Setting>)

/**
 * A settings screen. [entity] says what `*` stands for in its paths (a provider id, MCP server
 * name, ...); it is null for screens whose paths are fixed.
 */
public data class SettingsScreenSpec(
    val id: String,
    val area: SettingsArea,
    val title: String,
    val summary: String,
    val groups: List<SettingsGroup>,
    val entity: String? = null,
) {
    public val settings: List<Setting> get() = groups.flatMap { it.settings }
}

/**
 * Which schema paths the app's screens cover (D39). The settings UI renders only from here, and
 * `SettingsCatalogTest` fails for a schema path that no screen lists, so a moved Crush pin shows
 * its new options as test failures.
 */
public object SettingsCatalog {
    private fun s(path: String, label: String, control: Control = Control.Auto, restart: Restart = Restart.Agent) =
        Setting(path, label, control, restart)

    private fun lsp(path: String, label: String, control: Control = Control.Auto) = s(path, label, control, Restart.Lsp)
    private fun tui(path: String, label: String, control: Control = Control.Auto) = s(path, label, control, Restart.TuiOnly)
    private fun boot(path: String, label: String, control: Control = Control.Auto) = s(path, label, control, Restart.Crush)

    // ---- Models & providers ----------------------------------------------

    public val selectedModels: SettingsScreenSpec = SettingsScreenSpec(
        "models", SettingsArea.Models, "Selected models", "The large (main) and small (titles, summaries) model.",
        entity = "model type (large or small)",
        groups = listOf(
            SettingsGroup("Model", listOf(
                s("models.*.provider", "Provider", Control.ProviderPicker).primary(),
                s("models.*.model", "Model", Control.ModelPicker).primary(),
                s("models.*.reasoning_effort", "Reasoning effort").primary(),
                s("models.*.think", "Think"),
            )),
            SettingsGroup("Sampling and limits", listOf(
                s("models.*.max_tokens", "Max tokens"),
                s("models.*.temperature", "Temperature"),
                s("models.*.top_p", "Top P"),
                s("models.*.top_k", "Top K"),
                s("models.*.frequency_penalty", "Frequency penalty"),
                s("models.*.presence_penalty", "Presence penalty"),
                s("models.*.provider_options", "Provider options"),
            )),
        ),
    )

    public val providerCatalog: SettingsScreenSpec = SettingsScreenSpec(
        "provider-catalog", SettingsArea.Models, "Provider catalog", "Which providers Crush offers and how it keeps them up to date.",
        groups = listOf(
            SettingsGroup("Catalog", listOf(
                s("options.disable_default_providers", "Ignore built-in providers"),
                s("options.disable_provider_auto_update", "Do not auto-update providers"),
            )),
        ),
    )

    public val provider: SettingsScreenSpec = SettingsScreenSpec(
        "provider", SettingsArea.Models, "Provider", "Connection, credentials and request options of one provider.",
        entity = "provider id",
        groups = listOf(
            SettingsGroup("Connection", listOf(
                s("providers.*.id", "Id", Control.Managed),
                s("providers.*.name", "Name"),
                s("providers.*.type", "API type"),
                s("providers.*.base_url", "Base URL"),
                s("providers.*.api_key", "API key", Control.Secret).primary(),
                s("providers.*.disable", "Disabled"),
                s("providers.*.discover_models", "Discover models"),
                s("providers.*.flat_rate", "Flat-rate plan"),
                s("providers.*.system_prompt_prefix", "System prompt prefix", Control.Multiline),
            )),
            SettingsGroup("Request customisation", listOf(
                s("providers.*.extra_headers", "Extra headers"),
                s("providers.*.session_affinity_header", "Session affinity header"),
                s("providers.*.extra_body", "Extra body fields"),
                s("providers.*.provider_options", "Provider options"),
                s("providers.*.aws_auth_refresh", "AWS auth refresh command"),
            )),
            SettingsGroup("Sign-in token (managed by sign-in)", listOf(
                s("providers.*.oauth.access_token", "Access token", Control.Managed),
                s("providers.*.oauth.refresh_token", "Refresh token", Control.Managed),
                s("providers.*.oauth.id_token", "ID token", Control.Managed),
                s("providers.*.oauth.account_id", "Account id", Control.Managed),
                s("providers.*.oauth.expires_in", "Expires in", Control.Managed),
                s("providers.*.oauth.expires_at", "Expires at", Control.Managed),
                s("providers.*.oauth.no_expiry", "Never expires", Control.Managed),
                s("providers.*.oauth.client.client_id", "OAuth client id", Control.Managed),
                s("providers.*.oauth.client.client_secret", "OAuth client secret", Control.Managed),
                s("providers.*.oauth.client.auth_url", "OAuth authorize URL", Control.Managed),
                s("providers.*.oauth.client.token_url", "OAuth token URL", Control.Managed),
                s("providers.*.oauth.client.auth_style", "OAuth auth style", Control.Managed),
            )),
        ),
    )

    public val providerAuth: SettingsScreenSpec = SettingsScreenSpec(
        "provider-auth", SettingsArea.Models, "Provider sign-in flow", "How a custom provider signs in with OAuth.",
        entity = "provider id",
        groups = listOf(
            SettingsGroup("Flow", listOf(
                s("providers.*.auth.kind", "Kind"),
                s("providers.*.auth.flow", "Flow"),
                s("providers.*.auth.issuer", "Issuer"),
                s("providers.*.auth.client_id", "Client id"),
                s("providers.*.auth.client_secret", "Client secret", Control.Secret),
                s("providers.*.auth.client_secret_basic", "Send client secret as Basic auth"),
                s("providers.*.auth.scopes", "Scopes"),
                s("providers.*.auth.refresh_scopes", "Refresh scopes"),
            )),
            SettingsGroup("Endpoints", listOf(
                s("providers.*.auth.authorize_url", "Authorize URL"),
                s("providers.*.auth.token_url", "Token URL"),
                s("providers.*.auth.device_auth_url", "Device authorization URL"),
                s("providers.*.auth.redirect_uri", "Redirect URI"),
                s("providers.*.auth.callback_port", "Callback port"),
                s("providers.*.auth.token_encoding", "Token encoding"),
                s("providers.*.auth.extra_params", "Extra parameters"),
                s("providers.*.auth.token_headers", "Token request headers"),
            )),
        ),
    )

    public val providerUsage: SettingsScreenSpec = SettingsScreenSpec(
        "provider-usage", SettingsArea.Models, "Usage, gateway and catalog", "Plan-usage lookups, request rewriting and model catalog sources of a provider.",
        entity = "provider id",
        groups = listOf(
            SettingsGroup("Usage lookup", listOf(
                s("providers.*.usage.url", "URL"),
                s("providers.*.usage.method", "Method"),
                s("providers.*.usage.body", "Body", Control.Multiline),
                s("providers.*.usage.title", "Title"),
                s("providers.*.usage.window", "Window"),
                s("providers.*.usage.groups", "Groups"),
                s("providers.*.usage.group_label", "Group label"),
                s("providers.*.usage.meters", "Meters"),
                s("providers.*.usage.model_groups", "Model groups"),
                s("providers.*.usage.label", "Label"),
                s("providers.*.usage.remaining", "Remaining"),
                s("providers.*.usage.reset", "Reset"),
                s("providers.*.usage.spent_percent", "Spent percent"),
            )),
            SettingsGroup("Gateway", listOf(
                s("providers.*.gateway.request", "Request program", Control.Multiline),
                s("providers.*.gateway.response", "Response program", Control.Multiline),
                s("providers.*.gateway.http1", "Force HTTP/1.1"),
            )),
            SettingsGroup("Model catalog source", listOf(
                s("providers.*.catalog.url", "URL"),
                s("providers.*.catalog.method", "Method"),
                s("providers.*.catalog.body", "Body", Control.Multiline),
                s("providers.*.catalog.program", "Program", Control.Multiline),
                s("providers.*.catalog.headers", "Headers"),
            )),
        ),
    )

    public val providerModels: SettingsScreenSpec = SettingsScreenSpec(
        "provider-models", SettingsArea.Models, "Provider models", "Models a custom provider offers; each entry is edited on its own.",
        entity = "provider id",
        groups = listOf(
            SettingsGroup("Model", listOf(
                s("providers.*.models.[].id", "Model id"),
                s("providers.*.models.[].name", "Name"),
                s("providers.*.models.[].type", "Type"),
                s("providers.*.models.[].context_window", "Context window"),
                s("providers.*.models.[].default_max_tokens", "Default max tokens"),
                s("providers.*.models.[].max_attachments", "Max attachments"),
                s("providers.*.models.[].capabilities.vision", "Vision"),
                s("providers.*.models.[].capabilities.audio", "Audio"),
            )),
            SettingsGroup("Pricing (per million tokens)", listOf(
                s("providers.*.models.[].pricing.input", "Input"),
                s("providers.*.models.[].pricing.output", "Output"),
                s("providers.*.models.[].pricing.cache_create", "Cache write"),
                s("providers.*.models.[].pricing.cache_hit", "Cache read"),
            )),
            SettingsGroup("Reasoning", listOf(
                s("providers.*.models.[].reasoning.thinking", "Thinking"),
                s("providers.*.models.[].reasoning.default_effort_level", "Default effort level"),
                s("providers.*.models.[].reasoning.effort_levels.[].value", "Effort level value"),
                s("providers.*.models.[].reasoning.effort_levels.[].display", "Effort level label"),
            )),
            SettingsGroup("Model defaults", listOf(
                s("providers.*.models.[].options.temperature", "Temperature"),
                s("providers.*.models.[].options.top_p", "Top P"),
                s("providers.*.models.[].options.top_k", "Top K"),
                s("providers.*.models.[].options.frequency_penalty", "Frequency penalty"),
                s("providers.*.models.[].options.presence_penalty", "Presence penalty"),
                s("providers.*.models.[].options.provider_options", "Provider options"),
            )),
        ),
    )

    // ---- Permissions -----------------------------------------------------

    public val permissions: SettingsScreenSpec = SettingsScreenSpec(
        "permissions", SettingsArea.Permissions, "Permissions", "What Crush may run without asking.",
        groups = listOf(
            SettingsGroup("Mode", listOf(s("options.default_mode", "Default permission mode").primary())),
            SettingsGroup("Tools and commands", listOf(
                s("permissions.allowed_tools", "Allowed tools").primary(),
                s("permissions.allowed_commands", "Allowed commands").primary(),
                s("permissions.safe_commands", "Safe commands"),
                s("permissions.blocked_commands", "Blocked commands").primary(),
            )),
        ),
    )

    public val toolOptions: SettingsScreenSpec = SettingsScreenSpec(
        "tools", SettingsArea.Permissions, "Tool options", "Limits of the built-in ls, grep and glob tools.",
        groups = listOf(
            SettingsGroup("ls", listOf(s("tools.ls.max_depth", "Max depth"), s("tools.ls.max_items", "Max items"))),
            SettingsGroup("grep", listOf(s("tools.grep.timeout", "Timeout (seconds)"))),
            SettingsGroup("glob", listOf(s("tools.glob.timeout", "Timeout (seconds)"))),
            SettingsGroup("Disabled tools", listOf(s("options.disabled_tools", "Disabled built-in tools"))),
        ),
    )

    // ---- MCP & skills ----------------------------------------------------

    public val mcpServer: SettingsScreenSpec = SettingsScreenSpec(
        "mcp-server", SettingsArea.McpSkills, "MCP server", "One Model Context Protocol server.",
        entity = "MCP server name",
        groups = listOf(
            SettingsGroup("Connection", listOf(
                s("mcp.*.type", "Transport"),
                s("mcp.*.command", "Command"),
                s("mcp.*.args", "Arguments"),
                s("mcp.*.env", "Environment"),
                s("mcp.*.url", "URL"),
                s("mcp.*.headers", "Headers"),
                s("mcp.*.timeout", "Timeout (seconds)"),
                s("mcp.*.sessionless", "Sessionless"),
                s("mcp.*.disabled", "Disabled"),
            )),
            SettingsGroup("Tools", listOf(
                s("mcp.*.enabled_tools", "Only these tools"),
                s("mcp.*.disabled_tools", "Disabled tools"),
            )),
            SettingsGroup("OAuth", listOf(
                s("mcp.*.oauth", "Sign in with OAuth"),
                s("mcp.*.oauth_client_id", "OAuth client id"),
                s("mcp.*.oauth_client_secret", "OAuth client secret", Control.Secret),
                s("mcp.*.oauth_callback_port", "OAuth callback port"),
            )),
            SettingsGroup("Channel", listOf(
                s("mcp.*.channel_enabled", "Use as a channel"),
                s("mcp.*.channel_reply.message_param", "Reply message parameter"),
                s("mcp.*.channel_reply.suppress_tools", "Tools to suppress while replying"),
                s("mcp.*.channel_reply.user.tool", "Direct reply: tool"),
                s("mcp.*.channel_reply.user.target_param", "Direct reply: target parameter"),
                s("mcp.*.channel_reply.user.target_meta", "Direct reply: target metadata key"),
                s("mcp.*.channel_reply.group.tool", "Group reply: tool"),
                s("mcp.*.channel_reply.group.target_param", "Group reply: target parameter"),
                s("mcp.*.channel_reply.group.target_meta", "Group reply: target metadata key"),
            )),
        ),
    )

    public val skills: SettingsScreenSpec = SettingsScreenSpec(
        "skills", SettingsArea.McpSkills, "Skills", "Where Crush looks for skills and which ones are off.",
        groups = listOf(
            SettingsGroup("Locations", listOf(
                s("options.skills_paths", "Project skill folders", Control.Path),
                s("options.global_skills_paths", "Global skill folders", Control.Path),
            )),
            SettingsGroup("Enabled", listOf(s("options.disabled_skills", "Disabled skills"))),
        ),
    )

    // ---- Options & LSP ---------------------------------------------------

    public val general: SettingsScreenSpec = SettingsScreenSpec(
        "general", SettingsArea.Options, "General", "Behaviour of the agent and Crush itself.",
        groups = listOf(
            SettingsGroup("Agent", listOf(
                s("options.request_timeout", "Request timeout (seconds)"),
                s("options.max_background_jobs", "Max background jobs"),
                s("options.disable_auto_summarize", "Auto-summarize", Control.Inverted).primary(),
                s("options.auto_summarize_threshold", "Auto-summarize threshold (%)"),
                s("options.compaction.prune_tool_results", "Prune old tool results"),
                s("options.compaction.tail_tokens", "Recent tokens kept"),
                s("options.compaction.observe_memory", "Session memory"),
                s("options.save_plans", "Save plans"),
                s("options.disable_subagents", "Disable sub-agents"),
                s("options.initialize_as", "Initialize project as"),
                s("options.coreutils", "Core utilities"),
                s("options.cache_warming", "Warm the prompt cache"),
                s("options.cache_warming_interval", "Cache warming interval (seconds)"),
            )),
            SettingsGroup("Context", listOf(
                s("options.context_paths", "Project context files", Control.Path).primary(),
                s("options.global_context_paths", "Global context files", Control.Path).primary(),
                s("options.prompts", "Replacement prompts (name to file)"),
            )),
            SettingsGroup("Attribution", listOf(
                s("options.attribution.trailer_style", "Commit trailer").primary(),
                s("options.attribution.co_authored_by", "Co-authored-by (deprecated)").primary(),
                s("options.attribution.generated_with", "Add 'Generated with Crush'").primary(),
            )),
            SettingsGroup("Notifications and prompts", listOf(
                s("options.notifications", "Notifications", restart = Restart.Crush).primary(),
                s("options.progress", "Progress updates", restart = Restart.Crush),
                boot("options.pinentry_integrated", "Integrated pinentry"),
                boot("options.pinentry_cache_timeout", "Pinentry cache timeout (seconds)"),
            )),
            SettingsGroup("Storage and diagnostics", listOf(
                boot("options.data_directory", "Data directory", Control.Path),
                boot("options.debug", "Debug logging"),
                boot("options.disable_metrics", "Disable metrics"),
            )),
            SettingsGroup("Environment", listOf(s("env", "Environment variables", restart = Restart.Crush))),
        ),
    )

    public val experimental: SettingsScreenSpec = SettingsScreenSpec(
        "experimental", SettingsArea.Options, "Experimental", "Features that may change or go away.",
        groups = listOf(
            SettingsGroup("Client and server", listOf(
                boot("options.experimental.client_server", "Client/server mode"),
                boot("options.experimental.server_ready_timeout", "Server ready timeout (seconds)"),
                boot("options.experimental.server_idle_timeout", "Server idle timeout (seconds)"),
                boot("options.experimental.server_detach_grace", "Server detach grace (seconds)"),
            )),
        ),
    )

    public val terminalUi: SettingsScreenSpec = SettingsScreenSpec(
        "tui", SettingsArea.Options, "Terminal UI", "How Crush looks in the terminal. The app shows the theme in its own colours.",
        groups = listOf(
            SettingsGroup("Appearance", listOf(
                tui("options.tui.active_theme", "Theme", Control.Theme).primary(),
                tui("options.tui.compact_mode", "Compact mode"),
                tui("options.tui.diff_mode", "Diff layout"),
                tui("options.tui.transparent", "Transparent background"),
                tui("options.tui.nerd_fonts", "Nerd Font icons"),
                tui("options.tui.key_glyphs", "Key glyphs"),
                tui("options.tui.timestamps", "Timestamps"),
                tui("options.tui.exit_banner", "Exit banner"),
            )),
            SettingsGroup("Input and scrolling", listOf(
                tui("options.tui.mouse", "Mouse"),
                tui("options.tui.scrollbar", "Scrollbar"),
                tui("options.tui.scroll_speed", "Scroll speed"),
            )),
            SettingsGroup("File completion", listOf(
                tui("options.tui.completions.max_depth", "Max depth"),
                tui("options.tui.completions.max_items", "Max items"),
            )),
        ),
    )

    public val hooks: SettingsScreenSpec = SettingsScreenSpec(
        "hooks", SettingsArea.Options, "Hooks", "Shell commands that run on events such as PreToolUse.",
        entity = "hook event",
        groups = listOf(
            SettingsGroup("Hook", listOf(
                s("hooks.*.[].name", "Name"),
                s("hooks.*.[].matcher", "Tool name pattern"),
                s("hooks.*.[].command", "Command", Control.Multiline),
                s("hooks.*.[].timeout", "Timeout (seconds)"),
            )),
        ),
    )

    public val customTool: SettingsScreenSpec = SettingsScreenSpec(
        "custom-tool", SettingsArea.Options, "Custom tool", "A command Crush can call as a tool.",
        entity = "tool name",
        groups = listOf(
            SettingsGroup("Tool", listOf(
                s("custom_tools.*.title", "Title"),
                s("custom_tools.*.description", "Description", Control.Multiline),
                s("custom_tools.*.summary", "Summary"),
                s("custom_tools.*.command", "Command", Control.Multiline),
                s("custom_tools.*.timeout", "Timeout (seconds)"),
                s("custom_tools.*.env", "Environment"),
                s("custom_tools.*.disabled", "Disabled"),
                s("custom_tools.*.skip_permission", "Run without asking"),
            )),
            SettingsGroup("Parameters", listOf(
                s("custom_tools.*.params", "Parameters"),
                s("custom_tools.*.required", "Required parameters"),
                s("custom_tools.*.schema", "JSON schema"),
            )),
            SettingsGroup("Actions", listOf(
                s("custom_tools.*.actions.*.title", "Title"),
                s("custom_tools.*.actions.*.description", "Description", Control.Multiline),
                s("custom_tools.*.actions.*.summary", "Summary"),
                s("custom_tools.*.actions.*.command", "Command", Control.Multiline),
                s("custom_tools.*.actions.*.params", "Parameters"),
                s("custom_tools.*.actions.*.required", "Required parameters"),
                s("custom_tools.*.actions.*.skip_permission", "Run without asking"),
            )),
        ),
    )

    public val lspServer: SettingsScreenSpec = SettingsScreenSpec(
        "lsp-server", SettingsArea.Options, "Language server", "One language server.",
        entity = "language server name",
        groups = listOf(
            SettingsGroup("Server", listOf(
                lsp("lsp.*.command", "Command"),
                lsp("lsp.*.args", "Arguments"),
                lsp("lsp.*.env", "Environment"),
                lsp("lsp.*.timeout", "Timeout (seconds)"),
                lsp("lsp.*.disabled", "Disabled"),
            )),
            SettingsGroup("Files", listOf(
                lsp("lsp.*.filetypes", "File types"),
                lsp("lsp.*.root_markers", "Project root markers"),
            )),
            SettingsGroup("Server settings", listOf(
                lsp("lsp.*.init_options", "Initialization options"),
                lsp("lsp.*.options", "Options"),
            )),
        ),
    )

    public val lspGlobal: SettingsScreenSpec = SettingsScreenSpec(
        "lsp", SettingsArea.Options, "Language servers", "Automatic discovery and logging of language servers.",
        groups = listOf(
            SettingsGroup("Discovery", listOf(
                lsp("options.auto_lsp", "Find language servers automatically"),
                lsp("options.debug_lsp", "Language server debug logging"),
            )),
        ),
    )

    /** The settings each screen shows up front (D42); every other path sits behind its "Show more". */
    public fun primary(screen: SettingsScreenSpec): List<Setting> = screen.settings.filter { it.tier == Tier.Primary }

    /** `$schema` is the editor hint Crush writes at the top of its config file; it is not a setting. */
    public val implicit: Map<String, String> = mapOf("\$schema" to "Editor hint written into the config file by Crush")

    public val screens: List<SettingsScreenSpec> = listOf(
        selectedModels, providerCatalog, provider, providerAuth, providerUsage, providerModels,
        permissions, toolOptions,
        mcpServer, skills,
        general, experimental, terminalUi, hooks, customTool, lspServer, lspGlobal,
    )

    public fun screen(id: String): SettingsScreenSpec = screens.first { it.id == id }
    public fun inArea(area: SettingsArea): List<SettingsScreenSpec> = screens.filter { it.area == area }

    /** Every schema path some screen lists (plus [implicit]). */
    public val covered: Set<String> get() = screens.flatMap { sc -> sc.settings.map { it.path } }.toSet() + implicit.keys

    /** Screens whose label, description or path matches [query]; for the search across all settings. */
    public fun search(query: String): List<Pair<SettingsScreenSpec, Setting>> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return screens.flatMap { sc ->
            sc.settings.filter { st ->
                st.label.lowercase().contains(q) || st.path.lowercase().contains(q) || st.schema.description.lowercase().contains(q)
            }.map { sc to it }
        }
    }
}
