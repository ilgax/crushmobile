package dev.ilgax.crushmobile.data

import dev.ilgax.crushmobile.domain.profile.SecretStore
import dev.ilgax.crushmobile.domain.profile.StoredPrivateKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Base64

/**
 * [SecretStore] on plain files in [dir] whose contents are sealed with [cipher] (D29, D30).
 * File names carry the profile id; the id and kind are authenticated as AAD, so a blob copied
 * onto another profile's file does not decrypt.
 */
public class EncryptedSecretStore(private val dir: File, private val cipher: AesGcmCipher) : SecretStore {
    private fun file(profileId: String, kind: String): File {
        require(profileId.matches(ID)) { "bad profile id" }
        return File(dir, "$profileId.$kind")
    }

    private fun aad(profileId: String, kind: String) = "crush-mobile/$kind/$profileId".toByteArray()

    private suspend fun write(profileId: String, kind: String, plain: ByteArray) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val f = file(profileId, kind)
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeBytes(cipher.encrypt(plain, aad(profileId, kind)))
        if (!tmp.renameTo(f)) { f.delete(); check(tmp.renameTo(f)) { "cannot store secret" } }
    }

    private suspend fun read(profileId: String, kind: String): ByteArray? = withContext(Dispatchers.IO) {
        val f = file(profileId, kind)
        if (!f.isFile) return@withContext null
        // A blob that no longer decrypts (key lost, e.g. after a restore) is as good as absent.
        runCatching { cipher.decrypt(f.readBytes(), aad(profileId, kind)) }.getOrNull()
    }

    private suspend fun delete(profileId: String, kind: String) = withContext(Dispatchers.IO) { file(profileId, kind).delete(); Unit }

    override suspend fun saveImportedKey(profileId: String, key: StoredPrivateKey) {
        val b64 = Base64.getEncoder()
        val body = b64.encodeToString(key.privateKey) + "\n" + (key.passphrase?.let(b64::encodeToString) ?: "")
        write(profileId, KEY, body.toByteArray())
    }

    override suspend fun loadImportedKey(profileId: String): StoredPrivateKey? {
        val body = read(profileId, KEY)?.decodeToString() ?: return null
        val lines = body.split("\n")
        val d = Base64.getDecoder()
        return runCatching {
            StoredPrivateKey(d.decode(lines[0]), lines.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let(d::decode))
        }.getOrNull()
    }

    override suspend fun deleteImportedKey(profileId: String) = delete(profileId, KEY)

    override suspend fun savePassword(profileId: String, password: CharArray) {
        val bytes = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(password))
        val arr = ByteArray(bytes.remaining()).also { bytes.get(it) }
        try { write(profileId, PASSWORD, arr) } finally { arr.fill(0) }
    }

    override suspend fun loadPassword(profileId: String): CharArray? {
        val bytes = read(profileId, PASSWORD) ?: return null
        return try { String(bytes, Charsets.UTF_8).toCharArray() } finally { bytes.fill(0) }
    }

    override suspend fun forgetPassword(profileId: String) = delete(profileId, PASSWORD)

    override suspend fun profilesWithPassword(): Set<String> = withContext(Dispatchers.IO) {
        dir.listFiles { f -> f.name.endsWith(".$PASSWORD") }?.map { it.name.removeSuffix(".$PASSWORD") }?.toSet().orEmpty()
    }

    private companion object {
        const val KEY = "key"
        const val PASSWORD = "pw"
        val ID = Regex("[A-Za-z0-9._-]{1,64}")
    }
}
