package dev.ilgax.crushmobile.data

import dev.ilgax.crushmobile.domain.profile.StoredPrivateKey
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import javax.crypto.KeyGenerator

class EncryptedSecretStoreTest {
    @TempDir lateinit var dir: File

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmCipher { key }
    private fun store() = EncryptedSecretStore(dir, cipher)

    @Test
    fun `cipher round trips, is randomized and authenticates`() {
        val plain = "secret".toByteArray()
        val a = cipher.encrypt(plain, "x".toByteArray())
        val b = cipher.encrypt(plain, "x".toByteArray())
        assertFalse(a.contentEquals(b))
        assertArrayEquals(plain, cipher.decrypt(a, "x".toByteArray()))
        assertThrows<java.security.GeneralSecurityException> { cipher.decrypt(a, "y".toByteArray()) }
        a[a.size - 1] = (a[a.size - 1].toInt() xor 1).toByte()
        assertThrows<java.security.GeneralSecurityException> { cipher.decrypt(a, "x".toByteArray()) }
    }

    @Test
    fun `imported key with and without passphrase`() = runTest {
        val s = store()
        s.saveImportedKey("p1", StoredPrivateKey("PRIVATE KEY".toByteArray(), "pw".toByteArray()))
        s.saveImportedKey("p2", StoredPrivateKey("OTHER".toByteArray(), null))
        val k1 = s.loadImportedKey("p1")!!
        assertEquals("PRIVATE KEY", k1.privateKey.decodeToString()); assertEquals("pw", k1.passphrase!!.decodeToString())
        assertNull(s.loadImportedKey("p2")!!.passphrase)
        assertNull(s.loadImportedKey("missing"))
        s.deleteImportedKey("p1")
        assertNull(s.loadImportedKey("p1"))
    }

    @Test
    fun `stored files do not contain the secret in clear`() = runTest {
        val s = store()
        s.savePassword("p1", "hunter2-hunter2".toCharArray())
        s.saveImportedKey("p1", StoredPrivateKey("-----BEGIN OPENSSH PRIVATE KEY-----".toByteArray(), null))
        dir.listFiles()!!.forEach {
            val text = it.readBytes().decodeToString()
            assertFalse(text.contains("hunter2") || text.contains("OPENSSH"), it.name)
        }
    }

    @Test
    fun `passwords can be remembered, listed and forgotten`() = runTest {
        val s = store()
        s.savePassword("a", "pässword".toCharArray())
        s.savePassword("b", "x".toCharArray())
        assertEquals("pässword", String(s.loadPassword("a")!!))
        assertEquals(setOf("a", "b"), s.profilesWithPassword())
        s.forgetPassword("a")
        assertNull(s.loadPassword("a"))
        assertEquals(setOf("b"), s.profilesWithPassword())
    }

    @Test
    fun `a blob moved onto another profile does not decrypt`() = runTest {
        val s = store()
        s.savePassword("a", "one".toCharArray())
        File(dir, "a.pw").copyTo(File(dir, "b.pw"))
        assertNull(s.loadPassword("b"))
    }

    @Test
    fun `a lost key makes secrets read as absent`() = runTest {
        store().savePassword("a", "one".toCharArray())
        val other = EncryptedSecretStore(dir, AesGcmCipher { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() })
        assertNull(other.loadPassword("a"))
    }

    @Test
    fun `profile ids cannot escape the directory`() = runTest {
        assertThrows<IllegalArgumentException> { store().savePassword("../evil", "x".toCharArray()) }
        assertTrue(dir.listFiles()!!.isEmpty())
    }
}
