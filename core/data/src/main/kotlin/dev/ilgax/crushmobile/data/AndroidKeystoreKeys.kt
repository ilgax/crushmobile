package dev.ilgax.crushmobile.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.transport.CustomIdentity
import dev.ilgax.crushmobile.transport.EcdsaIdentity
import dev.ilgax.crushmobile.transport.SshIdentity
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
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
 * The app's SSH key (D29): ECDSA P-256 generated inside the Keystore (hardware backed where the
 * device has it). Only signing is possible; the private key cannot be read out.
 */
public class KeystoreAppKey(private val alias: String = "crush-mobile-ssh", private val comment: String = "crush-mobile") : AppKey {
    private val ks get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun ensure() {
        if (ks.containsAlias(alias)) return
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        gen.initialize(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build(),
        )
        gen.generateKeyPair()
    }

    private fun publicKey(): ECPublicKey {
        ensure()
        return ks.getCertificate(alias).publicKey as ECPublicKey
    }

    override fun identity(): SshIdentity {
        ensure()
        val priv = ks.getKey(alias, null) as PrivateKey
        return CustomIdentity(EcdsaIdentity(comment, priv, publicKey()))
    }

    override fun publicKeyOpenSsh(): String = EcdsaIdentity.openSshPublicKey(publicKey(), comment)

    override fun fingerprint(): String = EcdsaIdentity.fingerprint(publicKey())

    override fun regenerate() {
        ks.deleteEntry(alias)
        ensure()
    }
}
