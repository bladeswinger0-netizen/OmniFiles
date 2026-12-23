package com.omnifiles.feature.security

import android.content.Context
import com.omnifiles.core.net.KeystoreSecretBox
import com.omnifiles.core.net.SecretBox
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class ApiKeys(val virusTotal: String = "", val malwareBazaar: String = "") {
    override fun toString() = "ApiKeys(...)" // never log keys
}

/** The user's own free API keys, encrypted with an Android Keystore key. */
@Singleton
class ApiKeyStore internal constructor(private val file: File, private val box: SecretBox) {
    @Inject constructor(@ApplicationContext ctx: Context) : this(File(ctx.filesDir, "apikeys.bin"), KeystoreSecretBox("omni_api_keys"))

    private val state = MutableStateFlow(load())
    val keys: StateFlow<ApiKeys> = state.asStateFlow()

    @Synchronized
    fun save(k: ApiKeys) {
        val clean = ApiKeys(k.virusTotal.trim(), k.malwareBazaar.trim())
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(box.encrypt("vt=${clean.virusTotal}\nmb=${clean.malwareBazaar}".encodeToByteArray()))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        state.value = clean
    }

    private fun load(): ApiKeys {
        if (!file.isFile) return ApiKeys()
        return runCatching {
            val lines = box.decrypt(file.readBytes()).decodeToString().lines().associate { it.substringBefore('=') to it.substringAfter('=', "") }
            ApiKeys(lines["vt"].orEmpty(), lines["mb"].orEmpty())
        }.getOrElse { ApiKeys() }
    }
}

sealed interface Reputation {
    val source: String
    data class Malicious(override val source: String, val detail: String) : Reputation
    data class Suspicious(override val source: String, val detail: String) : Reputation
    data class Clean(override val source: String, val detail: String) : Reputation
    data class Unknown(override val source: String) : Reputation
    data class Failed(override val source: String, val message: String) : Reputation
    data class NoKey(override val source: String) : Reputation
}

object ReputationParsers {
    private val json = Json { ignoreUnknownKeys = true }
    const val VT = "VirusTotal"
    const val MB = "MalwareBazaar"

    fun virusTotal(code: Int, body: String): Reputation = when (code) {
        404 -> Reputation.Unknown(VT)
        401, 403 -> Reputation.Failed(VT, "The API key was rejected")
        429 -> Reputation.Failed(VT, "Rate limit reached (free keys: 4 per minute, 500 per day)")
        200 -> runCatching {
            val stats = json.parseToJsonElement(body).jsonObject["data"]!!.jsonObject["attributes"]!!.jsonObject["last_analysis_stats"]!!.jsonObject
            fun n(k: String) = stats[k]?.jsonPrimitive?.int ?: 0
            val mal = n("malicious"); val sus = n("suspicious")
            val engines = mal + sus + n("undetected") + n("harmless")
            when {
                mal >= 3 -> Reputation.Malicious(VT, "$mal of $engines security engines flag it")
                mal > 0 || sus > 0 -> Reputation.Suspicious(VT, "${mal + sus} of $engines engines flag it (could be a false alarm)")
                else -> Reputation.Clean(VT, "Known file, 0 of $engines engines flag it")
            }
        }.getOrElse { Reputation.Failed(VT, "Unexpected answer from the service") }
        else -> Reputation.Failed(VT, "Service answered HTTP $code")
    }

    fun malwareBazaar(body: String): Reputation = runCatching {
        val o: JsonObject = json.parseToJsonElement(body).jsonObject
        when (val status = o["query_status"]?.jsonPrimitive?.contentOrNull) {
            "ok" -> {
                val sig = (o["data"] as? JsonArray)?.firstOrNull()?.jsonObject?.get("signature")?.jsonPrimitive?.contentOrNull
                Reputation.Malicious(MB, "Listed as a known malware sample" + if (sig.isNullOrBlank() || sig == "null") "" else " ($sig)")
            }
            "hash_not_found" -> Reputation.Unknown(MB)
            "no_api_key", "unauthorized", "user_blacklisted" -> Reputation.Failed(MB, "The Auth-Key was missing or rejected")
            else -> Reputation.Failed(MB, "Service answered: $status")
        }
    }.getOrElse { Reputation.Failed(MB, "Unexpected answer from the service") }
}

/**
 * Looks a file up by its SHA-256 only: the file itself never leaves the device. Both services are free with a personal
 * key; VirusTotal's free tier is for personal, non-commercial use and is throttled here to stay inside 4 requests per minute.
 */
@Singleton
class ReputationService @Inject constructor(private val keyStore: ApiKeyStore) {
    private val http = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
    private val vtGate = Mutex()
    private var vtNext = 0L
    private val cache = ConcurrentHashMap<String, List<Reputation>>()

    suspend fun lookup(sha256: String): List<Reputation> {
        cache[sha256]?.let { return it }
        val keys = keyStore.keys.value
        // Only query services the user explicitly configured. Missing optional keys are not scan failures.
        val results = buildList {
            if (keys.virusTotal.isNotBlank()) add(virusTotal(sha256, keys.virusTotal))
            if (keys.malwareBazaar.isNotBlank()) add(malwareBazaar(sha256, keys.malwareBazaar))
        }
        if (results.isEmpty()) return emptyList()
        if (results.none { it is Reputation.Failed }) cache[sha256] = results
        return results
    }

    private suspend fun virusTotal(sha: String, key: String): Reputation = vtGate.withLock {
        val wait = vtNext - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        vtNext = System.currentTimeMillis() + 15_500
        runCatching {
            withContext(Dispatchers.IO) {
                http.newCall(Request.Builder().url("https://www.virustotal.com/api/v3/files/$sha").header("x-apikey", key).build())
                    .execute().use { ReputationParsers.virusTotal(it.code, it.body.string()) }
            }
        }.getOrElse { Reputation.Failed(ReputationParsers.VT, "Couldn't reach the service") }
    }

    private suspend fun malwareBazaar(sha: String, key: String): Reputation = runCatching {
        withContext(Dispatchers.IO) {
            val body = FormBody.Builder().add("query", "get_info").add("hash", sha).build()
            http.newCall(Request.Builder().url("https://mb-api.abuse.ch/api/v1/").header("Auth-Key", key).post(body).build())
                .execute().use { ReputationParsers.malwareBazaar(it.body.string()) }
        }
    }.getOrElse { Reputation.Failed(ReputationParsers.MB, "Couldn't reach the service") }
}
