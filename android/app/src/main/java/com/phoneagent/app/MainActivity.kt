package com.phoneagent.app

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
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

        // 3. 指令
        val card3 = card()
        root.addView(card3, topMargin(12))
        card3.addView(label("第 3 步 · 要它做什么"))

        goalInput = input("例：打开微信，给文件传输助手发一句 你好")
        goalInput.minLines = 3
        card3.addView(goalInput, topMargin(6))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val voiceBtn = button("语音")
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
    }

    private fun startRun() {
        val provider = if (rbOpenai.isChecked) "openai" else "deepseek"
        Prefs.setProvider(this, provider)
        Prefs.setKey(this, keyInput.text.toString().trim())
        Prefs.setModel(this, modelInput.text.toString().trim())
        Prefs.setBaseUrl(this, baseInput.text.toString().trim())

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

    private fun startVoice() {
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        intent.putExtra(
            android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
            android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
        )
        intent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
        try {
            startActivityForResult(intent, REQ_VOICE)
        } catch (_: Throwable) {
            toast("这个手机没有可用的语音识别")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VOICE && resultCode == RESULT_OK) {
            val list = data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
            val t = list?.firstOrNull().orEmpty()
            if (t.isNotEmpty()) goalInput.setText(t)
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_VOICE = 1001
    }
}
