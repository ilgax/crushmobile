package dev.ilgax.crushmobile.di

import android.content.Context
import android.net.ConnectivityManager
import dev.ilgax.crushmobile.api.NetworkMonitor
import dev.ilgax.crushmobile.data.FileDraftStore
import dev.ilgax.crushmobile.data.FileOutboxStore
import dev.ilgax.crushmobile.data.FileSeenStore
import dev.ilgax.crushmobile.data.FileSnapshotStore
import dev.ilgax.crushmobile.domain.session.SeenStore
import dev.ilgax.crushmobile.domain.offline.DraftStore
import dev.ilgax.crushmobile.domain.offline.OutboxStore
import dev.ilgax.crushmobile.domain.offline.SnapshotStore
import dev.ilgax.crushmobile.session.AndroidNetworkMonitor
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import dagger.Binds
import dev.ilgax.crushmobile.domain.chat.BusyPromptMode
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.ilgax.crushmobile.data.AndroidKeystoreKeys
import dev.ilgax.crushmobile.data.DataStoreAppearanceSettings
import dev.ilgax.crushmobile.data.DataStorePromptSettings
import dev.ilgax.crushmobile.data.DataStoreFolderSettings
import dev.ilgax.crushmobile.data.DataStoreProfileRepository
import dev.ilgax.crushmobile.data.DataStoreTerminalSettings
import dev.ilgax.crushmobile.domain.profile.TerminalSettings
import dev.ilgax.crushmobile.domain.terminal.TerminalScreenFactory
import dev.ilgax.crushmobile.feature.terminal.TermuxScreenFactory
import dev.ilgax.crushmobile.data.EncryptedSecretStore
import dev.ilgax.crushmobile.data.KeystoreAppKey
import dev.ilgax.crushmobile.domain.connection.ConnectionDeps
import dev.ilgax.crushmobile.domain.connection.UserPrompter
import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.domain.profile.AppearanceSettings
import dev.ilgax.crushmobile.domain.profile.PromptSettings
import dev.ilgax.crushmobile.domain.profile.FolderSettings
import dev.ilgax.crushmobile.domain.profile.ProfileRepository
import dev.ilgax.crushmobile.domain.profile.SecretStore
import dev.ilgax.crushmobile.domain.termux.SetupStamp
import dev.ilgax.crushmobile.domain.termux.TermuxRunner
import dev.ilgax.crushmobile.domain.termux.TermuxSetupKeeper
import dev.ilgax.crushmobile.session.PromptBridge
import dev.ilgax.crushmobile.session.TermuxRunCommand
import dev.ilgax.crushmobile.transport.FileKnownHostsStore
import dev.ilgax.crushmobile.transport.KnownHostsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class AppScope

@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {
    @Binds abstract fun prompter(p: PromptBridge): UserPrompter
    @Binds abstract fun termuxRunner(r: TermuxRunCommand): TermuxRunner
}

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton @AppScope
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides @Singleton
    fun dataStore(@ApplicationContext ctx: Context, @AppScope scope: CoroutineScope): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "datastore/profiles.preferences_pb") }

    @Provides @Singleton
    fun profiles(store: DataStore<Preferences>): ProfileRepository = DataStoreProfileRepository(store)

    @Provides @Singleton
    fun folderSettings(store: DataStore<Preferences>): FolderSettings = DataStoreFolderSettings(store)

    @Provides @Singleton
    fun appearanceSettings(store: DataStore<Preferences>): AppearanceSettings = DataStoreAppearanceSettings(store)

    @Provides @Singleton
    fun promptSettings(store: DataStore<Preferences>): PromptSettings = DataStorePromptSettings(store)

    @Provides @Singleton
    fun terminalSettings(store: DataStore<Preferences>): TerminalSettings = DataStoreTerminalSettings(store)

    @Provides @Singleton
    fun terminalScreens(): TerminalScreenFactory = TermuxScreenFactory()

    @Provides @Singleton
    fun secrets(@ApplicationContext ctx: Context): SecretStore =
        EncryptedSecretStore(File(ctx.filesDir, "secrets"), AndroidKeystoreKeys.cipher())

    @Provides @Singleton
    fun appKey(): AppKey = KeystoreAppKey()

    @Provides @Singleton
    fun knownHosts(@ApplicationContext ctx: Context): KnownHostsStore = FileKnownHostsStore(File(ctx.filesDir, "known_hosts").toPath())

    @Provides @Singleton
    fun termuxSetupKeeper(@ApplicationContext ctx: Context, runner: TermuxRunner, appKey: AppKey, knownHosts: KnownHostsStore): TermuxSetupKeeper {
        val prefs = ctx.getSharedPreferences("termux_setup", Context.MODE_PRIVATE)
        val stamp = object : SetupStamp {
            override fun load(): String? = prefs.getString("applied", null)
            override fun save(key: String) { prefs.edit().putString("applied", key).apply() }
        }
        val code = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode
        return TermuxSetupKeeper(runner, appKey, knownHosts, stamp, code)
    }

    @Provides @Singleton
    fun networkMonitor(@ApplicationContext ctx: Context, @AppScope scope: CoroutineScope): NetworkMonitor =
        AndroidNetworkMonitor(ctx.getSystemService(ConnectivityManager::class.java), scope)

    @Provides @Singleton
    fun outboxStore(@ApplicationContext ctx: Context): OutboxStore = FileOutboxStore(File(ctx.filesDir, "outbox"))

    @Provides @Singleton
    fun draftStore(@ApplicationContext ctx: Context): DraftStore = FileDraftStore(File(ctx.filesDir, "drafts"), File(ctx.cacheDir, "drafts"))

    @Provides @Singleton
    fun snapshotStore(@ApplicationContext ctx: Context): SnapshotStore = FileSnapshotStore(File(ctx.filesDir, "snapshots"))

    @Provides @Singleton
    fun seenStore(@ApplicationContext ctx: Context): SeenStore = FileSeenStore(File(ctx.filesDir, "seen"))

    @Provides @Singleton
    fun connectionDeps(
        secrets: SecretStore, appKey: AppKey, knownHosts: KnownHostsStore, prompter: UserPrompter,
        network: NetworkMonitor, outbox: OutboxStore, drafts: DraftStore, snapshots: SnapshotStore, seen: SeenStore,
        prompts: PromptSettings, @AppScope scope: CoroutineScope,
        terminalSettings: TerminalSettings, terminalScreens: TerminalScreenFactory,
    ): ConnectionDeps {
        val busyMode = prompts.busyPromptMode.stateIn(scope, SharingStarted.Eagerly, BusyPromptMode.Steer)
        return ConnectionDeps(
            secrets, appKey, knownHosts, prompter, network = network, outbox = outbox, drafts = drafts, snapshots = snapshots, seen = seen,
            busyPromptMode = { busyMode.value },
            terminalSettings = terminalSettings, terminalScreens = terminalScreens,
        )
    }
}
