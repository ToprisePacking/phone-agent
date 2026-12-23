package com.phoneagent.app

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var keyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var baseInput: EditText
    private lateinit var goalInput: EditText
    private lateinit var logView: TextView
    private lateinit var rbDeepseek: RadioButton
    private lateinit var rbOpenai: RadioButton
    private lateinit var providerGroup: RadioGroup
    private lateinit var voiceBtn: Button
    private lateinit var voiceStatus: TextView
    private lateinit var asrBaseInput: EditText
    private lateinit var asrKeyInput: EditText
    private lateinit var asrModelInput: EditText

    private var voiceMode = 0 // 0=空闲 1=录音（ASR 接口） 2=系统语音识别
    private var audioRecord: AudioRecord? = null
    @Volatile
    private var recording = false
    private val pcmBuf = ByteArrayOutputStream()
    private var speechRecognizer: SpeechRecognizer? = null

    private val ui = Handler(Looper.getMainLooper())

    private val logListener = object : AgentLog.Listener {
        override fun onLog(line: String) {
            ui.post { logView.append(line + "\n") }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        loadPrefs()
        AgentLog.listener = logListener
        logView.text = AgentLog.all()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        recording = false
        try {
            audioRecord?.release()
        } catch (_: Throwable) {
        }
        try {
            speechRecognizer?.destroy()
        } catch (_: Throwable) {
        }
        if (AgentLog.listener === logListener) AgentLog.listener = null
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun topMargin(v: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(v)
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(0xFFFFFFFF.toInt())
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), 0xFFE5E7EB.toInt())
        }
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }

    private fun label(t: String): TextView = TextView(this).apply {
        text = t
        textSize = 12f
        setTextColor(0xFF6B7280.toInt())
    }

    private fun input(hint: String): EditText = EditText(this).apply {
        this.hint = hint
        textSize = 14f
        setTextColor(0xFF111827.toInt())
        setHintTextColor(0xFF9CA3AF.toInt())
        background = GradientDrawable().apply {
            setColor(0xFFF3F4F6.toInt())
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), 0xFFE5E7EB.toInt())
        }
        setPadding(dp(10), dp(9), dp(10), dp(9))
        isSingleLine = false
    }

    private fun button(t: String, primary: Boolean = false): Button = Button(this).apply {
        text = t
        textSize = 14f
        isAllCaps = false
        setTextColor(if (primary) 0xFFFFFFFF.toInt() else 0xFF111827.toInt())
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            if (primary) {
                setColor(0xFF2563EB.toInt())
            } else {
                setColor(0xFFFFFFFF.toInt())
                setStroke(dp(1), 0xFFD1D5DB.toInt())
            }
        }
        stateListAnimator = null
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }

    private fun buildUi() {
        val scroll = ScrollView(this)
        scroll.setBackgroundColor(0xFFF5F6F8.toInt())
        scroll.isFillViewport = true
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(20), dp(16), dp(28))
        scroll.addView(
            root,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        setContentView(scroll)

        val title = TextView(this).apply {
            text = "替你点"
            textSize = 26f
            setTextColor(0xFF111827.toInt())
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(title)

        val sub = TextView(this).apply {
            text = "填自己的 Key，让手机替你操作。v0.1.0 内测版"
            textSize = 13f
            setTextColor(0xFF6B7280.toInt())
        }
        root.addView(sub, topMargin(4))

        // 1. 无障碍
        val card1 = card()
        root.addView(card1, topMargin(16))
        card1.addView(label("第 1 步 · 开启无障碍服务"))

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFFDC2626.toInt())
            setPadding(0, dp(6), 0, 0)
        }
        card1.addView(statusText)

        val openAcc = button("去开启无障碍")
        openAcc.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                toast("在列表里找到「替你点 · 自动操作」并打开")
            } catch (_: Throwable) {
                toast("打不开无障碍设置，请到系统设置里手动打开")
            }
        }
        card1.addView(openAcc, topMargin(10))

        val accTip = TextView(this).apply {
            text = "打开后回到这里，状态会变成“已开启”。手机重启后可能需要重新打开。"
            textSize = 12f
            setTextColor(0xFF6B7280.toInt())
        }
        card1.addView(accTip, topMargin(8))

        // 2. 模型与 Key
        val card2 = card()
        root.addView(card2, topMargin(12))
        card2.addView(label("第 2 步 · 模型与 Key（只存在本机）"))

        providerGroup = RadioGroup(this)
        providerGroup.orientation = LinearLayout.HORIZONTAL
        rbDeepseek = RadioButton(this).apply {
            text = "DeepSeek"
            textSize = 14f
            setTextColor(0xFF111827.toInt())
        }
        rbOpenai = RadioButton(this).apply {
            text = "OpenAI"
            textSize = 14f
            setTextColor(0xFF111827.toInt())
        }
        rbDeepseek.id = View.generateViewId()
        rbOpenai.id = View.generateViewId()
        providerGroup.addView(rbDeepseek)
        providerGroup.addView(rbOpenai)
        card2.addView(providerGroup, topMargin(6))

        card2.addView(label("模型名"), topMargin(8))
        modelInput = input("deepseek-chat")
        modelInput.inputType = InputType.TYPE_CLASS_TEXT
        card2.addView(modelInput, topMargin(4))

        card2.addView(label("接口地址 Base URL"), topMargin(8))
        baseInput = input("https://api.deepseek.com")
        baseInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        card2.addView(baseInput, topMargin(4))

        card2.addView(label("API Key"), topMargin(8))
        keyInput = input("sk-...")
        keyInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        card2.addView(keyInput, topMargin(4))

        // 2.5 语音输入（不依赖谷歌）
        val cardV = card()
        root.addView(cardV, topMargin(12))
        cardV.addView(label("语音输入（不依赖谷歌）"))
        voiceStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFF374151.toInt())
            setPadding(0, dp(6), 0, 0)
        }
        cardV.addView(voiceStatus)
        val vTip = TextView(this).apply {
            text = "不填 = 用手机自带语音引擎（自动跳过谷歌）。想更稳可在下面填 OpenAI 兼容的语音识别接口，例如硅基流动：地址 https://api.siliconflow.cn/v1 ，模型 FunAudioLLM/SenseVoiceSmall 。"
            textSize = 12f
            setTextColor(0xFF6B7280.toInt())
        }
        cardV.addView(vTip, topMargin(4))
        asrBaseInput = input("ASR 接口地址（可留空）")
        asrBaseInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        cardV.addView(asrBaseInput, topMargin(8))
        asrKeyInput = input("ASR Key（可留空）")
        asrKeyInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        cardV.addView(asrKeyInput, topMargin(4))
        asrModelInput = input("ASR 模型名（可留空）")
        asrModelInput.inputType = InputType.TYPE_CLASS_TEXT
        cardV.addView(asrModelInput, topMargin(4))

        // 3. 指令
        val card3 = card()
        root.addView(card3, topMargin(12))
        card3.addView(label("第 3 步 · 要它做什么"))

        goalInput = input("例：打开微信，给文件传输助手发一句 你好")
        goalInput.minLines = 3
        card3.addView(goalInput, topMargin(6))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        voiceBtn = button("语音")
        val clearBtn = button("清空记录")
        val stopBtn = button("停止")
        val runBtn = button("执行", primary = true)
        voiceBtn.setOnClickListener { startVoice() }
        clearBtn.setOnClickListener {
            AgentLog.clear()
            logView.text = ""
        }
        stopBtn.setOnClickListener { AgentEngine.requestStop() }
        runBtn.setOnClickListener { startRun() }
        row.addView(voiceBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        row.addView(clearBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        row.addView(stopBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        row.addView(runBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card3.addView(row, topMargin(10))

        // 4. 日志
        val card4 = card()
        root.addView(card4, topMargin(12))
        card4.addView(label("运行记录"))
        logView = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFF374151.toInt())
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(6), 0, 0)
            setTextIsSelectable(true)
        }
        card4.addView(logView)

        val foot = TextView(this).apply {
            text = "安全说明：遇到支付、密码、发送给他人、删除、授权、安装等敏感操作会自动暂停，交给人工确认。"
            textSize = 12f
            setTextColor(0xFF6B7280.toInt())
        }
        root.addView(foot, topMargin(14))
    }

    private fun loadPrefs() {
        val provider = Prefs.getProvider(this)
        val openai = provider == "openai"
        rbOpenai.isChecked = openai
        rbDeepseek.isChecked = !openai
        modelInput.setText(Prefs.getModel(this).ifEmpty { if (openai) "gpt-4o-mini" else "deepseek-chat" })
        baseInput.setText(Prefs.getBaseUrl(this).ifEmpty { if (openai) "https://api.openai.com/v1" else "https://api.deepseek.com" })
        keyInput.setText(Prefs.getKey(this))
        asrBaseInput.setText(Prefs.getAsrBase(this))
        asrKeyInput.setText(Prefs.getAsrKey(this))
        asrModelInput.setText(Prefs.getAsrModel(this))

        providerGroup.setOnCheckedChangeListener { _, checkedId ->
            val o = checkedId == rbOpenai.id
            Prefs.setProvider(this, if (o) "openai" else "deepseek")
            modelInput.setText(if (o) "gpt-4o-mini" else "deepseek-chat")
            baseInput.setText(if (o) "https://api.openai.com/v1" else "https://api.deepseek.com")
        }
    }

    private fun refreshStatus() {
        val ok = AgentAccessibilityService.instance != null
        statusText.text = if (ok) "无障碍服务：已开启" else "无障碍服务：未开启（必须开启才能操作手机）"
        statusText.setTextColor(if (ok) 0xFF059669.toInt() else 0xFFDC2626.toInt())
        refreshVoiceStatus()
    }

    private fun refreshVoiceStatus() {
        val base = Prefs.getAsrBase(this).trim()
        val model = Prefs.getAsrModel(this).trim()
        if (base.isNotEmpty() && model.isNotEmpty()) {
            voiceStatus.text = "当前方式：录音上传到你的 ASR 接口（$model）"
            voiceStatus.setTextColor(0xFF374151.toInt())
            return
        }
        val comp = pickVoiceComponent()
        if (comp != null) {
            voiceStatus.text = "当前方式：手机自带语音引擎（${labelOfComponent(comp)}），不需要谷歌"
            voiceStatus.setTextColor(0xFF374151.toInt())
        } else {
            voiceStatus.text = "没找到非谷歌的系统语音引擎：请在下面填一个 ASR 接口（如硅基流动）"
            voiceStatus.setTextColor(0xFFDC2626.toInt())
        }
    }

    private fun startRun() {
        val provider = if (rbOpenai.isChecked) "openai" else "deepseek"
        Prefs.setProvider(this, provider)
        Prefs.setKey(this, keyInput.text.toString().trim())
        Prefs.setModel(this, modelInput.text.toString().trim())
        Prefs.setBaseUrl(this, baseInput.text.toString().trim())
        Prefs.setAsrBase(this, asrBaseInput.text.toString().trim())
        Prefs.setAsrKey(this, asrKeyInput.text.toString().trim())
        Prefs.setAsrModel(this, asrModelInput.text.toString().trim())

        if (Prefs.getKey(this).isEmpty()) {
            toast("先填 API Key")
            return
        }
        if (AgentAccessibilityService.instance == null) {
            toast("先开启无障碍服务")
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Throwable) {
            }
            return
        }
        if (AgentEngine.isRunning()) {
            toast("正在执行中，先等它结束或点停止")
            return
        }
        val goal = goalInput.text.toString().trim()
        if (goal.isEmpty()) {
            toast("先写要它做什么")
            return
        }
        AgentLog.clear()
        logView.text = ""
        AgentEngine.start(this, goal)
    }

    // ---------------- 语音输入（不依赖谷歌） ----------------

    private fun ensureMicPermission(): Boolean {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return true
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        return false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startVoice()
            else toast("没有麦克风权限，语音输入用不了")
        }
    }

    private fun systemVoiceCandidates(): List<ComponentName> {
        return try {
            packageManager.queryIntentServices(Intent("android.speech.RecognitionService"), 0)
                .mapNotNull { ri -> ri.serviceInfo?.let { ComponentName(it.packageName, it.name) } }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun isGooglePackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("google") || p.contains("android.vending") || p.contains("gms")
    }

    private fun pickVoiceComponent(): ComponentName? {
        val nonGoogle = systemVoiceCandidates().filter { !isGooglePackage(it.packageName) }
        val cached = Prefs.getVoiceEngine(this)
        if (cached.isNotEmpty()) {
            val c = nonGoogle.firstOrNull { it.flattenToString() == cached || it.flattenToShortString() == cached }
            if (c != null) return c
        }
        val chosen = nonGoogle.firstOrNull() ?: return null
        Prefs.setVoiceEngine(this, chosen.flattenToString())
        return chosen
    }

    private fun labelOfComponent(c: ComponentName): String {
        return try {
            val ri = packageManager.resolveService(Intent("android.speech.RecognitionService").setComponent(c), 0)
            ri?.loadLabel(packageManager)?.toString()?.takeIf { it.isNotBlank() } ?: c.packageName
        } catch (_: Throwable) {
            c.packageName
        }
    }

    private fun startVoice() {
        if (!ensureMicPermission()) return
        if (voiceMode != 0) {
            stopVoice()
            return
        }
        if (AgentEngine.isRunning()) {
            toast("任务执行中，先等它结束再说话")
            return
        }
        Prefs.setAsrBase(this, asrBaseInput.text.toString().trim())
        Prefs.setAsrKey(this, asrKeyInput.text.toString().trim())
        Prefs.setAsrModel(this, asrModelInput.text.toString().trim())
        val base = Prefs.getAsrBase(this)
        val model = Prefs.getAsrModel(this)
        if (base.isNotEmpty() && model.isNotEmpty()) startRecordingForApi() else startSystemListening()
    }

    private fun stopVoice() {
        when (voiceMode) {
            1 -> finishRecording()
            2 -> stopSystemListening()
        }
    }

    private fun startRecordingForApi() {
        val bufSize = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(3200)
        val r = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize * 2)
        } catch (_: Throwable) {
            null
        }
        if (r == null || r.state != AudioRecord.STATE_INITIALIZED) {
            try {
                r?.release()
            } catch (_: Throwable) {
            }
            toast("麦克风打不开（可能被其他应用占用）")
            return
        }
        pcmBuf.reset()
        recording = true
        try {
            r.startRecording()
        } catch (_: Throwable) {
            recording = false
            r.release()
            toast("录音启动失败")
            return
        }
        audioRecord = r
        voiceMode = 1
        voiceBtn.text = "停止并识别"
        voiceStatus.text = "正在听……说完再点一次"
        voiceStatus.setTextColor(0xFF2563EB.toInt())
        Thread {
            val buf = ShortArray(1600)
            try {
                while (recording) {
                    val n = r.read(buf, 0, buf.size)
                    if (n > 0) {
                        val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until n) bb.putShort(buf[i])
                        synchronized(pcmBuf) { pcmBuf.write(bb.array()) }
                    }
                }
            } catch (_: Throwable) {
            }
        }.apply { name = "voice-rec" }.start()
    }

    private fun finishRecording() {
        recording = false
        val r = audioRecord
        audioRecord = null
        try {
            r?.stop()
        } catch (_: Throwable) {
        }
        try {
            r?.release()
        } catch (_: Throwable) {
        }
        voiceMode = 0
        voiceBtn.text = "语音"
        val pcm = synchronized(pcmBuf) { pcmBuf.toByteArray() }
        if (pcm.size < 16000) {
            voiceStatus.text = "太短了，再说一次"
            voiceStatus.setTextColor(0xFFDC2626.toInt())
            return
        }
        voiceStatus.text = "识别中……"
        val base = Prefs.getAsrBase(this)
        val key = Prefs.getAsrKey(this)
        val model = Prefs.getAsrModel(this)
        Thread {
            try {
                val text = AsrClient.transcribe(base, key, model, wavBytes(pcm))
                runOnUiThread {
                    if (text.isBlank()) {
                        voiceStatus.text = "没听清，再说一次"
                        voiceStatus.setTextColor(0xFFDC2626.toInt())
                    } else {
                        goalInput.setText(text)
                        voiceStatus.text = "已识别：$text"
                        voiceStatus.setTextColor(0xFF059669.toInt())
                    }
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    voiceStatus.text = "识别失败：${t.message ?: "网络错误"}"
                    voiceStatus.setTextColor(0xFFDC2626.toInt())
                }
            }
        }.apply { name = "voice-asr" }.start()
    }

    private fun wavBytes(pcm: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII))
        b.putInt(36 + pcm.size)
        b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII))
        b.putInt(16)
        b.putShort(1)
        b.putShort(1)
        b.putInt(16000)
        b.putInt(32000)
        b.putShort(2)
        b.putShort(16)
        b.put("data".toByteArray(Charsets.US_ASCII))
        b.putInt(pcm.size)
        b.put(pcm)
        return b.array()
    }

    private fun startSystemListening() {
        val comp = pickVoiceComponent()
        if (comp == null) {
            voiceStatus.text = "没找到非谷歌的系统语音引擎：请在下面填 ASR 接口（如硅基流动）"
            voiceStatus.setTextColor(0xFFDC2626.toInt())
            toast("这台手机只有谷歌语音或没有语音引擎，请先填 ASR 接口")
            return
        }
        try {
            speechRecognizer?.destroy()
        } catch (_: Throwable) {
        }
        val recognizer = try {
            SpeechRecognizer.createSpeechRecognizer(this, comp)
        } catch (_: Throwable) {
            null
        }
        if (recognizer == null) {
            voiceStatus.text = "语音引擎启动失败：${labelOfComponent(comp)}"
            voiceStatus.setTextColor(0xFFDC2626.toInt())
            return
        }
        speechRecognizer = recognizer
        val engineName = labelOfComponent(comp)
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                voiceStatus.text = "正在听……（$engineName）"
                voiceStatus.setTextColor(0xFF2563EB.toInt())
            }

            override fun onBeginningOfSpeech() {}

            override fun onRmsChanged(rmsdB: Float) {}

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                voiceStatus.text = "识别中……"
            }

            override fun onError(error: Int) {
                voiceStatus.text = "语音识别失败（错误码 $error），再说一次，或在下面填 ASR 接口"
                voiceStatus.setTextColor(0xFFDC2626.toInt())
                resetSystemVoice()
            }

            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val t = list?.firstOrNull().orEmpty()
                if (t.isNotBlank()) {
                    goalInput.setText(t)
                    voiceStatus.text = "已识别：$t"
                    voiceStatus.setTextColor(0xFF059669.toInt())
                } else {
                    voiceStatus.text = "没听清，再说一次"
                    voiceStatus.setTextColor(0xFFDC2626.toInt())
                }
                resetSystemVoice()
            }

            override fun onPartialResults(partialResults: Bundle?) {}

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        try {
            recognizer.startListening(intent)
        } catch (t: Throwable) {
            voiceStatus.text = "语音引擎启动失败：${t.message ?: ""}"
            voiceStatus.setTextColor(0xFFDC2626.toInt())
            resetSystemVoice()
            return
        }
        voiceMode = 2
        voiceBtn.text = "停止"
    }

    private fun stopSystemListening() {
        try {
            speechRecognizer?.cancel()
        } catch (_: Throwable) {
        }
        resetSystemVoice()
        voiceStatus.text = "已取消"
        voiceStatus.setTextColor(0xFF6B7280.toInt())
    }

    private fun resetSystemVoice() {
        try {
            speechRecognizer?.destroy()
        } catch (_: Throwable) {
        }
        speechRecognizer = null
        voiceMode = 0
        voiceBtn.text = "语音"
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_MIC = 2001
    }
}
