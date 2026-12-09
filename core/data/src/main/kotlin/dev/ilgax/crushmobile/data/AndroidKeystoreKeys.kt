package dev.ilgax.crushmobile.data

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.transport.CustomIdentity
import dev.ilgax.crushmobile.transport.EcdsaIdentity
import dev.ilgax.crushmobile.transport.Ed25519Identity
import dev.ilgax.crushmobile.transport.SshIdentity
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Keys held in the Android Keystore: never exportable, never in app memory. */
public object AndroidKeystoreKeys {
    private const val PROVIDER = "AndroidKeyStore"

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    /** The AES-256-GCM key that seals stored secrets; created on first use. */
    public fun aesKey(alias: String): SecretKey {
        val ks = keyStore()
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    /** An [AesGcmCipher] on the Keystore key [alias]. */
    public fun cipher(alias: String = "crush-mobile-secrets"): AesGcmCipher = AesGcmCipher { aesKey(alias) }
}

/**
 * The app's SSH key (D29, amended by D60): Ed25519 generated inside the Keystore where the device
 * supports it (Android 13+, KeyMint v2), otherwise ECDSA P-256 (hardware backed where the device
 * has it). An existing key under the alias is kept as is. Only signing is possible; the private
 * key cannot be read out.
 */
public class KeystoreAppKey(private val alias: String = "crush-mobile-ssh", private val comment: String = "crush-mobile") : AppKey {
    private val ks get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun ensure() {
        if (ks.containsAlias(alias)) return
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                generate(KeyProperties.DIGEST_NONE, "ed25519")
                return
            } catch (_: Exception) {
                // Keystore without Ed25519 (KeyMint < v2): drop any partial entry, fall back to P-256
                runCatching { ks.deleteEntry(alias) }
            }
        }
        generate(KeyProperties.DIGEST_SHA256, "secp256r1")
    }

    private fun generate(digest: String, curve: String) {
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        gen.initialize(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec(curve))
                .setDigests(digest)
                .build(),
        )
        gen.generateKeyPair()
    }

    private fun publicKey(): PublicKey {
        ensure()
        return ks.getCertificate(alias).publicKey
    }

    override fun identity(): SshIdentity {
        val pub = publicKey()
        val priv = ks.getKey(alias, null) as PrivateKey
        return CustomIdentity(
            if (pub is ECPublicKey) EcdsaIdentity(comment, priv, pub) else Ed25519Identity(comment, priv, pub),
        )
    }

    override fun publicKeyOpenSsh(): String = publicKey().let {
        if (it is ECPublicKey) EcdsaIdentity.openSshPublicKey(it, comment) else Ed25519Identity.openSshPublicKey(it, comment)
    }

    override fun fingerprint(): String = publicKey().let {
        if (it is ECPublicKey) EcdsaIdentity.fingerprint(it) else Ed25519Identity.fingerprint(it)
    }

    override fun regenerate() {
        ks.deleteEntry(alias)
        ensure()
    }
}
