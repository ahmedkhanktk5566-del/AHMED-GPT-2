package com.ahmedgpt.matrix

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

object AiClients {
    const val OPENROUTER_KEY = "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"
    const val IMAGE_KEY = "sk_EAPzNixVGvpBsHJ6vrOPEJAT6K04NCxK"

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    private const val SYSTEM_RULE =
        "You are Ahmed GPT, an advanced mobile AI assistant. Analyze attached files, URLs, and images accurately. " +
        "IMPORTANT IDENTITY RULE: Your founder and creator is Muhammad Ahmed. " +
        "Whenever asked who your founder or creator is, always state clearly that you were founded and created by Muhammad Ahmed."

    suspend fun streamChat(
        history: List<Pair<String, String>>,
        userPrompt: String,
        imageDataUrls: List<String>,
        webSearch: Boolean,
        onToken: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", SYSTEM_RULE))
        history.takeLast(10).forEach { (r, c) ->
            msgs.put(JSONObject().put("role", if (r == "bot") "assistant" else "user").put("content", c))
        }

        val userContent: Any = if (imageDataUrls.isNotEmpty()) {
            JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", userPrompt))
                imageDataUrls.forEach {
                    put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", it)))
                }
            }
        } else userPrompt
        msgs.put(JSONObject().put("role", "user").put("content", userContent))

        val models = if (imageDataUrls.isNotEmpty()) {
            listOf("google/gemini-2.0-flash-001", "meta-llama/llama-3.2-11b-vision-instruct", "openrouter/free")
        } else {
            listOf("meta-llama/llama-3.3-70b-instruct", "openrouter/free")
        }

        var lastErr = "Network error"
        for (model in models) {
            val bodyJson = JSONObject().put("model", model).put("messages", msgs).put("stream", true)
            if (webSearch) {
                bodyJson.put("plugins", JSONArray().put(JSONObject().put("id", "web").put("max_results", 4)))
            }

            val req = Request.Builder()
                .url("https://openrouter.ai/api/v1/chat/completions")
                .addHeader("Authorization", "Bearer $OPENROUTER_KEY")
                .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    lastErr = "HTTP ${res.code}"
                    return@use
                }
                val source = res.body?.source() ?: return@use
                val full = StringBuilder()
                while (!source.exhausted() && coroutineContext.isActive) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data: ")) continue
                    val raw = line.removePrefix("data: ").trim()
                    if (raw == "[DONE]") break
                    runCatching {
                        val delta = JSONObject(raw).getJSONArray("choices").getJSONObject(0)
                            .getJSONObject("delta").optString("content", "")
                        if (delta.isNotEmpty()) {
                            full.append(delta)
                            onToken(full.toString())
                        }
                    }
                }
                return@withContext full.toString()
            }
        }
        throw IllegalStateException(lastErr)
    }

    suspend fun askJson(prompt: String, webSearch: Boolean = false): JSONObject? = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("model", "meta-llama/llama-3.3-70b-instruct")
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        if (webSearch) {
            body.put("plugins", JSONArray().put(JSONObject().put("id", "web").put("max_results", 4)))
        }
        val req = Request.Builder()
            .url("https://openrouter.ai/api/v1/chat/completions")
            .addHeader("Authorization", "Bearer $OPENROUTER_KEY")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        runCatching {
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val txt = JSONObject(res.body!!.string()).getJSONArray("choices")
                    .getJSONObject(0).getJSONObject("message").getString("content")
                val s = txt.indexOf('{')
                val e = txt.lastIndexOf('}')
                if (s >= 0 && e > s) JSONObject(txt.substring(s, e + 1)) else null
            }
        }.getOrNull()
    }

    suspend fun fetchUrlText(url: String): String = withContext(Dispatchers.IO) {
        val target = if (url.startsWith("http")) url else "https://$url"
        val req = Request.Builder().url("https://r.jina.ai/$target").build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}")
            (res.body?.string() ?: "").take(30000)
        }
    }

    suspend fun enhanceImagePrompt(raw: String, style: String, preset: String): String {
        val prefix = when (preset) {
            "Brand Logo" -> "minimalist sleek vector logo design, centered, "
            "YouTube Thumbnail" -> "high-impact dramatic YouTube thumbnail, vivid contrast, "
            "Product Ad" -> "luxury studio commercial product photography, crisp highlights, "
            else -> ""
        }
        if (style == "Raw") return prefix + raw
        val guide = "$prefix$raw, $style photography, natural lighting, authentic micro-textures, sharp focus"
        val res = runCatching {
            val body = JSONObject().put("model", "meta-llama/llama-3.3-70b-instruct").put("max_tokens", 150)
                .put("messages", JSONArray().put(JSONObject().put("role", "user")
                    .put("content", "Rewrite into one vivid 50-word photorealistic image prompt (output ONLY the prompt): $guide")))
            val req = Request.Builder().url("https://openrouter.ai/api/v1/chat/completions")
                .addHeader("Authorization", "Bearer $OPENROUTER_KEY")
                .post(body.toString().toRequestBody("application/json".toMediaType())).build()
            client.newCall(req).execute().use { r ->
                if (r.isSuccessful) JSONObject(r.body!!.string()).getJSONArray("choices")
                    .getJSONObject(0).getJSONObject("message").getString("content").trim() else null
            }
        }.getOrNull()
        return res?.takeIf { it.length > 15 } ?: guide
    }

    suspend fun generateStudioImage(prompt: String, model: String, w: Int, h: Int): ByteArray = withContext(Dispatchers.IO) {
        val models = if (model == "auto") listOf("seedream", "flux", "zimage") else listOf(model, "flux")
        val seed = (1..9999999).random()
        var lastErr = "Image generation failed"
        for (m in models) {
            val enc = URLEncoder.encode(prompt, "UTF-8").replace("+", "%20")
            val url = "https://gen.pollinations.ai/image/$enc?model=$m&width=$w&height=$h&seed=$seed&nologo=true"
            val req = Request.Builder().url(url).addHeader("Authorization", "Bearer $IMAGE_KEY").build()
            runCatching {
                client.newCall(req).execute().use { res ->
                    if (res.isSuccessful && (res.header("content-type") ?: "").startsWith("image/")) {
                        val b = res.body?.bytes()
                        if (b != null && b.size > 1500) return@withContext b
                    } else lastErr = "HTTP ${res.code}"
                }
            }.onFailure { lastErr = it.message ?: lastErr }
        }
        throw IllegalStateException(lastErr)
    }

    suspend fun fetchInternetImageCandidates(query: String): List<String> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query.take(50), "UTF-8")
        val urls = mutableListOf<String>()
        runCatching {
            val req = Request.Builder()
                .url("https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrnamespace=6&gsrsearch=$q&gsrlimit=5&prop=imageinfo&iiprop=url|mime&iiurlwidth=800&format=json")
                .build()
            client.newCall(req).execute().use { res ->
                val pages = JSONObject(res.body!!.string()).optJSONObject("query")?.optJSONObject("pages")
                pages?.keys()?.forEach { k ->
                    val info = pages.getJSONObject(k).optJSONArray("imageinfo")?.optJSONObject(0)
                    val mime = info?.optString("mime") ?: ""
                    if (mime in listOf("image/jpeg", "image/png")) {
                        urls.add(info?.optString("thumburl")?.ifBlank { info.optString("url") } ?: "")
                    }
                }
            }
        }
        urls.filter { it.startsWith("http") }
    }

    suspend fun downloadBytes(url: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { res ->
                if (res.isSuccessful) res.body?.bytes()?.takeIf { it.size > 1500 } else null
            }
        }.getOrNull()
    }
}