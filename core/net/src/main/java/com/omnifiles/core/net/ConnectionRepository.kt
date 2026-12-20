package com.omnifiles.core.net

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton

/** Saved servers, stored as one encrypted file. A file that can't be decrypted (e.g. keystore reset) is set aside, never crashed on. */
@Singleton
class ConnectionRepository internal constructor(private val file: File, private val box: SecretBox) {

    @Inject constructor(@ApplicationContext ctx: Context) : this(File(ctx.filesDir, "connections.bin"), KeystoreSecretBox())

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Connection.serializer())
    private val state = MutableStateFlow(load())

    val connections: StateFlow<List<Connection>> = state.asStateFlow()

    fun get(id: String): Connection? = state.value.firstOrNull { it.id == id }

    @Synchronized
    fun upsert(c: Connection) {
        val list = (state.value.filterNot { it.id == c.id } + c).sortedBy { it.name.lowercase() }
        persist(list)
        state.value = list
    }

    @Synchronized
    fun delete(id: String) {
        val list = state.value.filterNot { it.id == id }
        persist(list)
        state.value = list
    }

    private fun load(): List<Connection> {
        if (!file.isFile) return emptyList()
        return runCatching { json.decodeFromString(serializer, box.decrypt(file.readBytes()).decodeToString()) }
            .getOrElse { file.renameTo(File(file.path + ".bad")); emptyList() }
    }

    private fun persist(list: List<Connection>) {
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(box.encrypt(json.encodeToString(serializer, list).encodeToByteArray()))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
