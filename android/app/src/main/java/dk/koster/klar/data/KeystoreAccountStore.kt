package dk.koster.klar.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dk.koster.klar.core.Brand
import dk.koster.klar.core.UconnectAccount
import dk.koster.klar.model.AccountStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.accountData: DataStore<Preferences> by preferencesDataStore(name = "account")

/**
 * Keychain.swift on Android: the brand account (email, password, PIN, brand, region) as one JSON
 * record, encrypted with AES-256-GCM under a key that lives in the Android Keystore and never
 * leaves it, and stored in DataStore. Like the iOS item (AfterFirstUnlockThisDeviceOnly) it stays
 * on this device: the key can't be backed up, and the app opts out of backup.
 *
 * If the key is gone (the user cleared the lock screen on some devices, a restore to a new phone)
 * the record can't be read and counts as no account: the owner signs in again.
 */
class KeystoreAccountStore(private val context: Context) : AccountStore {
    private val record = stringPreferencesKey("uconnect")

    override suspend fun load(): UconnectAccount? {
        val stored = context.accountData.data.first()[record] ?: return null
        return runCatching {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val iv = bytes.copyOfRange(0, IV_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(create = false) ?: return null, GCMParameterSpec(128, iv))
            decode(String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8))
        }.getOrNull()
    }

    override suspend fun save(account: UconnectAccount) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        val sealed = cipher.iv + cipher.doFinal(encode(account).toByteArray(Charsets.UTF_8))
        context.accountData.edit { it[record] = Base64.encodeToString(sealed, Base64.NO_WRAP) }
    }

    override suspend fun delete() {
        context.accountData.edit { it.remove(record) }
    }

    private fun key(create: Boolean): SecretKey? {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "dk.koster.klar.account"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12

        /** The same fields and raw values as the iOS Keychain item. */
        internal fun encode(account: UconnectAccount): String = JsonObject(
            mapOf(
                "email" to JsonPrimitive(account.email),
                "password" to JsonPrimitive(account.password),
                "pin" to JsonPrimitive(account.pin),
                "brand" to JsonPrimitive(account.brand.rawValue),
                "region" to JsonPrimitive(account.region.rawValue),
            ),
        ).toString()

        internal fun decode(text: String): UconnectAccount? {
            val fields = Json.parseToJsonElement(text).jsonObject.mapValues { it.value.jsonPrimitive.content }
            return UconnectAccount(
                email = fields["email"] ?: return null,
                password = fields["password"] ?: return null,
                pin = fields["pin"] ?: return null,
                brand = Brand.entries.firstOrNull { it.rawValue == fields["brand"] } ?: Brand.FIAT,
                region = Brand.Region.entries.firstOrNull { it.rawValue == fields["region"] } ?: Brand.Region.EUROPE,
            )
        }
    }
}
