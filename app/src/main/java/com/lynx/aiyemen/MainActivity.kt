package com.lynx.aiyemen

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.View
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.button.MaterialButton
import com.lynx.aiyemen.databinding.ActivityMainBinding
import com.lynx.aiyemen.model.ChatMessage
import com.lynx.aiyemen.network.HuggingFaceClient
import com.lynx.aiyemen.network.ProviderConfig
import com.lynx.aiyemen.ui.ChatAdapter
import com.lynx.aiyemen.ui.HubModelAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val chatMessages = mutableListOf<ChatMessage>()
    private lateinit var chatAdapter: ChatAdapter
    private lateinit var hubAdapter: HubModelAdapter

    private var hfToken = ""
    private var hfUsername = ""
    private var hfClientId = ""
    private var pkceVerifier = ""
    private var groqKey = ""
    private var openRouterKey = ""
    private var geminiKey = ""
    private var preferredProvider = "AUTO"
    private var webSearchMode = false
    private var lastUserPrompt = ""
    private var llmModel = "Qwen/Qwen2.5-72B-Instruct"
    private var visionModel = "Qwen/Qwen2.5-VL-7B-Instruct"
    private var customSysPrompt = ""
    private var yemeniMode = true
    private var agentMode = true
    private var privacyMode = false
    private var temperature = 0.4
    private var themeMode = 0 // 0=Manus Dark, 1=AMOLED, 2=Light
    private var activePersona = "مساعد عام ذكي"

    private val pinnedModels = mutableListOf(
        "Qwen/Qwen2.5-72B-Instruct",
        "meta-llama/Llama-3.1-8B-Instruct",
        "deepseek-ai/DeepSeek-V3",
        "mistralai/Mistral-7B-Instruct-v0.3",
        "google/gemma-2-9b-it"
    )

    private var currentDocText = ""
    private var secondDocText = ""
    private var lastGeneratedBitmap: Bitmap? = null
    private var totalQueries = 0
    private var totalImages = 0
    private var totalDocs = 0

    private var recorder: MediaRecorder? = null
    private var recordedAudioFile: File? = null
    private var isRecording = false
    private var voiceAutoSpeak = false
    private var tts: TextToSpeech? = null

    private val micPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) toggleRecording(voiceAutoSpeak) else Toast.makeText(this, "يلزم إذن الميكروفون للتسجيل", Toast.LENGTH_SHORT).show()
    }

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) analyzeSelectedImage(uri)
    }

    private val pickAudioLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) transcribeAudioUri(uri)
    }

    private val pickVideoLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) analyzeSelectedVideo(uri)
    }

    private val pickDocLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadSelectedDocument(uri, isSecond = false)
    }

    private val pickDoc2Launcher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadSelectedDocument(uri, isSecond = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        loadSettings()
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) tts?.language = Locale("ar")
        }

        setupNavigation()
        setupPinnedModelsBar()
        setupChatTab()
        setupHubTab()
        setupStudioTab()
        setupDocsTab()
        setupSettingsTab()
        applyTheme()
        autoDiscoverAndAddFreeModels()
        binding.tvTokenBadge.setOnClickListener { showDirectHfConnectDialog() }
        binding.tvActiveModelHeader.setOnClickListener { showProviderSelectorDialog() }
        handleOAuthUri(intent?.data)
    }

    override fun onResume() {
        super.onResume()
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
            when {
                clip.startsWith("AIza") && clip.length > 25 && clip != geminiKey -> {
                    AlertDialog.Builder(this)
                        .setTitle("✨ تم اكتشاف مفتاح Google Gemini")
                        .setMessage("هل تريد ربط Google Gemini بهذا المفتاح مباشرةً؟")
                        .setPositiveButton("ربط الآن ✓") { _, _ ->
                            geminiKey = clip
                            binding.etGeminiKey.setText(clip)
                            saveSettings()
                            Toast.makeText(this, "✅ تم ربط Google Gemini بنجاح!", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("لاحقاً", null)
                        .show()
                }
                clip.startsWith("gsk_") && clip.length > 20 && clip != groqKey -> {
                    AlertDialog.Builder(this)
                        .setTitle("⚡ تم اكتشاف مفتاح Groq")
                        .setMessage("هل تريد ربط Groq بهذا المفتاح مباشرةً؟")
                        .setPositiveButton("ربط الآن ✓") { _, _ ->
                            groqKey = clip
                            binding.etGroqKey.setText(clip)
                            saveSettings()
                            Toast.makeText(this, "✅ تم ربط Groq بنجاح!", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("لاحقاً", null)
                        .show()
                }
                clip.startsWith("sk-or-") && clip.length > 20 && clip != openRouterKey -> {
                    AlertDialog.Builder(this)
                        .setTitle("🌐 تم اكتشاف مفتاح OpenRouter")
                        .setMessage("هل تريد ربط OpenRouter بهذا المفتاح مباشرةً؟")
                        .setPositiveButton("ربط الآن ✓") { _, _ ->
                            openRouterKey = clip
                            binding.etOpenRouterKey.setText(clip)
                            saveSettings()
                            Toast.makeText(this, "✅ تم ربط OpenRouter بنجاح!", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("لاحقاً", null)
                        .show()
                }
                clip.startsWith("hf_") && clip.length > 15 && clip != hfToken -> {
                    AlertDialog.Builder(this)
                        .setTitle("🤗 تم اكتشاف رمز Hugging Face")
                        .setMessage("هل تريد ربط حسابك مباشرةً بهذا الرمز؟")
                        .setPositiveButton("ربط الآن ✓") { _, _ -> verifyAndSaveHfToken(clip) }
                        .setNegativeButton("لاحقاً", null)
                        .show()
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleOAuthUri(intent?.data)
    }

    private fun handleOAuthUri(uri: Uri?) {
        if (uri == null || uri.scheme != "aiyemen" || uri.host != "oauth") return
        val code = uri.getQueryParameter("code")
        if (code.isNullOrBlank()) {
            val err = uri.getQueryParameter("error_description") ?: uri.getQueryParameter("error") ?: "تم إلغاء تسجيل الدخول"
            Toast.makeText(this, "❌ $err", Toast.LENGTH_LONG).show()
            return
        }
        if (hfClientId.isBlank() || pkceVerifier.isBlank()) return
        Toast.makeText(this, "⏳ جاري إكمال تسجيل الدخول بـ Hugging Face...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val tokRes = HuggingFaceClient.exchangeOAuthCode(hfClientId, code, pkceVerifier, "aiyemen://oauth")
            tokRes.onSuccess { tok ->
                verifyAndSaveHfToken(tok)
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "❌ فشل OAuth: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showDirectHfConnectDialog() {
        val options = arrayOf(
            "✨ 1. ربط Google Gemini (مجاني تماماً - موصى به)",
            "⚡ 2. ربط Groq (سريع جداً ومجاني + Whisper)",
            "🌐 3. ربط OpenRouter (نماذج :free مجانية)",
            "🤗 4. ربط Hugging Face (إنشاء Token)",
            "🔐 5. تسجيل دخول Hugging Face OAuth / لصق رمز",
            "🎛️ 6. اختيار المزود الافتراضي للدردشة"
        )
        AlertDialog.Builder(this)
            .setTitle("🔗 ربط المواقع المجانية بـ AI Yemen")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openProviderKeyGuide("Google Gemini (AI Studio)", "https://aistudio.google.com/apikey", "AIza...")
                    1 -> openProviderKeyGuide("Groq Cloud", "https://console.groq.com/keys", "gsk_...")
                    2 -> openProviderKeyGuide("OpenRouter", "https://openrouter.ai/keys", "sk-or-...")
                    3 -> openProviderKeyGuide("Hugging Face", "https://huggingface.co/settings/tokens/new?ownUserPermissions=inference.serverless.write&tokenType=fineGrained", "hf_...")
                    4 -> showHfOAuthDialog()
                    5 -> showProviderSelectorDialog()
                }
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun openProviderKeyGuide(name: String, url: String, prefixHint: String) {
        AlertDialog.Builder(this)
            .setTitle("🔑 ربط $name")
            .setMessage("1️⃣ اضغط «فتح الموقع» وسجّل بحساب Google مجاناً.
2️⃣ أنشئ مفتاح API وانسخه (يبدأ بـ $prefixHint).
3️⃣ بمجرد عودتك للتطبيق سيكتشف المفتاح تلقائياً ويربطه بضغطة واحدة!")
            .setPositiveButton("فتح الموقع 🌐") { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showHfOAuthDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 20, 40, 10) }
        val etCid = EditText(this).apply {
            hint = "Hugging Face OAuth Client ID (للدخول المباشر)"
            setText(hfClientId)
        }
        val etTok = EditText(this).apply {
            hint = "أو ألصق رمز (hf_...) مباشرة"
            setText(hfToken)
        }
        box.addView(etCid); box.addView(etTok)

        AlertDialog.Builder(this)
            .setTitle("🤗 تسجيل الدخول المباشر بحساب Hugging Face")
            .setMessage("للدخول المباشر عبر OAuth: أنشئ تطبيقاً في Hugging Face وضع Redirect URI = aiyemen://oauth وأدخل Client ID هنا، أو ألصق Token مباشرة:")
            .setView(box)
            .setPositiveButton("تسجيل الدخول بـ OAuth 🔗") { _, _ ->
                val cid = etCid.text.toString().trim()
                if (cid.isEmpty()) {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://huggingface.co/settings/applications/new")))
                    Toast.makeText(this, "أنشئ التطبيق بـ Redirect URI: aiyemen://oauth ثم ألصق Client ID", Toast.LENGTH_LONG).show()
                } else {
                    hfClientId = cid
                    getSharedPreferences("ai_yemen_prefs", MODE_PRIVATE).edit().putString("hf_client_id", cid).apply()
                    startHfOAuthLogin(cid)
                }
            }
            .setNeutralButton("حفظ الرمز (hf_)") { _, _ ->
                val tok = etTok.text.toString().trim()
                if (tok.isNotEmpty()) verifyAndSaveHfToken(tok)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun startHfOAuthLogin(clientId: String) {
        val rnd = ByteArray(32)
        java.security.SecureRandom().nextBytes(rnd)
        pkceVerifier = android.util.Base64.encodeToString(rnd, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(pkceVerifier.toByteArray(Charsets.US_ASCII))
        val challenge = android.util.Base64.encodeToString(digest, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
        getSharedPreferences("ai_yemen_prefs", MODE_PRIVATE).edit().putString("pkce_v", pkceVerifier).apply()

        val authUrl = "https://huggingface.co/oauth/authorize" +
            "?client_id=${java.net.URLEncoder.encode(clientId, "UTF-8")}" +
            "&redirect_uri=${java.net.URLEncoder.encode("aiyemen://oauth", "UTF-8")}" +
            "&response_type=code" +
            "&scope=${java.net.URLEncoder.encode("openid profile inference-api", "UTF-8")}" +
            "&code_challenge=$challenge" +
            "&code_challenge_method=S256"
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)))
    }

    private fun verifyAndSaveHfToken(tok: String) {
        if (tok.isBlank()) return
        Toast.makeText(this, "⏳ جاري التحقق من حساب Hugging Face...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = HuggingFaceClient.getWhoAmI(tok)
            res.onSuccess { user ->
                hfToken = tok
                hfUsername = user
                binding.etHfToken.setText(tok)
                if (llmModel.startsWith("free-text/")) llmModel = "Qwen/Qwen2.5-72B-Instruct"
                saveSettings()
                setupPinnedModelsBar()
                Toast.makeText(this@MainActivity, "✅ تم ربط حساب @$user بنجاح!", Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "❌ تعذر التحقق من الرمز: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun autoDiscoverAndAddFreeModels() {
        lifecycleScope.launch {
            val freeList = HuggingFaceClient.fetchFreeModels()
            var added = 0
            for (m in freeList.filter { it.id.startsWith("free-text/") }.take(4)) {
                if (!pinnedModels.contains(m.id)) {
                    pinnedModels.add(0, m.id)
                    added++
                }
            }
            if (hfToken.isBlank()) {
                val firstFree = freeList.firstOrNull { it.id.startsWith("free-text/") }?.id
                if (firstFree != null) llmModel = firstFree
            }
            if (added > 0) {
                setupPinnedModelsBar()
                updateHeaderUi()
                Toast.makeText(this@MainActivity, "🆓 تم البحث وإضافة $added نماذج مجانية تلقائياً", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            binding.tabChat.visibility = if (item.itemId == R.id.nav_chat) View.VISIBLE else View.GONE
            binding.tabHub.visibility = if (item.itemId == R.id.nav_hub) View.VISIBLE else View.GONE
            binding.tabStudio.visibility = if (item.itemId == R.id.nav_studio) View.VISIBLE else View.GONE
            binding.tabDocs.visibility = if (item.itemId == R.id.nav_docs) View.VISIBLE else View.GONE
            binding.tabSettings.visibility = if (item.itemId == R.id.nav_settings) View.VISIBLE else View.GONE
            true
        }
    }

    private fun setupPinnedModelsBar() {
        binding.layoutPinnedModels.removeAllViews()
        for (m in pinnedModels) {
            val shortName = m.substringAfter("/")
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = if (m == llmModel) "★ $shortName" else shortName
                textSize = 10f
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 86)
                lp.marginEnd = 10
                layoutParams = lp
                setOnClickListener {
                    llmModel = m
                    binding.etCustomLlmModel.setText(m)
                    saveSettings()
                    setupPinnedModelsBar()
                    Toast.makeText(this@MainActivity, "تم التبديل إلى $shortName", Toast.LENGTH_SHORT).show()
                }
            }
            binding.layoutPinnedModels.addView(btn)
        }
    }

    private fun setupChatTab() {
        chatAdapter = ChatAdapter(
            chatMessages,
            onCopy = { msg ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ai_yemen", msg.text))
                Toast.makeText(this, "تم النسخ", Toast.LENGTH_SHORT).show()
            },
            onSpeak = { msg ->
                tts?.speak(msg.text.take(800), TextToSpeech.QUEUE_FLUSH, null, "msg_tts")
            },
            onRegenerate = {
                if (lastUserPrompt.isNotBlank()) sendChatPrompt(lastUserPrompt, false)
            },
            onPreviewHtml = { msg ->
                val wv = WebView(this).apply {
                    settings.javaScriptEnabled = true
                    loadDataWithBaseURL(null, msg.text, "text/html", "UTF-8", null)
                }
                AlertDialog.Builder(this).setTitle("معاينة الكود المباشرة").setView(wv).setPositiveButton("إغلاق", null).show()
            }
        )
        binding.rvChat.layoutManager = LinearLayoutManager(this)
        binding.rvChat.adapter = chatAdapter

        if (!privacyMode && chatMessages.isEmpty()) {
            val raw = getSharedPreferences("ai_yemen_prefs", MODE_PRIVATE).getString("last_session_json", "[]") ?: "[]"
            try {
                val arr = JSONArray(raw)
                for (k in 0 until arr.length()) {
                    val o = arr.getJSONObject(k)
                    chatMessages.add(ChatMessage(o.optBoolean("u"), o.optString("s"), o.optString("t"), o.optString("m")))
                }
            } catch (_: Exception) {}
        }

        if (chatMessages.isEmpty()) {
            chatMessages.add(
                ChatMessage(
                    isUser = false,
                    sender = "🤗 AI Yemen • Manus Agent",
                    text = "أهلاً بك في AI Yemen v2.0! واجهة مانوس السلسة جاهزة مع البث المباشر للردود، مقارنة النماذج، الوكيل التنفيذي، واستوديو الصور والصوت والفيديو والمستندات."
                )
            )
            chatAdapter.notifyDataSetChanged()
        }

        binding.btnAgentMode.setOnClickListener {
            agentMode = !agentMode
            binding.btnAgentMode.text = if (agentMode) "وضع مانوس: مفعل ⚡" else "وضع مانوس: إيقاف"
            saveSettings()
        }

        binding.btnWebSearchMode.setOnClickListener {
            webSearchMode = !webSearchMode
            binding.btnWebSearchMode.text = if (webSearchMode) "بحث ويب: مفعل 🌐" else "بحث ويب: إيقاف 🔍"
        }

        binding.btnEditLastPrompt.setOnClickListener {
            if (lastUserPrompt.isNotBlank()) {
                binding.etChatInput.setText(lastUserPrompt)
                binding.etChatInput.setSelection(lastUserPrompt.length)
            }
        }

        binding.btnModelArena.setOnClickListener { showModelArenaDialog() }
        binding.btnPromptStudio.setOnClickListener { showPromptStudioDialog() }
        binding.btnPersonaPicker.setOnClickListener { showPersonaDialog() }
        binding.btnWebSummarize.setOnClickListener { showWebSummarizeDialog() }
        binding.btnExportChat.setOnClickListener { exportChatReport() }
        binding.btnSessionsMenu.setOnClickListener { showSessionsDialog() }

        binding.btnChatAttach.setOnClickListener {
            val opts = arrayOf("📄 إرفاق مستند للتحليل", "🖼️ إرفاق صورة للتحليل", "🎙️ إرفاق ملف صوتي للتفريغ", "🎬 إرفاق فيديو للتحليل")
            AlertDialog.Builder(this)
                .setTitle("إرفاق وسائط للمهمة")
                .setItems(opts) { _, idx ->
                    when (idx) {
                        0 -> { binding.bottomNav.selectedItemId = R.id.nav_docs; pickDocLauncher.launch(arrayOf("text/*", "application/json", "*/*")) }
                        1 -> { binding.bottomNav.selectedItemId = R.id.nav_studio; pickImageLauncher.launch(arrayOf("image/*")) }
                        2 -> { binding.bottomNav.selectedItemId = R.id.nav_studio; pickAudioLauncher.launch(arrayOf("audio/*")) }
                        3 -> { binding.bottomNav.selectedItemId = R.id.nav_studio; pickVideoLauncher.launch(arrayOf("video/*")) }
                    }
                }
                .show()
        }

        binding.btnVoiceChat.setOnClickListener {
            voiceAutoSpeak = true
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                toggleRecording(true)
            }
        }

        binding.btnSendChat.setOnClickListener {
            val prompt = binding.etChatInput.text.toString().trim()
            if (prompt.isEmpty()) return@setOnClickListener
            binding.etChatInput.setText("")
            sendChatPrompt(prompt, speakReply = false)
        }
    }

    private fun sendChatPrompt(prompt: String, speakReply: Boolean) {
        totalQueries++
        lastUserPrompt = prompt
        val historySnap = chatMessages.drop(1).map { it.isUser to it.text }
        chatMessages.add(ChatMessage(true, "أنت", prompt))
        chatAdapter.notifyItemInserted(chatMessages.size - 1)
        val aiMsg = ChatMessage(false, "🤗 ${llmModel.substringAfter("/")}", "⏳ جاري التفكير...")
        chatMessages.add(aiMsg)
        val aiIndex = chatMessages.size - 1
        chatAdapter.notifyItemInserted(aiIndex)
        binding.rvChat.scrollToPosition(aiIndex)

        binding.progressChat.visibility = View.VISIBLE
        val sys = buildSystemPrompt()
        val startMs = System.currentTimeMillis()

        lifecycleScope.launch {
            if (agentMode) {
                binding.tvAgentSteps.visibility = View.VISIBLE
                binding.tvAgentSteps.text = "⚡ خطوة 1/3: فهم المهمة وتحليل السياق ($activePersona)..."
                delay(250)
                binding.tvAgentSteps.text = "⚡ خطوة 2/3: استدعاء نموذج $llmModel وبث الإجابة..."
            }
            val augmentedPrompt = if (webSearchMode) {
                if (agentMode) binding.tvAgentSteps.text = "🌐 خطوة 1.5/3: جلب معلومات محدثة من الويب..."
                val webCtx = HuggingFaceClient.searchWebDuckDuckGo(prompt)
                if (webCtx.isNotBlank()) "$prompt\n\n[معلومات محدثة من الويب:]\n$webCtx" else prompt
            } else prompt
            val res = HuggingFaceClient.chatStream(hfToken, llmModel, sys, augmentedPrompt, temperature, historySnap, groqKey, openRouterKey, geminiKey, preferredProvider) { partial ->
                aiMsg.text = partial
                chatAdapter.notifyItemChanged(aiIndex)
                binding.rvChat.scrollToPosition(aiIndex)
            }
            binding.progressChat.visibility = View.GONE
            if (agentMode) {
                binding.tvAgentSteps.text = "✅ خطوة 3/3: اكتملت المهمة بنجاح"
            }
            val elapsed = System.currentTimeMillis() - startMs
            val finalBody = res.getOrElse { "❌ ${it.message}" }
            val words = finalBody.split(Regex("\\s+")).count { it.isNotEmpty() }
            aiMsg.text = finalBody
            aiMsg.meta = "${elapsed}ms • ~$words كلمة"
            chatAdapter.notifyItemChanged(aiIndex)
            if (!privacyMode) saveCurrentSessionAuto()
            if (speakReply && res.isSuccess) {
                tts?.speak(finalBody.take(700), TextToSpeech.QUEUE_FLUSH, null, "voice_reply")
            }
            if (agentMode) {
                delay(1500)
                binding.tvAgentSteps.visibility = View.GONE
            }
        }
    }

    private fun buildSystemPrompt(): String {
        val base = if (customSysPrompt.isNotBlank()) customSysPrompt
        else if (yemeniMode) "أنت وكيل AI Yemen الذكي المتصل بنماذج Hugging Face. شخصيتك: $activePersona. قدّم إجابات دقيقة ومنظمة وواضحة بالعربية."
        else "You are AI Yemen ($activePersona). Provide clear, accurate, structured answers."
        val memNote = getSharedPreferences("ai_yemen_prefs", MODE_PRIVATE).getString("long_term_memory", "") ?: ""
        val withMem = if (memNote.isNotBlank()) "$base\n[ذاكرة دائمة عن المستخدم:] $memNote" else base
        return if (agentMode) "$withMem قسّم الإجابات المعقدة إلى خطوات واضحة وعملية." else withMem
    }

    private fun showModelArenaDialog() {
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 20, 40, 10) }
        val etPrompt = EditText(this).apply { hint = "اكتب سؤالاً لمقارنة نموذجين..." }
        val etModelA = EditText(this).apply { setText(llmModel) }
        val etModelB = EditText(this).apply { setText(pinnedModels.getOrElse(1) { "meta-llama/Llama-3.1-8B-Instruct" }) }
        container.addView(etPrompt); container.addView(etModelA); container.addView(etModelB)

        AlertDialog.Builder(this)
            .setTitle("⚔️ مقارنة نموذجين (Model Arena)")
            .setView(container)
            .setPositiveButton("تشغيل المقارنة") { _, _ ->
                val q = etPrompt.text.toString().trim().ifEmpty { "لخّص فوائد الذكاء الاصطناعي مفتوح المصدر في 3 نقاط." }
                val mA = etModelA.text.toString().trim()
                val mB = etModelB.text.toString().trim()
                Toast.makeText(this, "جاري استدعاء النموذجين معاً...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    val t0 = System.currentTimeMillis()
                    val dA = async { HuggingFaceClient.chat(hfToken, mA, buildSystemPrompt(), q, temperature, groqKey, openRouterKey, geminiKey, preferredProvider) }
                    val dB = async { HuggingFaceClient.chat(hfToken, mB, buildSystemPrompt(), q, temperature, groqKey, openRouterKey, geminiKey, preferredProvider) }
                    val rA = dA.await().getOrElse { "❌ ${it.message}" }
                    val rB = dB.await().getOrElse { "❌ ${it.message}" }
                    val dt = System.currentTimeMillis() - t0
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("⚔️ نتيجة المقارنة (${dt}ms)")
                        .setMessage("🔵 $mA:\n$rA\n\n🟢 $mB:\n$rB")
                        .setPositiveButton("إغلاق", null)
                        .show()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showPromptStudioDialog() {
        val titles = arrayOf(
            "🇾🇪 صياغة باللهجة اليمنية الأصيلة",
            "🔍 تحليل معمق واستنتاجات",
            "💻 كتابة كود نظيف ومشروح",
            "💼 خطة مشروع وتجارة إلكترونية",
            "📜 تدقيق عقد وكشف المخاطر",
            "🌐 ترجمة احترافية ثنائية اللغة"
        )
        val prompts = arrayOf(
            "أجب باللهجة اليمنية الأصيلة بأسلوب سلس ومرتب عن: ",
            "حلل الموضوع التالي تحليلاً معمقاً مع الإيجابيات والسلبيات والتوصيات: ",
            "اكتب كوداً كاملاً واحترافياً مع شرح كل جزء لـ: ",
            "ضع خطة عمل وتجارة إلكترونية متكاملة مع التسويق والميزانية لـ: ",
            "راجع هذا النص/العقد واستخرج الثغرات القانونية والتوصيات: ",
            "ترجم النص التالي باحترافية مع الحفاظ على المعنى والأسلوب: "
        )
        AlertDialog.Builder(this)
            .setTitle("✨ مكتبة قوالب Prompts")
            .setItems(titles) { _, i ->
                binding.etChatInput.setText(prompts[i])
                binding.etChatInput.setSelection(binding.etChatInput.text.length)
            }
            .show()
    }

    private fun showPersonaDialog() {
        val personas = arrayOf("مساعد عام ذكي", "مبرمج ومهندس برمجيات", "مستشار أعمال وتسويق", "معلم وأستاذ جامعي", "محلل بيانات وأمن سيبراني", "أديب وشاعر يمني")
        AlertDialog.Builder(this)
            .setTitle("🎭 اختر شخصية AI Yemen")
            .setItems(personas) { _, i ->
                activePersona = personas[i]
                updateHeaderUi()
                Toast.makeText(this, "الشخصية النشطة: $activePersona", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showWebSummarizeDialog() {
        val et = EditText(this).apply { hint = "https://example.com/article" }
        AlertDialog.Builder(this)
            .setTitle("🌐 تلخيص وترجمة رابط ويب")
            .setView(et)
            .setPositiveButton("جلب وتلخيص") { _, _ ->
                val url = et.text.toString().trim()
                if (url.isEmpty()) return@setPositiveButton
                Toast.makeText(this, "جاري جلب الصفحة...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    val pageText = HuggingFaceClient.fetchUrlText(url)
                    if (pageText.isBlank()) {
                        Toast.makeText(this@MainActivity, "تعذر قراءة محتوى الرابط", Toast.LENGTH_SHORT).show()
                    } else {
                        sendChatPrompt("لخّص وترجم محتوى صفحة الويب التالية بالعربية في نقاط واضحة:\n$pageText", false)
                    }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun exportChatReport() {
        if (chatMessages.isEmpty()) return
        val sb = StringBuilder("# تقرير جلسة AI Yemen\n\n")
        for (m in chatMessages) {
            sb.append("### ").append(m.sender).append("\n").append(m.text).append("\n\n")
        }
        val out = File(cacheDir, "ai_yemen_report_${System.currentTimeMillis()}.md")
        out.writeText(sb.toString(), Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", out)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "تصدير التقرير"))
    }

    private fun saveCurrentSessionAuto() {
        val prefs = getSharedPreferences("ai_yemen_prefs", MODE_PRIVATE)
        val arr = JSONArray()
        for (m in chatMessages.takeLast(500)) {
            arr.put(JSONObject().put("u", m.isUser).put("s", m.sender).put("t", m.text).put("m", m.meta))
        }
        prefs.edit().putString("last_session_json", arr.toString()).apply()
    }

    private fun showSessionsDialog() {
        val opts = arrayOf("🆕 محادثة جديدة", "💾 حفظ الجلسة الحالية", "📂 استعادة الجلسة المحفوظة")
        AlertDialog.Builder(this)
            .setTitle("📂 إدارة الجلسات")
            .setItems(opts) { _, i ->
                when (i) {
                    0 -> { chatMessages.clear(); chatAdapter.notifyDataSetChanged() }
                    1 -> { saveCurrentSessionAuto(); Toast.makeText(this, "تم حفظ الجلسة", Toast.LENGTH_SHORT).show() }
                    2 -> {
                        val raw = getSharedPreferences("ai_yemen_prefs", MODE_PRIVATE).getString("last_session_json", "[]") ?: "[]"
                        val arr = JSONArray(raw)
                        chatMessages.clear()
                        for (k in 0 until arr.length()) {
                            val o = arr.getJSONObject(k)
                            chatMessages.add(ChatMessage(o.optBoolean("u"), o.optString("s"), o.optString("t"), o.optString("m")))
                        }
                        chatAdapter.notifyDataSetChanged()
                    }
                }
            }
            .show()
    }

    private fun setupHubTab() {
        hubAdapter = HubModelAdapter { model ->
            when {
                model.task.contains("text-to-image", true) -> {
                    binding.etImageModel.setText(model.id)
                    binding.bottomNav.selectedItemId = R.id.nav_studio
                    Toast.makeText(this, "تم تعيين ${model.id} لتوليد الصور", Toast.LENGTH_SHORT).show()
                }
                model.task.contains("image-text", true) || model.task.contains("visual", true) -> {
                    visionModel = model.id
                    binding.etVisionModel.setText(model.id)
                    saveSettings()
                    binding.bottomNav.selectedItemId = R.id.nav_studio
                    Toast.makeText(this, "تم تعيين ${model.id} للرؤية", Toast.LENGTH_SHORT).show()
                }
                model.task.contains("text-to-video", true) -> {
                    binding.etVideoModel.setText(model.id)
                    binding.bottomNav.selectedItemId = R.id.nav_studio
                    Toast.makeText(this, "تم تعيين ${model.id} للفيديو", Toast.LENGTH_SHORT).show()
                }
                model.id.startsWith("Comfy-Org/", true) || (model.task == "general" && !model.id.contains("Instruct", true) && !model.id.contains("Chat", true)) -> {
                    AlertDialog.Builder(this)
                        .setTitle("⚠️ تنبيه نوع النموذج")
                        .setMessage("المستودع ${model.id} عبارة عن ملفات أوزان/ComfyUI وليس نموذج دردشة سحابية مباشرة.\n\nاستخدم فلتر «نصوص LLM» لاختيار نماذج الدردشة مثل Qwen أو Llama أو DeepSeek.")
                        .setPositiveButton("فتح في المتصفح") { _, _ ->
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://huggingface.co/${model.id}")))
                        }
                        .setNegativeButton("حسناً", null)
                        .show()
                }
                else -> {
                    llmModel = model.id
                    if (!pinnedModels.contains(model.id)) {
                        pinnedModels.add(0, model.id)
                        if (pinnedModels.size > 6) pinnedModels.removeLast()
                    }
                    binding.etCustomLlmModel.setText(model.id)
                    saveSettings()
                    setupPinnedModelsBar()
                    binding.bottomNav.selectedItemId = R.id.nav_chat
                    Toast.makeText(this, "تم التبديل وتثبيت ${model.id}", Toast.LENGTH_SHORT).show()
                }
            }
        }
        binding.rvHubModels.layoutManager = LinearLayoutManager(this)
        binding.rvHubModels.adapter = hubAdapter

        var currentTask = "FREE"
        fun runHubSearch() {
            binding.progressHub.visibility = View.VISIBLE
            lifecycleScope.launch {
                val q = binding.etHubSearch.text.toString()
                val list = if (currentTask == "FREE") {
                    HuggingFaceClient.fetchFreeModels(q)
                } else {
                    HuggingFaceClient.searchModels(q, currentTask)
                }
                binding.progressHub.visibility = View.GONE
                hubAdapter.submit(list)
            }
        }

        binding.btnHubSearch.setOnClickListener { runHubSearch() }
        binding.chipGroupHubTask.setOnCheckedStateChangeListener { _, checkedIds ->
            currentTask = when (checkedIds.firstOrNull()) {
                R.id.chipHubFree -> "FREE"
                R.id.chipHubText -> "text-generation"
                R.id.chipHubImage -> "text-to-image"
                R.id.chipHubVision -> "image-text-to-text"
                R.id.chipHubAudio -> "automatic-speech-recognition"
                R.id.chipHubVideo -> "text-to-video"
                else -> "ALL"
            }
            runHubSearch()
        }
        runHubSearch()
    }

    private fun setupStudioTab() {
        binding.btnGenerateImage.setOnClickListener {
            val rawPrompt = binding.etImagePrompt.text.toString().trim()
            val model = binding.etImageModel.text.toString().trim().ifEmpty { "black-forest-labs/FLUX.1-schnell" }
            if (rawPrompt.isEmpty()) {
                Toast.makeText(this, "اكتب وصف الصورة أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.tvStudioResult.text = "🎨 جاري تحسين الوصف وتوليد الصورة عبر $model..."
            lifecycleScope.launch {
                val finalPrompt = if (hfToken.isNotBlank() && rawPrompt.any { it in '؀'..'ۿ' }) {
                    HuggingFaceClient.chat(
                        hfToken, llmModel, "Translate and enhance this image description into a concise, detailed English prompt for FLUX/Stable Diffusion. Output prompt only.", rawPrompt,
                        0.5
                    , groqKey, openRouterKey, geminiKey, preferredProvider).getOrDefault(rawPrompt)
                } else rawPrompt

                val res = HuggingFaceClient.generateImage(hfToken, model, finalPrompt)
                res.onSuccess { bmp ->
                    totalImages++
                    lastGeneratedBitmap = bmp
                    binding.ivStudioPreview.setImageBitmap(bmp)
                    binding.ivStudioPreview.visibility = View.VISIBLE
                    binding.btnShareImage.visibility = View.VISIBLE
                    binding.tvStudioResult.text = "✅ تم توليد الصورة بنجاح عبر $model\nالوصف المحسّن: $finalPrompt"
                }.onFailure { err ->
                    binding.tvStudioResult.text = "❌ ${err.message}"
                }
            }
        }

        binding.btnShareImage.setOnClickListener {
            val bmp = lastGeneratedBitmap ?: return@setOnClickListener
            val outFile = File(cacheDir, "ai_yemen_${System.currentTimeMillis()}.png")
            FileOutputStream(outFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "مشاركة الصورة"))
        }

        binding.btnAnalyzeImage.setOnClickListener { pickImageLauncher.launch(arrayOf("image/*")) }

        binding.btnRecordAudio.setOnClickListener {
            voiceAutoSpeak = false
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                toggleRecording(false)
            }
        }

        binding.btnPickAudio.setOnClickListener { pickAudioLauncher.launch(arrayOf("audio/*")) }

        binding.btnSpeakText.setOnClickListener {
            val text = binding.etTtsInput.text.toString().trim()
            if (text.isEmpty()) return@setOnClickListener
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ai_yemen_tts")
            binding.tvStudioResult.text = "🔊 يتم نطق النص صوتياً..."
        }

        binding.btnSaveTtsAudio.setOnClickListener {
            val text = binding.etTtsInput.text.toString().trim()
            if (text.isEmpty()) return@setOnClickListener
            val outWav = File(cacheDir, "ai_yemen_voice_${System.currentTimeMillis()}.wav")
            tts?.synthesizeToFile(text, null, outWav, "wav_export")
            binding.tvStudioResult.text = "🎵 جاري تجهيز ملف الصوت للمشاركة..."
            lifecycleScope.launch {
                delay(1200)
                if (outWav.exists() && outWav.length() > 0) {
                    val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", outWav)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "audio/wav"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "مشاركة الملف الصوتي"))
                } else {
                    Toast.makeText(this@MainActivity, "تعذر تصدير الصوت", Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.btnAnalyzeVideo.setOnClickListener { pickVideoLauncher.launch(arrayOf("video/*")) }

        binding.btnGenerateVideo.setOnClickListener {
            val prompt = binding.etVideoPrompt.text.toString().trim()
            val model = binding.etVideoModel.text.toString().trim()
            if (prompt.isEmpty() || model.isEmpty()) return@setOnClickListener
            binding.tvStudioResult.text = "🎬 جاري توليد الفيديو عبر $model..."
            lifecycleScope.launch {
                val res = HuggingFaceClient.generateVideoBytes(hfToken, model, prompt)
                res.onSuccess { bytes ->
                    val vf = File(cacheDir, "ai_yemen_video_${System.currentTimeMillis()}.mp4")
                    vf.writeBytes(bytes)
                    binding.videoPreview.setVideoPath(vf.absolutePath)
                    binding.videoPreview.visibility = View.VISIBLE
                    binding.videoPreview.start()
                    binding.tvStudioResult.text = "✅ تم توليد الفيديو بنجاح!"
                }.onFailure { err ->
                    binding.tvStudioResult.text = "❌ ${err.message}"
                }
            }
        }
    }

    private fun analyzeSelectedImage(uri: Uri) {
        binding.tvStudioResult.text = "👁️ جاري تحليل الصورة عبر $visionModel..."
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } }
            if (bmp == null) { binding.tvStudioResult.text = "❌ تعذر قراءة الصورة"; return@launch }
            lastGeneratedBitmap = bmp
            binding.ivStudioPreview.setImageBitmap(bmp)
            binding.ivStudioPreview.visibility = View.VISIBLE
            val q = binding.etImagePrompt.text.toString().trim().ifEmpty { "صف هذه الصورة وحلل تفاصيلها بدقة باللغة العربية." }
            val res = HuggingFaceClient.analyzeImagesWithVision(hfToken, visionModel, listOf(bmp), q)
            binding.tvStudioResult.text = res.getOrElse { "❌ ${it.message}" }
        }
    }

    private fun analyzeSelectedVideo(uri: Uri) {
        binding.tvStudioResult.text = "🎞️ جاري استخراج إطارات الفيديو وتحليلها بالذكاء الاصطناعي..."
        binding.videoPreview.setVideoURI(uri)
        binding.videoPreview.visibility = View.VISIBLE
        binding.videoPreview.start()
        lifecycleScope.launch {
            val frames = withContext(Dispatchers.IO) {
                val list = mutableListOf<Bitmap>()
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(this@MainActivity, uri)
                    val durMs = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 4000L).coerceAtLeast(1000L)
                    for (p in listOf(0.1, 0.35, 0.65, 0.9)) {
                        mmr.getFrameAtTime((durMs * 1000L * p).toLong())?.let { list.add(it) }
                    }
                } catch (_: Exception) {
                } finally { try { mmr.release() } catch (_: Exception) {} }
                list
            }
            if (frames.isEmpty()) { binding.tvStudioResult.text = "❌ تعذر استخراج إطارات من الفيديو."; return@launch }
            val res = HuggingFaceClient.analyzeImagesWithVision(hfToken, visionModel, frames, "هذه 4 إطارات متسلسلة من فيديو واحد. حلل محتوى الفيديو بالتفصيل ولخّصه بالعربية.")
            binding.tvStudioResult.text = res.getOrElse { "❌ ${it.message}" }
        }
    }

    private fun toggleRecording(autoSendChat: Boolean) {
        if (!isRecording) {
            val out = File(cacheDir, "voice_${System.currentTimeMillis()}.m4a")
            recordedAudioFile = out
            recorder = MediaRecorder().apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(out.absolutePath)
                prepare()
                start()
            }
            isRecording = true
            binding.btnRecordAudio.text = "إيقاف وتفريغ ⏹️"
            binding.btnVoiceChat.text = "⏹️"
            Toast.makeText(this, "🎙️ جاري التسجيل...", Toast.LENGTH_SHORT).show()
        } else {
            try { recorder?.stop(); recorder?.release() } catch (_: Exception) {}
            recorder = null
            isRecording = false
            binding.btnRecordAudio.text = "تسجيل وتفريغ 🎙️"
            binding.btnVoiceChat.text = "🎙️"
            val file = recordedAudioFile ?: return
            binding.tvStudioResult.text = "⏳ جاري تفريغ الصوت عبر openai/whisper-large-v3..."
            lifecycleScope.launch {
                val res = HuggingFaceClient.transcribeAudio(hfToken, "openai/whisper-large-v3", file.readBytes(), "audio/mp4")
                res.onSuccess { transcript ->
                    binding.tvStudioResult.text = "📝 التفريغ:\n$transcript"
                    if (autoSendChat && transcript.isNotBlank()) {
                        sendChatPrompt(transcript, speakReply = true)
                    }
                }.onFailure { err ->
                    binding.tvStudioResult.text = "❌ ${err.message}"
                }
            }
        }
    }

    private fun transcribeAudioUri(uri: Uri) {
        binding.tvStudioResult.text = "⏳ جاري تفريغ الملف الصوتي..."
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) { contentResolver.openInputStream(uri)?.use { it.readBytes() } }
            if (bytes == null) { binding.tvStudioResult.text = "❌ تعذر قراءة الملف الصوتي"; return@launch }
            val res = HuggingFaceClient.transcribeAudio(hfToken, "openai/whisper-large-v3", bytes, "audio/mpeg")
            binding.tvStudioResult.text = res.getOrElse { "❌ ${it.message}" }
        }
    }

    private fun setupDocsTab() {
        binding.btnPickDocument.setOnClickListener { pickDocLauncher.launch(arrayOf("text/*", "application/json", "application/xml", "*/*")) }
        binding.btnPickDocument2.setOnClickListener { pickDoc2Launcher.launch(arrayOf("text/*", "application/json", "application/xml", "*/*")) }
        binding.btnDocSummarize.setOnClickListener { runDocTask("لخّص هذا المستند في نقاط واضحة ومرتبة بالعربية:") }
        binding.btnDocAnalyze.setOnClickListener { runDocTask("حلل محتوى هذا المستند، واستخرج أهم الحقائق والملاحظات والتوصيات:") }
        binding.btnDocAsk.setOnClickListener {
            val q = binding.etDocQuestion.text.toString().trim().ifEmpty { "ما الفكرة الرئيسية في هذا المستند؟" }
            runDocTask(q)
        }
        binding.btnDocCompare.setOnClickListener {
            if (currentDocText.isBlank() || secondDocText.isBlank()) {
                Toast.makeText(this, "اختر مستند 1 ومستند 2 أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.tvDocResult.text = "⚖️ جاري مقارنة المستندين..."
            lifecycleScope.launch {
                val res = HuggingFaceClient.chat(
                    hfToken, llmModel, "أنت محلل مستندات خبير.", "قارن بين المستند الأول والمستند الثاني وحدد الفروقات والتغييرات والمخاطر بالعربية:\n\n--- مستند 1 ---\n$currentDocText\n\n--- مستند 2 ---\n$secondDocText", temperature
                , groqKey, openRouterKey, geminiKey, preferredProvider)
                binding.tvDocResult.text = res.getOrElse { "❌ ${it.message}" }
            }
        }
        binding.btnDocCsv.setOnClickListener {
            runDocTask("حوّل المعلومات والبيانات في هذا المستند إلى صيغة CSV نظيفة بأعمدة واضحة بدون شرح إضافي:")
        }
        binding.btnDocQuiz.setOnClickListener {
            runDocTask("أنشئ 5 بطاقات مراجعة وأسئلة اختبار (سؤال وجواب) من محتوى هذا المستند بالعربية:")
        }
    }

    private fun loadSelectedDocument(uri: Uri, isSecond: Boolean) {
        lifecycleScope.launch {
            val rawText = withContext(Dispatchers.IO) {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                val head = String(bytes.take(5).toByteArray(), Charsets.US_ASCII)
                if (head.startsWith("%PDF")) {
                    val ascii = String(bytes, Charsets.ISO_8859_1)
                    val matches = Regex("\\(([^()]{3,160})\\)").findAll(ascii).map { it.groupValues[1] }.joinToString(" ")
                    matches.ifBlank { String(bytes, Charsets.UTF_8) }
                } else {
                    String(bytes, Charsets.UTF_8)
                }
            }
            val cleaned = rawText.replace(Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]"), " ").take(10000)
            if (isSecond) {
                secondDocText = cleaned
                Toast.makeText(this@MainActivity, "تم تحميل المستند الثاني للمقارنة", Toast.LENGTH_SHORT).show()
            } else {
                totalDocs++
                currentDocText = cleaned
                val lines = cleaned.lines().size
                val words = cleaned.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
                binding.tvDocInfo.text = "مستند 1: $lines سطر • $words كلمة"
                binding.tvDocResult.text = currentDocText.take(600) + if (currentDocText.length > 600) "\n..." else ""
            }
        }
    }

    private fun runDocTask(instruction: String) {
        if (currentDocText.isBlank()) { Toast.makeText(this, "اختر مستنداً أولاً", Toast.LENGTH_SHORT).show(); return }
        binding.tvDocResult.text = "⏳ جاري معالجة المستند..."
        lifecycleScope.launch {
            val res = HuggingFaceClient.chat(
                hfToken, llmModel, "أنت محلل مستندات خبير. أجب بالعربية بدقة.", "$instruction\n\n--- محتوى المستند ---\n$currentDocText", temperature
            , groqKey, openRouterKey, geminiKey, preferredProvider)
            binding.tvDocResult.text = res.getOrElse { "❌ ${it.message}" }
        }
    }

    private fun setupSettingsTab() {
        binding.etHfToken.setText(hfToken)
        binding.etGeminiKey.setText(geminiKey)
        binding.etGroqKey.setText(groqKey)
        binding.etOpenRouterKey.setText(openRouterKey)
        binding.etCustomLlmModel.setText(llmModel)
        binding.etVisionModel.setText(visionModel)
        binding.etCustomSystemPrompt.setText(customSysPrompt)
        binding.switchYemeniMode.isChecked = yemeniMode
        binding.switchPrivacyMode.isChecked = privacyMode
        binding.seekTemperature.progress = (temperature * 10).toInt().coerceIn(0, 10)
        binding.tvTempLabel.text = "درجة الإبداع (Temperature): $temperature"

        binding.seekTemperature.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, f: Boolean) {
                temperature = p / 10.0
                binding.tvTempLabel.text = "درجة الإبداع (Temperature): $temperature"
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })

        binding.btnDirectHfConnect.setOnClickListener { showDirectHfConnectDialog() }

        binding.btnSaveSettings.setOnClickListener {
            hfToken = binding.etHfToken.text.toString().trim()
            geminiKey = binding.etGeminiKey.text.toString().trim()
            groqKey = binding.etGroqKey.text.toString().trim()
            openRouterKey = binding.etOpenRouterKey.text.toString().trim()
            llmModel = binding.etCustomLlmModel.text.toString().trim().ifEmpty { "Qwen/Qwen2.5-72B-Instruct" }
            visionModel = binding.etVisionModel.text.toString().trim().ifEmpty { "Qwen/Qwen2.5-VL-7B-Instruct" }
            customSysPrompt = binding.etCustomSystemPrompt.text.toString().trim()
            yemeniMode = binding.switchYemeniMode.isChecked
            privacyMode = binding.switchPrivacyMode.isChecked
            saveSettings()
            setupPinnedModelsBar()
            Toast.makeText(this, "تم حفظ الإعدادات", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestHfConnection.setOnClickListener {
            geminiKey = binding.etGeminiKey.text.toString().trim()
            geminiKey = binding.etGeminiKey.text.toString().trim()
            groqKey = binding.etGroqKey.text.toString().trim()
            openRouterKey = binding.etOpenRouterKey.text.toString().trim()
            hfToken = binding.etHfToken.text.toString().trim()
            llmModel = binding.etCustomLlmModel.text.toString().trim().ifEmpty { "Qwen/Qwen2.5-72B-Instruct" }
            saveSettings()
            Toast.makeText(this, "⏳ جاري فحص جميع المواقع...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val report = HuggingFaceClient.testAllProviders(ProviderConfig(preferredProvider, hfToken, geminiKey, groqKey, openRouterKey))
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("🔗 حالة الاتصال بالمواقع")
                    .setMessage(report)
                    .setPositiveButton("حسناً", null)
                    .show()
            }
        }

        binding.btnThemeCycle.setOnClickListener {
            themeMode = (themeMode + 1) % 3
            applyTheme()
            saveSettings()
        }

        binding.btnUsageStats.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("📊 إحصائيات استخدام AI Yemen")
                .setMessage("• عدد الاستفسارات: $totalQueries\n• الصور المولدة: $totalImages\n• المستندات المحللة: $totalDocs\n• النموذج النشط: $llmModel")
                .setPositiveButton("حسناً", null)
                .show()
        }

        binding.btnClearChat.setOnClickListener {
            chatMessages.clear()
            chatAdapter.notifyDataSetChanged()
            Toast.makeText(this, "تم مسح المحادثة", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyTheme() {
        when (themeMode) {
            1 -> binding.rootContainer.setBackgroundColor(Color.parseColor("#000000")) // AMOLED
            2 -> binding.rootContainer.setBackgroundColor(Color.parseColor("#131C2E")) // Deep Slate
            else -> binding.rootContainer.setBackgroundColor(Color.parseColor("#070B14")) // Manus Dark
        }
    }

    private fun loadSettings() {
        val p = getSharedPreferences("ai_yemen_prefs", MODE_PRIVATE)
        hfToken = p.getString("hf_token", "") ?: ""
        hfUsername = p.getString("hf_user", "") ?: ""
        hfClientId = p.getString("hf_client_id", "") ?: ""
        pkceVerifier = p.getString("pkce_v", "") ?: ""
        groqKey = p.getString("groq_key", "") ?: ""
        openRouterKey = p.getString("or_key", "") ?: ""
        llmModel = p.getString("llm_model", "Qwen/Qwen2.5-72B-Instruct") ?: "Qwen/Qwen2.5-72B-Instruct"
        visionModel = p.getString("vision_model", "Qwen/Qwen2.5-VL-7B-Instruct") ?: "Qwen/Qwen2.5-VL-7B-Instruct"
        customSysPrompt = p.getString("sys_prompt", "") ?: ""
        yemeniMode = p.getBoolean("yemeni_mode", true)
        agentMode = p.getBoolean("agent_mode", true)
        privacyMode = p.getBoolean("privacy_mode", false)
        themeMode = p.getInt("theme_mode", 0)
        updateHeaderUi()
    }

    private fun saveSettings() {
        getSharedPreferences("ai_yemen_prefs", MODE_PRIVATE).edit()
            .putString("hf_token", hfToken)
            .putString("hf_user", hfUsername)
            .putString("groq_key", groqKey)
            .putString("or_key", openRouterKey)
            .putString("gemini_key", geminiKey)
            .putString("pref_provider", preferredProvider)
            .putString("llm_model", llmModel)
            .putString("vision_model", visionModel)
            .putString("sys_prompt", customSysPrompt)
            .putBoolean("yemeni_mode", yemeniMode)
            .putBoolean("agent_mode", agentMode)
            .putBoolean("privacy_mode", privacyMode)
            .putInt("theme_mode", themeMode)
            .apply()
        updateHeaderUi()
    }

    private fun updateHeaderUi() {
        val provLabel = when (preferredProvider) {
            "GEMINI" -> "Gemini"
            "GROQ" -> "Groq"
            "OPENROUTER" -> "OpenRouter"
            "HF" -> "HF"
            "POLLINATIONS" -> "Free"
            else -> "تلقائي"
        }
        binding.tvActiveModelHeader.text = "[$provLabel] $llmModel • $activePersona"
        val connectedCount = listOf(geminiKey, groqKey, openRouterKey, hfToken).count { it.isNotBlank() }
        binding.tvTokenBadge.text = if (connectedCount > 0) "متصل ($connectedCount) ✓" else "ربط مجاني 🔗"
    }

    private fun showProviderSelectorDialog() {
        val keys = arrayOf("AUTO", "GEMINI", "GROQ", "OPENROUTER", "HF", "POLLINATIONS")
        val labels = arrayOf(
            "⚡ تلقائي ذكي (يجرب كل المواقع المتاحة)",
            "✨ Google Gemini (AI Studio - مجاني)",
            "⚡ Groq (سريع جداً - مجاني)",
            "🌐 OpenRouter (:free - مجاني)",
            "🤗 Hugging Face (رمز / OAuth)",
            "🆓 Pollinations (بدون مفتاح)"
        )
        val idx = keys.indexOf(preferredProvider).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("اختر مزود الذكاء الاصطناعي")
            .setSingleChoiceItems(labels, idx) { d, which ->
                preferredProvider = keys[which]
                saveSettings()
                d.dismiss()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}
