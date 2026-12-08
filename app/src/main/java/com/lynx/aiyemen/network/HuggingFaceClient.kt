package com.lynx.aiyemen.network

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.lynx.aiyemen.model.HfModelInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class ProviderConfig(
    val preferredProvider: String = "AUTO", // AUTO, GEMINI, GROQ, OPENROUTER, HF, POLLINATIONS
    val hfToken: String = "",
    val geminiKey: String = "",
    val groqKey: String = "",
    val openRouterKey: String = ""
)

object HuggingFaceClient {

    private const val CHAT_URL = "https://router.huggingface.co/v1/chat/completions"
    private const val HF_INFERENCE_BASE = "https://router.huggingface.co/hf-inference/models/"
    private const val HUB_API = "https://huggingface.co/api/models"
    private const val GEMINI_OPENAI_URL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
    private const val GEMINI_MODELS_URL = "https://generativelanguage.googleapis.com/v1beta/models"
    private const val GROQ_URL = "https://api.groq.com/openai/v1/chat/completions"
    private const val GROQ_AUDIO_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
    private const val OPENROUTER_URL = "https://openrouter.ai/api/v1/chat/completions"
    private const val FREE_CHAT_URL = "https://text.pollinations.ai/openai"
    private const val FREE_IMAGE_BASE = "https://image.pollinations.ai/prompt/"

    @Volatile
    private var cachedGeminiFlashModel: String? = null

    suspend fun exchangeOAuthCode(clientId: String, code: String, codeVerifier: String, redirectUri: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val form = "grant_type=authorization_code" +
                "&client_id=${URLEncoder.encode(clientId.trim(), "UTF-8")}" +
                "&code=${URLEncoder.encode(code.trim(), "UTF-8")}" +
                "&redirect_uri=${URLEncoder.encode(redirectUri, "UTF-8")}" +
                "&code_verifier=${URLEncoder.encode(codeVerifier, "UTF-8")}"
            val conn = (URL("https://huggingface.co/oauth/token").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10000
                readTimeout = 15000
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(form) }
            val respCode = conn.responseCode
            val body = (if (respCode in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            if (respCode !in 200..299) return@withContext Result.failure(Exception("HTTP $respCode: $body"))
            val accessToken = JSONObject(body).optString("access_token", "")
            if (accessToken.isBlank()) Result.failure(Exception("لم يتم استلام access_token"))
            else Result.success(accessToken)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getWhoAmI(token: String): Result<String> = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext Result.failure(Exception("الرمز فارغ"))
        try {
            val conn = (URL("https://huggingface.co/api/whoami-v2").openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000; readTimeout = 10000
                setRequestProperty("Authorization", "Bearer ${token.trim()}")
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            if (code !in 200..299) return@withContext Result.failure(Exception("HTTP $code: $body"))
            val name = JSONObject(body).optString("name", "").ifBlank { JSONObject(body).optString("fullname", "User") }
            Result.success(name)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchFreeModels(query: String = ""): List<HfModelInfo> = searchModels(query, "text-generation")

    suspend fun searchModels(query: String, taskFilter: String): List<HfModelInfo> = withContext(Dispatchers.IO) {
        val out = mutableListOf<HfModelInfo>()
        try {
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            val t = URLEncoder.encode(taskFilter.trim(), "UTF-8")
            val sb = StringBuilder("$HUB_API?sort=downloads&direction=-1&limit=25")
            if (q.isNotBlank()) sb.append("&search=$q")
            if (t.isNotBlank()) sb.append("&pipeline_tag=$t")
            val conn = (URL(sb.toString()).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000; readTimeout = 12000
            }
            if (conn.responseCode in 200..299) {
                val arr = JSONArray(conn.inputStream.bufferedReader().readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    out.add(HfModelInfo(
                        id = o.optString("id"),
                        task = o.optString("pipeline_tag", taskFilter.ifBlank { "text-generation" }),
                        downloads = o.optLong("downloads", 0L),
                        likes = o.optLong("likes", 0L)
                    ))
                }
            }
            conn.disconnect()
        } catch (_: Exception) {
        }
        out
    }

    suspend fun searchWebDuckDuckGo(query: String): String = withContext(Dispatchers.IO) {
        try {
            val url = "https://api.duckduckgo.com/?q=${URLEncoder.encode(query, "UTF-8")}&format=json&no_html=1&skip_disambig=1"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000; readTimeout = 10000
                setRequestProperty("User-Agent", "AIYemen/2.5")
            }
            val body = conn.inputStream.bufferedReader().readText()
            conn.disconnect()
            val obj = JSONObject(body)
            val sb = StringBuilder()
            val abs = obj.optString("AbstractText", "")
            if (abs.isNotBlank()) sb.append("ملخص: $abs
")
            val rel = obj.optJSONArray("RelatedTopics")
            if (rel != null) {
                for (i in 0 until minOf(4, rel.length())) {
                    val item = rel.optJSONObject(i) ?: continue
                    val t = item.optString("Text", "")
                    if (t.isNotBlank()) sb.append("- $t
")
                }
            }
            sb.toString().trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun discoverGeminiFlashModel(apiKey: String): String {
        cachedGeminiFlashModel?.let { return it }
        try {
            val url = "$GEMINI_MODELS_URL?key=${URLEncoder.encode(apiKey.trim(), "UTF-8")}"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000; readTimeout = 10000
            }
            if (conn.responseCode in 200..299) {
                val arr = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONArray("models")
                conn.disconnect()
                if (arr != null) {
                    val candidates = mutableListOf<String>()
                    for (i in 0 until arr.length()) {
                        val m = arr.getJSONObject(i)
                        val name = m.optString("name", "").removePrefix("models/")
                        val methods = m.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                        if (methods.contains("generateContent") && name.contains("flash", true)) {
                            candidates.add(name)
                        }
                    }
                    val preferredOrder = listOf("gemini-3.5-flash", "gemini-3-flash", "gemini-2.5-flash", "gemini-2.0-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash-lite")
                    for (p in preferredOrder) {
                        if (candidates.any { it == p }) {
                            cachedGeminiFlashModel = p
                            return p
                        }
                    }
                    if (candidates.isNotEmpty()) {
                        cachedGeminiFlashModel = candidates.first()
                        return candidates.first()
                    }
                }
            } else {
                conn.disconnect()
            }
        } catch (_: Exception) {
        }
        return "gemini-2.5-flash"
    }

    private fun callGeminiChat(
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        history: List<Pair<Boolean, String>> = emptyList()
    ): Result<String> {
        val discovered = discoverGeminiFlashModel(apiKey)
        val modelsToTry = listOf(discovered, "gemini-2.5-flash", "gemini-2.0-flash", "gemini-2.5-flash-lite").distinct()
        var lastErr: Exception? = null
        for (m in modelsToTry) {
            val res = callOpenAiCompatible(GEMINI_OPENAI_URL, apiKey, m, systemPrompt, userPrompt, temperature, history)
            if (res.isSuccess) {
                cachedGeminiFlashModel = m
                return Result.success("✨ (Google Gemini • $m)

" + res.getOrThrow())
            }
            lastErr = res.exceptionOrNull() as? Exception
            val msg = lastErr?.message.orEmpty()
            if (!msg.contains("404")) break
        }
        return Result.failure(lastErr ?: Exception("تعذر الاتصال بـ Google Gemini"))
    }

    private fun discoverGroqModel(apiKey: String): List<String> {
        val defaults = mutableListOf("openai/gpt-oss-120b", "llama-3.3-70b-versatile", "llama-3.1-8b-instant")
        try {
            val conn = (URL("https://api.groq.com/openai/v1/models").openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000; readTimeout = 9000
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
            if (conn.responseCode in 200..299) {
                val arr = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONArray("data")
                conn.disconnect()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val id = arr.getJSONObject(i).optString("id", "")
                        if (id.isNotBlank() && !id.contains("whisper", true) && !id.contains("guard", true) && !defaults.contains(id)) {
                            defaults.add(id)
                        }
                    }
                }
            } else {
                conn.disconnect()
            }
        } catch (_: Exception) {
        }
        return defaults
    }

    private fun callGroqChat(
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        history: List<Pair<Boolean, String>> = emptyList()
    ): Result<String> {
        val modelsToTry = discoverGroqModel(apiKey)
        var lastErr: Exception? = null
        for (m in modelsToTry) {
            val res = callOpenAiCompatible(GROQ_URL, apiKey, m, systemPrompt, userPrompt, temperature, history)
            if (res.isSuccess) return Result.success("⚡ (Groq • $m)

" + res.getOrThrow())
            lastErr = res.exceptionOrNull() as? Exception
            val msg = lastErr?.message.orEmpty()
            if (!msg.contains("404") && !msg.contains("model_not_found", true)) break
        }
        return Result.failure(lastErr ?: Exception("تعذر الاتصال بـ Groq"))
    }

    private fun callOpenRouterChat(
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        history: List<Pair<Boolean, String>> = emptyList()
    ): Result<String> {
        val modelsToTry = listOf("openrouter/free", "meta-llama/llama-3.3-70b-instruct:free", "qwen/qwen3-coder:free")
        var lastErr: Exception? = null
        for (m in modelsToTry) {
            val res = callOpenAiCompatible(
                OPENROUTER_URL, apiKey, m, systemPrompt, userPrompt, temperature, history,
                extraHeaders = mapOf("HTTP-Referer" to "https://aiyemen.app", "X-Title" to "AI Yemen")
            )
            if (res.isSuccess) return Result.success("🌐 (OpenRouter • $m)

" + res.getOrThrow())
            lastErr = res.exceptionOrNull() as? Exception
        }
        return Result.failure(lastErr ?: Exception("تعذر الاتصال بـ OpenRouter"))
    }

    private suspend fun callHfStream(
        token: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        history: List<Pair<Boolean, String>>,
        onToken: suspend (String) -> Unit
    ): Result<String> {
        if (token.isBlank()) return Result.failure(Exception("لا يوجد رمز Hugging Face"))
        return try {
            val payload = JSONObject().apply {
                put("model", model)
                put("max_tokens", 1400)
                put("temperature", temperature)
                put("stream", true)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    for ((isU, txt) in history) {
                        put(JSONObject().put("role", if (isU) "user" else "assistant").put("content", txt.take(4000)))
                    }
                    put(JSONObject().put("role", "user").put("content", userPrompt))
                })
            }
            val conn = (URL(CHAT_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 45000
                doOutput = true
                setRequestProperty("Authorization", "Bearer ${token.trim()}")
                setRequestProperty("Content-Type", "application/json")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                conn.disconnect()
                return Result.failure(Exception("HF HTTP $code: $err"))
            }
            val full = StringBuilder()
            val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val l = line?.trim().orEmpty()
                if (!l.startsWith("data:")) continue
                val data = l.removePrefix("data:").trim()
                if (data == "[DONE]") break
                try {
                    val obj = JSONObject(data)
                    val delta = obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.optString("content", "").orEmpty()
                    if (delta.isNotEmpty()) {
                        full.append(delta)
                        val snap = full.toString()
                        withContext(Dispatchers.Main) { onToken(snap) }
                    }
                } catch (_: Exception) {
                }
            }
            reader.close()
            conn.disconnect()
            val out = full.toString().trim()
            if (out.isBlank()) Result.failure(Exception("استجابة فارغة من HF")) else Result.success(out)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun chatStream(
        token: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double = 0.4,
        history: List<Pair<Boolean, String>> = emptyList(),
        groqKey: String = "",
        openRouterKey: String = "",
        geminiKey: String = "",
        preferredProvider: String = "AUTO",
        onToken: suspend (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()

        suspend fun tryOrder(order: List<String>): Result<String>? {
            for (p in order) {
                when (p) {
                    "GEMINI" -> if (geminiKey.isNotBlank()) {
                        val r = callGeminiChat(geminiKey, systemPrompt, userPrompt, temperature, history)
                        if (r.isSuccess) {
                            val txt = r.getOrThrow()
                            withContext(Dispatchers.Main) { onToken(txt) }
                            return Result.success(txt)
                        } else errors.add("Gemini: ${r.exceptionOrNull()?.message}")
                    }
                    "GROQ" -> if (groqKey.isNotBlank()) {
                        val r = callGroqChat(groqKey, systemPrompt, userPrompt, temperature, history)
                        if (r.isSuccess) {
                            val txt = r.getOrThrow()
                            withContext(Dispatchers.Main) { onToken(txt) }
                            return Result.success(txt)
                        } else errors.add("Groq: ${r.exceptionOrNull()?.message}")
                    }
                    "OPENROUTER" -> if (openRouterKey.isNotBlank()) {
                        val r = callOpenRouterChat(openRouterKey, systemPrompt, userPrompt, temperature, history)
                        if (r.isSuccess) {
                            val txt = r.getOrThrow()
                            withContext(Dispatchers.Main) { onToken(txt) }
                            return Result.success(txt)
                        } else errors.add("OpenRouter: ${r.exceptionOrNull()?.message}")
                    }
                    "HF" -> if (token.isNotBlank() && !model.startsWith("free-text/")) {
                        val r = callHfStream(token, model, systemPrompt, userPrompt, temperature, history, onToken)
                        if (r.isSuccess) return r
                        else errors.add("HF: ${r.exceptionOrNull()?.message}")
                    }
                    "POLLINATIONS" -> {
                        val r = freePollinationsChat(systemPrompt, userPrompt, temperature, history)
                        if (r.isSuccess) {
                            val txt = "🆓 (Pollinations Free)

" + r.getOrThrow()
                            withContext(Dispatchers.Main) { onToken(txt) }
                            return Result.success(txt)
                        } else errors.add("Pollinations: ${r.exceptionOrNull()?.message}")
                    }
                }
            }
            return null
        }

        val order = when (preferredProvider) {
            "GEMINI" -> listOf("GEMINI", "GROQ", "OPENROUTER", "HF", "POLLINATIONS")
            "GROQ" -> listOf("GROQ", "GEMINI", "OPENROUTER", "HF", "POLLINATIONS")
            "OPENROUTER" -> listOf("OPENROUTER", "GEMINI", "GROQ", "HF", "POLLINATIONS")
            "HF" -> listOf("HF", "GEMINI", "GROQ", "OPENROUTER", "POLLINATIONS")
            "POLLINATIONS" -> listOf("POLLINATIONS", "GEMINI", "GROQ", "OPENROUTER", "HF")
            else -> listOf("GEMINI", "GROQ", "OPENROUTER", "HF", "POLLINATIONS")
        }

        val hit = tryOrder(order)
        if (hit != null) return@withContext hit

        val offline = offlineSmartAssistant(userPrompt) +
            if (errors.isNotEmpty()) "

⚠️ تفاصيل تعذر المزودين:
" + errors.joinToString("
") { "• $it" } else ""
        withContext(Dispatchers.Main) { onToken(offline) }
        Result.success(offline)
    }

    suspend fun chat(
        token: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double = 0.4,
        groqKey: String = "",
        openRouterKey: String = "",
        geminiKey: String = "",
        preferredProvider: String = "AUTO"
    ): Result<String> = chatStream(token, model, systemPrompt, userPrompt, temperature, emptyList(), groqKey, openRouterKey, geminiKey, preferredProvider) {}

    suspend fun testAllProviders(cfg: ProviderConfig): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        if (cfg.geminiKey.isNotBlank()) {
            val r = callGeminiChat(cfg.geminiKey, "Reply OK.", "Say OK", 0.1)
            sb.append(if (r.isSuccess) "✅ Google Gemini: متصل بنجاح
" else "❌ Google Gemini: ${r.exceptionOrNull()?.message}
")
        } else {
            sb.append("⚪ Google Gemini: غير مربوط (اختياري ومجاني)
")
        }
        if (cfg.groqKey.isNotBlank()) {
            val r = callGroqChat(cfg.groqKey, "Reply OK.", "Say OK", 0.1)
            sb.append(if (r.isSuccess) "✅ Groq: متصل بنجاح
" else "❌ Groq: ${r.exceptionOrNull()?.message}
")
        } else {
            sb.append("⚪ Groq: غير مربوط (اختياري ومجاني)
")
        }
        if (cfg.openRouterKey.isNotBlank()) {
            val r = callOpenRouterChat(cfg.openRouterKey, "Reply OK.", "Say OK", 0.1)
            sb.append(if (r.isSuccess) "✅ OpenRouter: متصل بنجاح
" else "❌ OpenRouter: ${r.exceptionOrNull()?.message}
")
        } else {
            sb.append("⚪ OpenRouter: غير مربوط (اختياري ومجاني)
")
        }
        if (cfg.hfToken.isNotBlank()) {
            val who = getWhoAmI(cfg.hfToken)
            sb.append(if (who.isSuccess) "✅ Hugging Face: متصل (@${who.getOrNull()})
" else "❌ Hugging Face: ${who.exceptionOrNull()?.message}
")
        } else {
            sb.append("⚪ Hugging Face: غير مربوط
")
        }
        val pol = freePollinationsChat("Reply OK.", "Say OK", 0.1)
        sb.append(if (pol.isSuccess) "✅ Pollinations (بدون مفتاح): متصل بنجاح" else "⚠️ Pollinations: ${pol.exceptionOrNull()?.message}")
        sb.toString().trim()
    }

    suspend fun fetchUrlText(urlStr: String): String = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000; readTimeout = 15000
                setRequestProperty("User-Agent", "Mozilla/5.0 AIYemen/2.5")
            }
            val html = conn.inputStream.bufferedReader().readText()
            conn.disconnect()
            html.replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(7000)
        } catch (e: Exception) {
            "تعذر قراءة الرابط: ${e.message}"
        }
    }

    suspend fun analyzeImagesWithVision(
        token: String,
        model: String,
        bitmaps: List<Bitmap>,
        prompt: String,
        geminiKey: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        if (bitmaps.isEmpty()) return@withContext Result.failure(Exception("لا توجد صور للتحليل"))
        if (geminiKey.isNotBlank()) {
            val gRes = callVisionOpenAi(GEMINI_OPENAI_URL, geminiKey, discoverGeminiFlashModel(geminiKey), bitmaps, prompt)
            if (gRes.isSuccess) return@withContext Result.success("✨ (رؤية Google Gemini)

" + gRes.getOrThrow())
        }
        if (token.isNotBlank()) {
            val hfRes = callVisionOpenAi(CHAT_URL, token, model, bitmaps, prompt)
            if (hfRes.isSuccess) return@withContext hfRes
        }
        freePollinationsVision(bitmaps, prompt)
    }

    private fun callVisionOpenAi(endpoint: String, apiKey: String, model: String, bitmaps: List<Bitmap>, prompt: String): Result<String> {
        return try {
            val contentArr = JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", prompt))
                for (bmp in bitmaps.take(4)) {
                    val scaled = scaleBitmap(bmp, 768)
                    val baos = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 82, baos)
                    val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                    put(JSONObject().apply {
                        put("type", "image_url")
                        put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                    })
                }
            }
            val payload = JSONObject().apply {
                put("model", model)
                put("max_tokens", 1200)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "user").put("content", contentArr))
                })
            }
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12000; readTimeout = 45000
                doOutput = true
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
                setRequestProperty("Content-Type", "application/json")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            if (code !in 200..299) return Result.failure(Exception("HTTP $code: $body"))
            val content = JSONObject(body).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            Result.success(content.trim())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun generateImage(token: String, model: String, prompt: String): Result<Bitmap> = withContext(Dispatchers.IO) {
        if (token.isBlank() || model.startsWith("free-image/")) return@withContext freePollinationsImage(prompt)
        try {
            val payload = JSONObject().put("inputs", prompt)
            val conn = (URL("$HF_INFERENCE_BASE$model").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12000; readTimeout = 60000
                doOutput = true
                setRequestProperty("Authorization", "Bearer ${token.trim()}")
                setRequestProperty("Content-Type", "application/json")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return@withContext freePollinationsImage(prompt)
            }
            val bytes = conn.inputStream.readBytes()
            conn.disconnect()
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: return@withContext freePollinationsImage(prompt)
            Result.success(bmp)
        } catch (_: Exception) {
            freePollinationsImage(prompt)
        }
    }

    suspend fun transcribeAudio(token: String, model: String, audioBytes: ByteArray, mimeType: String, groqKey: String = ""): Result<String> = withContext(Dispatchers.IO) {
        if (groqKey.isNotBlank()) {
            val gRes = transcribeWithGroq(groqKey, audioBytes)
            if (gRes.isSuccess) return@withContext gRes
        }
        if (token.isBlank()) return@withContext Result.failure(Exception("أضف مفتاح Groq (مجاني) أو رمز Hugging Face لتفريغ الصوت."))
        try {
            val conn = (URL("$HF_INFERENCE_BASE$model").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12000; readTimeout = 45000
                doOutput = true
                setRequestProperty("Authorization", "Bearer ${token.trim()}")
                setRequestProperty("Content-Type", mimeType)
            }
            conn.outputStream.use { it.write(audioBytes) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            if (code !in 200..299) return@withContext Result.failure(Exception("HTTP $code: $body"))
            val text = try { JSONObject(body).optString("text", body) } catch (_: Exception) { body }
            Result.success(text.trim())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun transcribeWithGroq(groqKey: String, audioBytes: ByteArray): Result<String> {
        return try {
            val boundary = "----AIYemenBoundary${System.currentTimeMillis()}"
            val conn = (URL(GROQ_AUDIO_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12000; readTimeout = 45000
                doOutput = true
                setRequestProperty("Authorization", "Bearer ${groqKey.trim()}")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }
            conn.outputStream.use { out ->
                fun writeStr(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
                writeStr("--$boundary
Content-Disposition: form-data; name="model"

whisper-large-v3-turbo
")
                writeStr("--$boundary
Content-Disposition: form-data; name="file"; filename="audio.m4a"
Content-Type: audio/mp4

")
                out.write(audioBytes)
                writeStr("
--$boundary--
")
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            if (code !in 200..299) return Result.failure(Exception("Groq Whisper HTTP $code: $body"))
            val text = JSONObject(body).optString("text", body).trim()
            Result.success("⚡ (Groq Whisper)

$text")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun generateVideoBytes(token: String, model: String, prompt: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext Result.failure(Exception("توليد الفيديو يتطلب رمز Hugging Face في الإعدادات"))
        try {
            val payload = JSONObject().put("inputs", prompt)
            val conn = (URL("$HF_INFERENCE_BASE$model").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000; readTimeout = 120000
                doOutput = true
                setRequestProperty("Authorization", "Bearer ${token.trim()}")
                setRequestProperty("Content-Type", "application/json")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                conn.disconnect()
                return@withContext Result.failure(Exception("HTTP $code: $err"))
            }
            val bytes = conn.inputStream.readBytes()
            conn.disconnect()
            Result.success(bytes)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun callOpenAiCompatible(
        endpoint: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        history: List<Pair<Boolean, String>> = emptyList(),
        extraHeaders: Map<String, String> = emptyMap()
    ): Result<String> {
        return try {
            val payload = JSONObject().apply {
                put("model", model)
                put("temperature", temperature)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    for ((isU, txt) in history) {
                        put(JSONObject().put("role", if (isU) "user" else "assistant").put("content", txt.take(4000)))
                    }
                    put(JSONObject().put("role", "user").put("content", userPrompt))
                })
            }
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 30000
                doOutput = true
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
                setRequestProperty("Content-Type", "application/json")
                for ((k, v) in extraHeaders) setRequestProperty(k, v)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            if (code !in 200..299) return Result.failure(Exception("HTTP $code: $body"))
            val content = JSONObject(body).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            Result.success(content.trim())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun freePollinationsChat(systemPrompt: String, userPrompt: String, temperature: Double, history: List<Pair<Boolean, String>> = emptyList()): Result<String> {
        val candidates = listOf("openai", "mistral", "llama")
        var lastErr: Exception? = null
        for (cand in candidates) {
            try {
                val payload = JSONObject().apply {
                    put("model", cand)
                    put("temperature", temperature)
                    put("messages", JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", systemPrompt))
                        for ((isU, txt) in history) {
                            put(JSONObject().put("role", if (isU) "user" else "assistant").put("content", txt.take(4000)))
                        }
                        put(JSONObject().put("role", "user").put("content", userPrompt))
                    })
                }
                val conn = (URL(FREE_CHAT_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 9000
                    readTimeout = 25000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
                conn.disconnect()
                if (code in 200..299) {
                    val content = JSONObject(body).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()
                    if (content.isNotBlank()) return Result.success(content)
                } else {
                    lastErr = Exception("HTTP $code")
                }
            } catch (e: Exception) {
                lastErr = e
            }
        }
        return try {
            val enc = URLEncoder.encode(userPrompt.take(800), "UTF-8").replace("+", "%20")
            val conn = (URL("https://text.pollinations.ai/$enc").openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 25000
            }
            val txt = conn.inputStream.bufferedReader().readText().trim()
            conn.disconnect()
            if (txt.isNotBlank()) Result.success(txt) else Result.failure(lastErr ?: Exception("تعذر الاتصال بالمزود المجاني"))
        } catch (e: Exception) {
            Result.failure(lastErr ?: e)
        }
    }

    private fun freePollinationsVision(bitmaps: List<Bitmap>, prompt: String): Result<String> {
        return try {
            val contentArr = JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", prompt))
                for (bmp in bitmaps.take(2)) {
                    val scaled = scaleBitmap(bmp, 512)
                    val baos = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                    val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                    put(JSONObject().apply {
                        put("type", "image_url")
                        put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                    })
                }
            }
            val payload = JSONObject().apply {
                put("model", "openai")
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "user").put("content", contentArr))
                })
            }
            val conn = (URL(FREE_CHAT_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12000; readTimeout = 45000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            if (code !in 200..299) return Result.failure(Exception("HTTP $code: $body"))
            val content = JSONObject(body).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            Result.success("🌐 (تحليل الرؤية المجاني)

" + content.trim())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun freePollinationsImage(prompt: String): Result<Bitmap> {
        return try {
            val encoded = URLEncoder.encode(prompt, "UTF-8").replace("+", "%20")
            val url = "$FREE_IMAGE_BASE$encoded?width=1024&height=1024&model=flux&nologo=true"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12000; readTimeout = 60000
            }
            val bytes = conn.inputStream.readBytes()
            conn.disconnect()
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: return Result.failure(Exception("تعذر فك ترميز الصورة المجانية."))
            Result.success(bmp)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun offlineSmartAssistant(prompt: String): String {
        val p = prompt.lowercase()
        val hasKeyHint = "لم يتم ربط أي مفتاح مجاني بعد، أو تعذر الاتصال بالإنترنت. اذهب إلى الإعدادات ← «ربط المواقع المجانية» لربط Google Gemini أو Groq أو OpenRouter في 30 ثانية مجاناً!"
        return when {
            p.contains("مرحبا") || p.contains("السلام") || p.contains("اهلا") ->
                "أهلاً بك في AI Yemen! 🇾🇪
$hasKeyHint"
            else ->
                "⚠️ تعذر الاتصال بمزود الذكاء الاصطناعي حالياً.
$hasKeyHint"
        }
    }

    private fun scaleBitmap(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
        return Bitmap.createScaledBitmap(src, (w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1), true)
    }
}
