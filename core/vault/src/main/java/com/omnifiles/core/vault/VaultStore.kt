package com.omnifiles.core.vault

import android.content.Context
import android.webkit.MimeTypeMap
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Android wiring: Tink keysets are stored encrypted by a master key that never leaves the Android Keystore. */
@Singleton
class VaultStore @Inject constructor(@ApplicationContext private val ctx: Context) {

    private val vault: Vault by lazy {
        StreamingAeadConfig.register()
        AeadConfig.register()
        fun keyset(name: String, template: String) = AndroidKeysetManager.Builder()
            .withSharedPref(ctx, name, "omni_vault_keys")
            .withKeyTemplate(KeyTemplates.get(template))
            .withMasterKeyUri("android-keystore://omni_vault_master")
            .build().keysetHandle
        Vault(
            File(ctx.filesDir, "vault"),
            keyset("vault_files", "AES256_GCM_HKDF_1MB").getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java),
            keyset("vault_index", "AES256_GCM").getPrimitive(RegistryConfiguration.get(), Aead::class.java),
        )
    }

    private val previewDir get() = File(ctx.cacheDir, "vault-preview")

    suspend fun list(): List<VaultEntry> = withContext(Dispatchers.IO) { vault.list() }

    suspend fun addFile(file: File): VaultEntry = withContext(Dispatchers.IO) {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
        file.inputStream().use { vault.add(file.name, mime, it) }
    }

    suspend fun addStream(name: String, mime: String?, input: InputStream): VaultEntry =
        withContext(Dispatchers.IO) { input.use { vault.add(name, mime, it) } }

    suspend fun verify(e: VaultEntry): Boolean = withContext(Dispatchers.IO) { vault.verify(e) }

    suspend fun exportTo(e: VaultEntry, out: OutputStream) = withContext(Dispatchers.IO) { out.use { vault.export(e, it) } }

    suspend fun delete(e: VaultEntry) = withContext(Dispatchers.IO) { vault.delete(e); clearPreviews() }

    /** Decrypts to a temporary file so a viewer can open it. Removed by [clearPreviews] when the vault locks. */
    suspend fun preview(e: VaultEntry): File = withContext(Dispatchers.IO) {
        val dir = File(previewDir, e.id).apply { mkdirs() }
        File(dir, e.name.replace('/', '_')).also { f -> f.outputStream().use { vault.export(e, it) } }
    }

    fun clearPreviews() { previewDir.deleteRecursively() }
}
