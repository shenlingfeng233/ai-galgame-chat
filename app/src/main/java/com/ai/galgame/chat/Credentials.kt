package com.ai.galgame.chat

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Credentials(context: Context) {
    private val preferences = context.getSharedPreferences("encrypted_credentials", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (keyStore.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
    }

    @Synchronized fun put(id: String, value: String) {
        if (value.isBlank()) return
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
        val payload = cipher.iv + cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        check(preferences.edit().putString(id, Base64.encodeToString(payload, Base64.NO_WRAP)).commit()) { "无法保存 API Key。" }
    }

    @Synchronized fun get(id: String): String? {
        val encoded = preferences.getString(id, null) ?: return null
        return runCatching {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, payload.copyOfRange(0, 12)))
            cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
            cipher.doFinal(payload, 12, payload.size - 12).toString(Charsets.UTF_8)
        }.getOrNull()
    }

    @Synchronized fun remove(id: String) { preferences.edit().remove(id).commit() }

    companion object {
        private const val ALIAS = "ai-chat-api-key-v1"
        fun provider(provider: Provider): String = "model:${provider.id}:${provider.protocol}:${provider.endpoint.trim().trimEnd('/')}"
        fun search(config: SearchConfig): String = "search:${config.service}:${config.endpoint.trim().trimEnd('/')}"
    }
}
