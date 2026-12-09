package dev.ilgax.crushmobile.domain.profile

import dev.ilgax.crushmobile.transport.SshIdentity
import kotlinx.coroutines.flow.Flow

/** Persistence of the saved servers (DataStore in the app). */
public interface ProfileRepository {
    public val profiles: Flow<List<ConnectionProfile>>
    public suspend fun get(id: String): ConnectionProfile?
    public suspend fun upsert(profile: ConnectionProfile)
    public suspend fun delete(id: String)
}

/** A private key the user imported, with the passphrase it needs (if any). */
public class StoredPrivateKey(public val privateKey: ByteArray, public val passphrase: ByteArray?)

/** Encrypted storage of secrets (Keystore AES-GCM in the app). All values are per profile. */
public interface SecretStore {
    public suspend fun saveImportedKey(profileId: String, key: StoredPrivateKey)
    public suspend fun loadImportedKey(profileId: String): StoredPrivateKey?
    public suspend fun deleteImportedKey(profileId: String)

    public suspend fun savePassword(profileId: String, password: CharArray)
    public suspend fun loadPassword(profileId: String): CharArray?
    public suspend fun forgetPassword(profileId: String)

    /** Profile ids that have a remembered password, for the settings screen. */
    public suspend fun profilesWithPassword(): Set<String>
}

/** The app's own SSH key (D29): Ed25519 (ECDSA P-256 on older devices) in the Android Keystore. */
public interface AppKey {
    /** Creates the key on first use. */
    public fun identity(): SshIdentity

    /** `ssh-ed25519 AAAA... crush-mobile` (or `ecdsa-sha2-nistp256 ...`), ready for `authorized_keys`. */
    public fun publicKeyOpenSsh(): String

    /** `SHA256:...` */
    public fun fingerprint(): String

    /** Deletes the key and creates a new one; servers must be told the new public key. */
    public fun regenerate()
}
