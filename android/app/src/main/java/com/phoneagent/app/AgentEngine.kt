package com.phoneagent.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object AgentLog {
    interface Listener {
        fun onLog(line: String)
    }

    @Volatile
    var listener: Listener? = null

    private val main = Handler(Looper.getMainLooper())
    private val buffer = StringBuilder()

    fun log(line: String) {
        val stamped = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()) + "  " + line
        synchronized(buffer) {
            buffer.append(stamped).append('\n')
            if (buffer.length > 12000) buffer.delete(0, buffer.length - 8000)
        }
        main.post { listener?.onLog(stamped) }
    }

    fun clear() {
        synchronized(buffer) { buffer.setLength(0) }
    }

    fun all(): String = synchronized(buffer) { buffer.toString() }
}

object AgentEngine {
    private const val MAX_STEPS = 15

    private val running = AtomicBoolean(false)
    private val stopFlag = AtomicBoolean(false)

    fun isRunning(): Boolean = running.get()

    fun requestStop() {
        if (running.get()) {
            stopFlag.set(true)
            AgentLog.log("收到停止指令")
        }
    }

    fun start(ctx: Context, goal: String) {
        if (!running.compareAndSet(false, true)) {
            AgentLog.log("已有任务在执行，先等它结束或点停止")
            return
        }
        stopFlag.set(false)
        val app = ctx.applicationContext
        Thread {
            try {
                runLoop(app, goal)
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                AgentLog.log("出错：$msg")
                endOverlay("出错：$msg")
            } finally {
                running.set(false)
            }
        }.apply { name = "agent-loop" }.start()
    }

    private fun endOverlay(msg: String) {
        val svc = AgentAccessibilityService.instance ?: return
        svc.showOverlay(msg)
        Handler(Looper.getMainLooper()).postDelayed({
            if (!running.get()) svc.hideOverlay()
        }, 4500)
    }

    private fun runLoop(app: Context, goal: String) {
        val svc = AgentAccessibilityService.instance
            ?: throw IllegalStateException("无障碍服务没有开启，请回 App 开启")
        val cfg = LlmClient.config(app)
        if (cfg.apiKey.isBlank()) throw IllegalStateException("没有填 API Key")

        val system = systemPrompt()
        val done = ArrayList<String>()
        var lastText = ""
        var sameCount = 0

        AgentLog.log("开始：$goal（${cfg.provider} / ${cfg.model}）")
        svc.showOverlay("开始：$goal")

        var step = 0
        while (step < MAX_STEPS) {
            if (stopFlag.get()) {
                AgentLog.log("已停止")
                endOverlay("已停止")
                return
            }
            step++
            val snap = svc.takeSnapshot()
            if (snap.text == lastText) sameCount++ else sameCount = 0
            lastText = snap.text
            if (sameCount >= 3) {
                AgentLog.log("界面连续 3 步没有变化，已停止（可能被卡住或有弹窗挡住）")
                endOverlay("卡住了，已停止")
                return
            }

            val user = buildString {
                append("用户目标：").append(goal).append("\n\n")
                append("当前屏幕：\n").append(snap.text.take(6000))
                append("\n已执行的动作：\n")
                if (done.isEmpty()) {
                    append("（还没做任何动作）\n")
                } else {
                    for ((i, d) in done.withIndex()) append(i + 1).append(". ").append(d).append('\n')
                }
                append("\n请只输出下一步动作的 JSON：")
            }

            svc.showOverlay("第 $step 步 · 思考中…")
            val raw = LlmClient.chat(cfg, system, user)
            val action = parseAction(raw)
            if (action == null) {
                AgentLog.log("模型输出不是合法 JSON：" + raw.replace("\n", " ").take(160))
                done.add("上一步输出无法解析，请重新只输出一个 JSON")
                continue
            }

            val name = action.optString("action").trim().lowercase()
            val id = action.optInt("id", -1)
            val text = action.optString("text").trim()
            val direction = action.optString("direction", "down").trim().lowercase()
            val entry = if (id > 0) snap.entries.firstOrNull { it.id == id } else null

            var summary = ""
            var result = ""
            var terminal: String? = null

            when (name) {
                "click" -> {
                    val label = labelOf(entry)
                    summary = "点击 [$id] $label"
                    if (entry == null) {
                        result = "失败：没有编号 $id 的元素"
                    } else {
                        val risk = riskReason(entry)
                        if (risk != null) {
                            terminal = "已暂停：操作「${label.take(16)}」涉及$risk，需要你人工确认"
                        } else {
                            svc.showOverlay("第 $step 步 · 点击 $label")
                            result = if (svc.clickEntry(entry)) "成功" else "失败：点击无响应"
                        }
                    }
                }

                "type" -> {
                    summary = "在 [$id] 输入「${text.take(24)}」"
                    if (entry == null) {
                        result = "失败：没有编号 $id 的元素"
                    } else if (text.isEmpty()) {
                        result = "失败：没有给出要输入的内容"
                    } else if (riskReason(entry) != null || isPasswordNode(entry)) {
                        terminal = "已暂停：要往密码框/敏感输入框里输入，需要你人工确认"
                    } else {
                        svc.showOverlay("第 $step 步 · 输入文字")
                        result = if (svc.inputText(entry, text)) "成功" else "失败：输入无响应"
                    }
                }

                "scroll" -> {
                    summary = "滚动 $direction"
                    svc.showOverlay("第 $step 步 · 滚动")
                    result = if (svc.scroll(direction)) "成功" else "失败：滚动无响应"
                }

                "back" -> {
                    summary = "返回"
                    svc.showOverlay("第 $step 步 · 返回")
                    result = if (svc.pressBack()) "成功" else "失败"
                }

                "home" -> {
                    summary = "回桌面"
                    svc.showOverlay("第 $step 步 · 回桌面")
                    result = if (svc.pressHome()) "成功" else "失败"
                }

                "open_app" -> {
                    summary = "打开应用「${text.take(16)}」"
                    svc.showOverlay("第 $step 步 · 打开 $text")
                    result = if (svc.openApp(text)) "成功" else "失败：没找到这个应用"
                }

                "wait" -> {
                    val sec = action.optInt("seconds", 2).coerceIn(1, 5)
                    summary = "等待 $sec 秒"
                    svc.showOverlay("第 $step 步 · 等待 $sec 秒")
                    try {
                        Thread.sleep(sec * 1000L)
                    } catch (_: InterruptedException) {
                    }
                    result = "成功"
                }

                "done" -> {
                    AgentLog.log("完成：$text")
                    endOverlay("完成：$text")
                    return
                }

                "ask" -> {
                    AgentLog.log("需要你处理：$text")
                    endOverlay("需要你：" + text.take(24))
                    return
                }

                else -> {
                    summary = "未知动作 $name"
                    result = "失败：不认识的 action，只允许 click/type/scroll/back/home/open_app/wait/done/ask"
                }
            }

            if (terminal != null) {
                AgentLog.log("安全暂停：$terminal")
                endOverlay(terminal)
                return
            }

            AgentLog.log("$summary → $result")
            done.add("$summary → $result")
            try {
                Thread.sleep(900)
            } catch (_: InterruptedException) {
            }
        }

        AgentLog.log("已到最大步数 $MAX_STEPS，停止")
        endOverlay("到 $MAX_STEPS 步上限，已停止")
    }

    private val RISK_WORDS = listOf(
        "支付", "付款", "购买", "下单", "结算", "提交订单", "转账", "红包", "充值", "提现", "贷款", "签约",
        "删除", "卸载", "清空", "格式化", "恢复出厂", "注销", "退出登录",
        "发送", "授权", "安装", "允许", "同意并", "确认授权", "验证码", "密码"
    )

    private fun riskReason(entry: AgentAccessibilityService.NodeEntry?): String? {
        if (entry == null) return null
        if (isPasswordNode(entry)) return "密码框"
        val sb = StringBuilder()
        try {
            sb.append(entry.node.text?.toString().orEmpty()).append(' ')
            sb.append(entry.node.contentDescription?.toString().orEmpty())
        } catch (_: Throwable) {
        }
        try {
            val p = entry.node.parent
            if (p != null) {
                sb.append(' ').append(p.text?.toString().orEmpty()).append(' ')
                sb.append(p.contentDescription?.toString().orEmpty())
            }
        } catch (_: Throwable) {
        }
        val s = sb.toString()
        val hit = RISK_WORDS.firstOrNull { s.contains(it) }
        return hit
    }

    private fun isPasswordNode(entry: AgentAccessibilityService.NodeEntry?): Boolean {
        if (entry == null) return false
        try {
            if (entry.node.isPassword) return true
            var p = entry.node.parent
            var d = 0
            while (p != null && d < 2) {
                if (p.isPassword) return true
                p = p.parent
                d++
            }
        } catch (_: Throwable) {
        }
        return false
    }

    private fun labelOf(entry: AgentAccessibilityService.NodeEntry?): String {
        if (entry == null) return ""
        return try {
            val t = entry.node.text?.toString().orEmpty()
            val d = entry.node.contentDescription?.toString().orEmpty()
            (if (t.isNotEmpty()) t else d).take(24)
        } catch (_: Throwable) {
            ""
        }
    }

    private fun parseAction(raw: String): JSONObject? {
        var s = raw.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```json").removePrefix("```").trim()
            val fence = s.lastIndexOf("```")
            if (fence >= 0) s = s.substring(0, fence).trim()
        }
        val start = s.indexOf('{')
        val end = s.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            JSONObject(s.substring(start, end + 1))
        } catch (_: Throwable) {
            null
        }
    }

    private fun systemPrompt(): String = """
你是安卓手机操作助手。你会收到当前屏幕的元素列表，每行格式：
[编号] "文字" 标记 @x,y
标记含义：可点=可点击；输入框=可以输入文字；可滚动=可以滑动；checked=true/false=是否选中；[密码框]=密码输入框。

你每次只输出一个 JSON 对象，代表一步动作。不要输出任何解释，不要用 Markdown 代码块。
可用动作：
{"action":"click","id":编号}
{"action":"type","id":编号,"text":"要输入的内容"}
{"action":"scroll","direction":"down"}
{"action":"back"}
{"action":"home"}
{"action":"open_app","text":"应用名"}
{"action":"wait","seconds":2}
{"action":"done","text":"一句话说明结果"}
{"action":"ask","text":"需要用户做什么"}

规则：
1. 每次只做一步，做完会给你新的屏幕元素列表。
2. 只能使用列表里真实出现的编号，不能编造。没有编号的东西不要点。
3. type 动作会先聚焦该输入框并整体替换里面的内容，输入前不用再单独点它。
4. 想往下看列表或页面时用 scroll，direction 可填 down 或 up。
5. 如果当前应用是 com.phoneagent.app（就是本 App 自己），先用 open_app 或 home 离开，别在本 App 里面点。
6. 目标完成后必须输出 done，text 用一句话说清结果。
7. 遇到需要密码、支付、验证码、人脸等必须由人完成的事情，输出 ask 说明原因；不要尝试绕过。
8. 用最少的步骤完成目标。
    """.trimIndent()
}
