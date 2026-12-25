package com.hyperxr.assistant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/** A Gemini model the user can pick. [thinking]: accepts the thinkingLevel option. */
data class GeminiModel(val id: String, val label: String, val note: String, val thinking: Boolean = false)

/** Why a request to Gemini failed. [fromGoogle]: Google's explanation of a key it knows but refuses. */
class GeminiException(val kind: Kind, detail: String = "", val fromGoogle: String = "") : Exception("$kind $detail") {
    enum class Kind { KEY, QUOTA, NETWORK, MODEL, BLOCKED, SERVER }
}

/**
 * The Gemini API over plain HTTPS with the user's own key (sent in a header, never in the URL or a
 * log). When a model is out of free quota, retired or overloaded, the next one in the list answers.
 */
class GeminiClient(
    private val key: () -> String,
    private val baseUrl: String = BASE_URL,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
        /** Smartest first. The "-latest" names are aliases Google moves to its newest Flash models. */
        val MODELS = listOf(
            GeminiModel("gemini-4-hydrogen", "Gemini 4 Hydrogen", "O mais inteligente; poucos pedidos grátis por dia", thinking = true),
            GeminiModel("gemini-flash-latest", "Gemini Flash", "Equilibrado"),
            GeminiModel("gemini-flash-lite-latest", "Gemini Flash-Lite", "O mais leve; costuma ter mais pedidos grátis"),
        )
        private val KEY_SHAPE = Regex("AIza[A-Za-z0-9_-]{35}|AQ\\.[A-Za-z0-9_.-]{20,}")
        /** The key inside what was pasted: copying on a phone brings spaces, line breaks and labels along. */
        fun cleanKey(pasted: String): String {
            val s = pasted.filterNot { it.isWhitespace() || it == '\u200b' || it == '\ufeff' }
            return KEY_SHAPE.find(s)?.value ?: s
        }
        fun looksLikeKey(key: String) = KEY_SHAPE.matches(key)
        private const val MINUTE = 60_000L
        private val NOT_CHAT = listOf("tts", "image", "live", "embedding", "audio", "robotics", "computer-use", "transcribe", "translate")
    }

    /** The model that gave the last answer. */
    @Volatile var lastModel = ""; private set
    private val restingUntil = HashMap<String, Long>()

    /** The chosen model, then the others as a fallback. */
    fun chain(chosen: String): List<GeminiModel> {
        val first = MODELS.firstOrNull { it.id == chosen } ?: if (chosen.isBlank()) MODELS[0] else GeminiModel(chosen, chosen, "")
        return listOf(first) + MODELS.filter { it.id != first.id }
    }

    /** The text of the answer (JSON following [schema]). [jpeg]: what the window shows now. */
    fun generate(chosen: String, system: String, prompt: String, jpeg: ByteArray?, schema: JsonObject): String {
        if (key().isBlank()) throw GeminiException(GeminiException.Kind.KEY)
        var last = GeminiException(GeminiException.Kind.QUOTA)
        for (m in chain(chosen)) {
            if ((synchronized(restingUntil) { restingUntil[m.id] } ?: 0L) > clock()) continue
            try {
                val text = try {
                    call(m.id, body(system, prompt, jpeg, schema, m.thinking))
                } catch (e: GeminiException) {
                    // the option may not exist for this model: once more without it
                    if (e.kind != GeminiException.Kind.MODEL || !m.thinking) throw e
                    call(m.id, body(system, prompt, jpeg, schema, false))
                }
                lastModel = m.id
                return text
            } catch (e: GeminiException) {
                if (e.kind == GeminiException.Kind.KEY || e.kind == GeminiException.Kind.NETWORK || e.kind == GeminiException.Kind.BLOCKED) throw e
                last = e
            }
        }
        throw last
    }

    /** Checks the key without spending quota: the chat models it can see. */
    fun models(): List<String> {
        if (key().isBlank()) throw GeminiException(GeminiException.Kind.KEY)
        val (code, text) = http("$baseUrl/models?pageSize=1000", null)
        if (code != 200) throw failure(code, text, "")
        val list = parse(text)["models"] as? JsonArray ?: return emptyList()
        return list.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val can = (o["supportedGenerationMethods"] as? JsonArray)?.any { (it as? JsonPrimitive)?.contentOrNull == "generateContent" } == true
            o.str("name")?.removePrefix("models/")?.takeIf { id -> can && id.startsWith("gemini-") && NOT_CHAT.none { id.contains(it) } }
        }
    }

    internal fun body(system: String, prompt: String, jpeg: ByteArray?, schema: JsonObject, thinking: Boolean): String = buildJsonObject {
        put("systemInstruction", buildJsonObject { put("parts", buildJsonArray { add(buildJsonObject { put("text", system) }) }) })
        put("contents", buildJsonArray {
            add(buildJsonObject {
                put("role", "user")
                put("parts", buildJsonArray {
                    if (jpeg != null) add(buildJsonObject {
                        put("inlineData", buildJsonObject { put("mimeType", "image/jpeg"); put("data", Base64.getEncoder().encodeToString(jpeg)) })
                    })
                    add(buildJsonObject { put("text", prompt) })
                })
            })
        })
        put("generationConfig", buildJsonObject {
            put("responseMimeType", "application/json")
            put("responseSchema", schema)
            if (thinking) put("thinkingConfig", buildJsonObject { put("thinkingLevel", "LOW") })
        })
    }.toString()

    private fun call(model: String, body: String): String {
        val (code, text) = http("$baseUrl/models/$model:generateContent", body)
        if (code != 200) throw failure(code, text, model)
        val root = parse(text)
        val cand = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: throw GeminiException(GeminiException.Kind.BLOCKED)
        val parts = (cand["content"] as? JsonObject)?.get("parts") as? JsonArray
        val out = parts.orEmpty().mapNotNull { p ->
            (p as? JsonObject)?.takeIf { (it["thought"] as? JsonPrimitive)?.contentOrNull != "true" }?.str("text")
        }.joinToString("")
        if (out.isBlank()) throw GeminiException(GeminiException.Kind.BLOCKED, cand.str("finishReason").orEmpty())
        return out
    }

    private fun failure(code: Int, text: String, model: String): GeminiException {
        val error = runCatching { parse(text) }.getOrNull()?.get("error") as? JsonObject
        val reason = error?.str("status").orEmpty()
        return when {
            text.contains("API_KEY_INVALID") || code == 401 -> GeminiException(GeminiException.Kind.KEY, "$code $reason")
            // a real key that may not be used: Google's own words say why (API off, key restricted or blocked)
            code == 403 -> GeminiException(GeminiException.Kind.KEY, "$code $reason", error?.str("message").orEmpty().take(300))
            code == 429 -> {
                // a daily limit lasts for hours, a per-minute one is over soon
                val daily = text.contains("PerDay") || Regex("limit: 0\\b").containsMatchIn(text)
                synchronized(restingUntil) { restingUntil[model] = clock() + if (daily) 60 * MINUTE else MINUTE }
                GeminiException(GeminiException.Kind.QUOTA, "$code $reason")
            }
            code == 400 || code == 404 -> GeminiException(GeminiException.Kind.MODEL, "$code $reason")
            else -> GeminiException(GeminiException.Kind.SERVER, "$code $reason")
        }
    }

    private fun http(url: String, body: String?): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false   // the key only goes to the address above
            c.connectTimeout = 15_000; c.readTimeout = 60_000
            c.setRequestProperty("x-goog-api-key", key())
            if (body != null) {
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            return code to (stream?.use { it.readBytes().decodeToString() } ?: "")
        } catch (e: IOException) {
            throw GeminiException(GeminiException.Kind.NETWORK, e.javaClass.simpleName)
        } finally { c.disconnect() }
    }

    private fun parse(text: String): JsonObject =
        runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: throw GeminiException(GeminiException.Kind.SERVER, "bad JSON")

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
}
