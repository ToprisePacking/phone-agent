package com.phoneagent.app

import android.Manifest
import android.app.Activity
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
import android.widget.CheckBox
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
    private lateinit var barToggle: CheckBox
    private lateinit var gateToggle: CheckBox
    private lateinit var visionToggle: CheckBox
    private var loadingPrefs = false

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
        // 无障碍服务已连上时，同步一次顶部常驻条的开关状态
        AgentAccessibilityService.instance?.applyBarSetting()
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
            text = "填自己的 Key，让手机替你操作。v0.5.0 内测版（文字界面 + 看图点屏）"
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
            text = "不用配置：DeepSeek 模式自动用 DeepSeek 官方语音识别（POST /v1/tools/asr，消耗你的 DeepSeek Key 额度，限时约 0.39 元/小时音频）。想换别的服务再在下面填 OpenAI 兼容 ASR 接口，例如硅基流动：地址 https://api.siliconflow.cn/v1 ，模型 FunAudioLLM/SenseVoiceSmall 。两者都没有时才用手机自带语音引擎（自动跳过谷歌）。"
            textSize = 12f
            setTextColor(0xFF6B7280.toInt())
        }
        cardV.addView(vTip, topMargin(4))

        barToggle = CheckBox(this).apply {
            text = "顶部常驻语音条（退出 App 后屏幕顶部仍显示：点「说」直接下指令；任务运行中说话 = 补充要求）"
            textSize = 13f
            setTextColor(0xFF111827.toInt())
            setPadding(0, dp(6), 0, 0)
        }
        barToggle.setOnCheckedChangeListener { _, checked ->
            if (loadingPrefs) return@setOnCheckedChangeListener
            Prefs.setBarEnabled(this, checked)
            AgentAccessibilityService.instance?.applyBarSetting()
            toast(if (checked) "顶部语音条已打开（需已开启无障碍）" else "顶部语音条已关闭")
        }
        cardV.addView(barToggle, topMargin(4))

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

        gateToggle = CheckBox(this).apply {
            text = "受限操作先问我（发送/支付/授权/删除/密码/验证码/安装/坐标点击等弹窗确认，默认开；批量测试时可临时关掉）"
            textSize = 13f
            setTextColor(0xFF111827.toInt())
            setPadding(0, dp(8), 0, 0)
        }
        gateToggle.setOnCheckedChangeListener { _, checked ->
            if (loadingPrefs) return@setOnCheckedChangeListener
            Prefs.setGateEnabled(this, checked)
            toast(if (checked) "已开启：重要操作会弹窗等你点「继续执行」" else "已关闭：受限操作不再弹窗，全部直接执行")
        }
        card3.addView(gateToggle, topMargin(2))

        visionToggle = CheckBox(this).apply {
            text = "看图操作（每步截屏发给模型，能点截图里的任意位置：游戏/自绘界面/图片按钮；模型不支持图片时自动退回纯文字）"
            textSize = 13f
            setTextColor(0xFF111827.toInt())
            setPadding(0, dp(4), 0, 0)
        }
        visionToggle.setOnCheckedChangeListener { _, checked ->
            if (loadingPrefs) return@setOnCheckedChangeListener
            Prefs.setVisionEnabled(this, checked)
            toast(if (checked) "已开启看图操作（需 Android 11+）" else "已关闭看图操作：只用文字界面")
        }
        card3.addView(visionToggle, topMargin(2))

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
            text = "安全说明：默认勾选「受限操作先问我」——支付、发送、授权、删除、安装、密码/验证码，以及目标不明确的坐标点按/滑动，都会弹窗等你点「继续执行」（30 秒不点算取消）。批量测试时可临时取消勾选，测试完建议勾回。"
            textSize = 12f
            setTextColor(0xFF6B7280.toInt())
        }
        root.addView(foot, topMargin(14))
    }

    private fun loadPrefs() {
        loadingPrefs = true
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
        barToggle.isChecked = Prefs.isBarEnabled(this)
        gateToggle.isChecked = Prefs.isGateEnabled(this)
        visionToggle.isChecked = Prefs.isVisionEnabled(this)

        providerGroup.setOnCheckedChangeListener { _, checkedId ->
            val o = checkedId == rbOpenai.id
            Prefs.setProvider(this, if (o) "openai" else "deepseek")
            modelInput.setText(if (o) "gpt-4o-mini" else "deepseek-chat")
            baseInput.setText(if (o) "https://api.openai.com/v1" else "https://api.deepseek.com")
        }
        loadingPrefs = false
    }

    private fun refreshStatus() {
        val ok = AgentAccessibilityService.instance != null
        statusText.text = if (ok) "无障碍服务：已开启" else "无障碍服务：未开启（必须开启才能操作手机）"
        statusText.setTextColor(if (ok) 0xFF059669.toInt() else 0xFFDC2626.toInt())
        refreshVoiceStatus()
    }

    private fun refreshVoiceStatus() {
        val r = VoiceUtil.route(this)
        voiceStatus.text = "当前方式：" + VoiceUtil.routeLabel(this)
        val usable = r >= 0 || VoiceUtil.pickComponent(this) != null
        voiceStatus.setTextColor(if (usable) 0xFF374151.toInt() else 0xFFDC2626.toInt())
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

    // 识别结果落点：空闲 → 填进输入框；任务运行中 → 作为补充要求发给正在跑的引擎
    private fun deliverVoiceText(text: String) {
        val t = text.trim()
        if (t.isEmpty()) {
            voiceStatus.text = "没听清，再说一次"
            voiceStatus.setTextColor(0xFFDC2626.toInt())
            return
        }
        if (AgentEngine.isRunning()) {
            AgentEngine.supplement(t)
            voiceStatus.text = "已补充：$t"
        } else {
            goalInput.setText(t)
            voiceStatus.text = "已识别：$t"
        }
        voiceStatus.setTextColor(0xFF059669.toInt())
    }

    private fun startVoice() {
        if (!ensureMicPermission()) return
        if (voiceMode != 0) {
            stopVoice()
            return
        }
        Prefs.setAsrBase(this, asrBaseInput.text.toString().trim())
        Prefs.setAsrKey(this, asrKeyInput.text.toString().trim())
        Prefs.setAsrModel(this, asrModelInput.text.toString().trim())
        // 不用额外配置：DeepSeek 模式直接用 DeepSeek Key 走官方语音识别 /v1/tools/asr；
        // 填了下面的 ASR 接口则优先走自定义接口；都不是才用手机自带语音引擎
        if (VoiceUtil.route(this) >= 0) startRecordingForApi() else startSystemListening()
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
        voiceStatus.text = if (AgentEngine.isRunning()) "正在听……（任务运行中，说完作为补充要求）" else "正在听……说完再点一次「停止并识别」"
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
        val app = applicationContext
        val modeLabel = if (VoiceUtil.route(this) == 1) "DeepSeek 语音识别" else "ASR 接口"
        Thread {
            try {
                val text = VoiceUtil.transcribe(app, VoiceUtil.wavBytes(pcm))
                runOnUiThread { deliverVoiceText(text) }
            } catch (t: Throwable) {
                runOnUiThread {
                    voiceStatus.text = "${modeLabel}失败：${t.message ?: "网络错误"}"
                    voiceStatus.setTextColor(0xFFDC2626.toInt())
                }
            }
        }.apply { name = "voice-asr" }.start()
    }

    private fun startSystemListening() {
        val comp = VoiceUtil.pickComponent(this)
        if (comp == null) {
            voiceStatus.text = "没有可用语音识别：先在上方填 DeepSeek Key（自动用官方语音识别），或在下面填 ASR 接口"
            voiceStatus.setTextColor(0xFFDC2626.toInt())
            toast("没有可用语音识别：先填 DeepSeek Key，或填一个 ASR 接口")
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
            voiceStatus.text = "语音引擎启动失败：${VoiceUtil.labelOf(this, comp)}"
            voiceStatus.setTextColor(0xFFDC2626.toInt())
            return
        }
        speechRecognizer = recognizer
        val engineName = VoiceUtil.labelOf(this, comp)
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
                resetSystemVoice()
                deliverVoiceText(t)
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
        // 引擎可能不回调 onReadyForSpeech，这里立刻给出可见状态，不再只露一个系统录音标识
        val waiting = if (AgentEngine.isRunning()) "正在听……（任务运行中，说完作为补充要求）" else "正在听……说完再点「停止」"
        voiceStatus.text = "$waiting（$engineName）"
        voiceStatus.setTextColor(0xFF2563EB.toInt())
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
