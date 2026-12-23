package com.phoneagent.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
    private const val MAX_STEPS = 40

    @Volatile
    private var currentPkg: String = ""

    private val running = AtomicBoolean(false)
    private val stopFlag = AtomicBoolean(false)

    @Volatile
    private var pendingSupplement: String = ""

    fun isRunning(): Boolean = running.get()

    fun requestStop() {
        if (running.get()) {
            stopFlag.set(true)
            AgentLog.log("收到停止指令")
        }
    }

    // 任务运行中用户用顶部条语音补充要求：不清空进度，从下一步起并入目标
    fun supplement(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        synchronized(this) {
            pendingSupplement = if (pendingSupplement.isBlank()) t else pendingSupplement + "；" + t
        }
        AgentLog.log("收到补充要求：$t")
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

    // 起始快照：连续两次一致（最多约 1.5 秒）
    private fun stableSnapshot(svc: AgentAccessibilityService): AgentAccessibilityService.Snapshot {
        var prev = svc.takeSnapshot()
        var tries = 0
        while (tries < 6) {
            try {
                Thread.sleep(140)
            } catch (_: InterruptedException) {
            }
            tries++
            val cur = svc.takeSnapshot()
            if (cur.text == prev.text) return cur
            prev = cur
        }
        return prev
    }

    // 动作后等界面响应：有界面事件就等它安静；没反应最多等 450ms 就抓图（旧版固定等 750ms 起步）
    private fun settleSnapshot(svc: AgentAccessibilityService, expectChange: Boolean): AgentAccessibilityService.Snapshot {
        if (!expectChange) return svc.takeSnapshot()
        val t0 = SystemClock.uptimeMillis()
        val seq0 = svc.uiEvents
        while (SystemClock.uptimeMillis() - t0 < 450 && svc.uiEvents == seq0) {
            try {
                Thread.sleep(25)
            } catch (_: InterruptedException) {
            }
        }
        var last = svc.lastUiEventAt
        while (true) {
            val now = SystemClock.uptimeMillis()
            if (now - last >= 170 || now - t0 >= 2200) break
            try {
                Thread.sleep(30)
            } catch (_: InterruptedException) {
            }
            if (svc.lastUiEventAt != last) last = svc.lastUiEventAt
        }
        var a = svc.takeSnapshot()
        try {
            Thread.sleep(110)
        } catch (_: InterruptedException) {
        }
        var b = svc.takeSnapshot()
        var extra = 0
        while (a.text != b.text && extra < 6) {
            extra++
            try {
                Thread.sleep(160)
            } catch (_: InterruptedException) {
            }
            a = b
            b = svc.takeSnapshot()
        }
        return b
    }

    private fun runLoop(app: Context, goal: String) {
        val svc = AgentAccessibilityService.instance
            ?: throw IllegalStateException("无障碍服务没有开启，请回 App 开启")
        val cfg = LlmClient.config(app)
        if (cfg.apiKey.isBlank()) throw IllegalStateException("没有填 API Key")

        val gateOn = Prefs.isGateEnabled(app)
        var visionUsable = Prefs.isVisionEnabled(app)
        val system = systemPrompt(gateOn, visionUsable)
        val done = ArrayList<String>()
        val supplements = ArrayList<String>()

        AgentLog.log("开始：$goal（${cfg.provider} / ${cfg.model}）")
        svc.showOverlay("开始：$goal")

        var snap = stableSnapshot(svc)
        // 从本 App 里点「执行」时，先回桌面，避免第一步对着设置页乱点
        if (snap.pkg == app.packageName) {
            svc.pressHome()
            try {
                Thread.sleep(700)
            } catch (_: InterruptedException) {
            }
            snap = stableSnapshot(svc)
        }

        var lastText = ""
        var sameCount = 0
        var step = 0

        while (step < MAX_STEPS) {
            if (stopFlag.get()) {
                AgentLog.log("已停止")
                endOverlay("已停止")
                return
            }
            step++
            // 取走运行中收到的补充要求（用户语音说的）
            val sup = synchronized(this) {
                val s = pendingSupplement
                pendingSupplement = ""
                s
            }
            if (sup.isNotEmpty()) supplements.add(sup)
            if (snap.text == lastText) sameCount++ else sameCount = 0
            lastText = snap.text
            if (sameCount >= 4) {
                AgentLog.log("界面连续 4 步没有变化，已停止（可能被卡住或有弹窗挡住）")
                endOverlay("卡住了，已停止")
                return
            }

            val remaining = MAX_STEPS - step + 1
            currentPkg = snap.pkg
            val user = buildString {
                append("用户目标：").append(goal).append("\n\n")
                if (supplements.isNotEmpty()) {
                    append("用户补充要求（最新指示，优先级高于原目标；与原目标冲突时按补充要求做）：\n")
                    for (s in supplements.takeLast(6)) append("- ").append(s).append('\n')
                    append("\n")
                }
                append("当前屏幕：\n").append(snap.text.take(6000))
                append("\n已执行的动作：\n")
                if (done.isEmpty()) {
                    append("（还没做任何动作）\n")
                } else {
                    val recent = done.takeLast(12)
                    val baseIndex = done.size - recent.size
                    for ((i, d) in recent.withIndex()) append(baseIndex + i + 1).append(". ").append(d).append('\n')
                }
                append("\n剩余步数：").append(remaining).append("\n")
                append("\n请只输出下一步动作的 JSON：")
            }

            svc.showOverlay("第 $step 步 · ${if (visionUsable) "看图思考中…" else "思考中…"}")
            var shotB64: String? = null
            if (visionUsable) {
                val jpeg = svc.captureJpeg()
                if (jpeg == null) {
                    visionUsable = false
                    AgentLog.log("截不到屏（需 Android 11+ 且系统未限制），本任务只用文字界面")
                } else {
                    shotB64 = try {
                        android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)
                    } catch (_: Throwable) {
                        null
                    }
                }
            }
            val raw: String = if (shotB64 != null) {
                try {
                    LlmClient.chatVision(cfg, system, user + "\n（本条消息附带当前屏幕截图；坐标动作 x、y 用 0~1000 归一化：左上 (0,0)，右下 (1000,1000)）", shotB64)
                } catch (t: Throwable) {
                    val msg = t.message ?: ""
                    if (msg.contains("返回 4") || msg.contains("image")) {
                        visionUsable = false
                        AgentLog.log("模型不支持看图或图片被拒（${msg.take(90)}），后续只用文字界面")
                        LlmClient.chat(cfg, system, user)
                    } else {
                        throw t
                    }
                }
            } else {
                LlmClient.chat(cfg, system, user)
            }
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
                        val risk = if (gateOn) riskReason(entry) else null
                        if (risk != null && !confirmRisk(svc, "要点「${label.take(20)}」", risk)) {
                            terminal = "已取消（$risk）"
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
                    } else {
                        val risk = if (gateOn) riskReason(entry) else null
                        if (risk != null && !confirmRisk(svc, "要在「${labelOf(entry).take(16)}」输入", risk)) {
                            terminal = "已取消（$risk）"
                        } else {
                            svc.showOverlay("第 $step 步 · 输入文字")
                            result = if (svc.inputText(entry, text)) "成功" else "失败：输入无响应"
                        }
                    }
                }

                "tap" -> {
                    val nx = action.optDouble("x", -1.0)
                    val ny = action.optDouble("y", -1.0)
                    val isLong = action.optBoolean("long", false)
                    summary = "${if (isLong) "长按" else "点击"}坐标 (${nx.toInt()}, ${ny.toInt()})"
                    if (nx.isNaN() || ny.isNaN() || nx < 0 || nx > 1000 || ny < 0 || ny > 1000) {
                        result = "失败：x、y 必须是 0~1000 的数字"
                    } else {
                        val risk = if (gateOn) "坐标手势（目标不明确）" else null
                        if (risk != null && !confirmRisk(svc, "要${if (isLong) "长按" else "点击"}屏幕坐标 (${nx.toInt()}, ${ny.toInt()})", risk)) {
                            terminal = "已取消（$risk）"
                        } else {
                            svc.showOverlay("第 $step 步 · ${if (isLong) "长按" else "点击"} (${nx.toInt()}, ${ny.toInt()})")
                            result = if (svc.tapNormalized(nx.toFloat(), ny.toFloat(), isLong)) "成功" else "失败：手势未发出"
                        }
                    }
                }

                "swipe" -> {
                    val x1 = action.optDouble("x1", -1.0)
                    val y1 = action.optDouble("y1", -1.0)
                    val x2 = action.optDouble("x2", -1.0)
                    val y2 = action.optDouble("y2", -1.0)
                    val ms = action.optInt("ms", 300)
                    summary = "滑动 (${x1.toInt()},${y1.toInt()}) → (${x2.toInt()},${y2.toInt()})"
                    if (x1.isNaN() || y1.isNaN() || x2.isNaN() || y2.isNaN() ||
                        x1 < 0 || x1 > 1000 || y1 < 0 || y1 > 1000 || x2 < 0 || x2 > 1000 || y2 < 0 || y2 > 1000) {
                        result = "失败：坐标必须是 0~1000 的数字"
                    } else {
                        val risk = if (gateOn) "坐标手势（目标不明确）" else null
                        if (risk != null && !confirmRisk(svc, "要从 (${x1.toInt()}, ${y1.toInt()}) 滑到 (${x2.toInt()}, ${y2.toInt()})", risk)) {
                            terminal = "已取消（$risk）"
                        } else {
                            svc.showOverlay("第 $step 步 · 滑动")
                            result = if (svc.swipeNormalized(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), ms)) "成功" else "失败：手势未发出"
                        }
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
                    result = "失败：不认识的 action，只允许 click/type/tap/swipe/scroll/back/home/open_app/wait/done/ask"
                }
            }

            if (terminal != null) {
                AgentLog.log(terminal)
                endOverlay(terminal)
                return
            }

            AgentLog.log("$summary → $result")
            done.add("$summary → $result")
            if (done.size > 30) done.removeAt(0)

            snap = settleSnapshot(svc, name != "wait")
        }

        AgentLog.log("已到最大步数 $MAX_STEPS，停止")
        endOverlay("到 $MAX_STEPS 步上限，已停止")
    }

    private fun confirmRisk(svc: AgentAccessibilityService, what: String, reason: String): Boolean {
        if (stopFlag.get()) return false
        svc.showOverlay("等待确认：$reason")
        AgentLog.log("需要确认：$what（检测到「$reason」）")
        return svc.askConfirm("$what\n检测到「$reason」，继续执行吗？", 30)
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
        return RISK_WORDS.firstOrNull { s.contains(it) }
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

    private fun systemPrompt(gateOn: Boolean, visionOn: Boolean): String = """
你是安卓手机操作助手。你会收到当前屏幕的元素列表，每行格式：
[编号] 文字 标记
标记：点=可点击  填=可输入文字  滚=可滑动  √=已选中  □=可勾选
没有标记的纯文字是屏幕内容（只能读）；要操作它，请点相邻带「点」的元素。
${if (visionOn) "这条消息还附带一张当前屏幕的截图（1280 宽 JPEG）。截图和文字列表描述的是同一个屏幕：文字列表用来精确找编号元素，截图用来看布局、图片、图标和文字列表读不到的内容。" else ""}

你每次只输出一个 JSON 对象，代表一步动作。不要输出任何解释，不要用 Markdown 代码块。
可用动作：
{"action":"click","id":编号}
{"action":"type","id":编号,"text":"要输入的内容"}
{"action":"tap","x":500,"y":820}
{"action":"tap","x":500,"y":820,"long":true}
{"action":"swipe","x1":500,"y1":800,"x2":500,"y2":300,"ms":300}
{"action":"scroll","direction":"down"}
{"action":"back"}
{"action":"home"}
{"action":"open_app","text":"应用名"}
{"action":"wait","seconds":2}
{"action":"done","text":"一句话说明结果"}
{"action":"ask","text":"需要用户做什么"}
tap / swipe 的 x、y 是 0~1000 的归一化坐标：屏幕左上角 (0,0)，右下角 (1000,1000)，x 向右增大，y 向下增大。

规则：
1. 每次只做一步，做完会给你新的屏幕元素列表。
2. 只能使用列表里真实出现的编号，不能编造。没有编号的东西不要点。
3. type 会先聚焦输入框并整体替换里面的内容，输入前不用再点它。如果输入后界面没变，可能是没点中输入框：先 click 输入框，再 type。
4. 动作执行后如果界面和上一步完全一样，说明这一步没生效或点错了入口：立刻换一个元素、先 scroll 找、或 back 回上一层，不要重复同一个动作。
5. 目标元素不在当前列表里：先 scroll（down 往下看 / up 往上看）；还没有就 back 退到上一层再找；不要原地不动。
6. 如果当前应用是 com.phoneagent.app（就是本 App 自己），马上 open_app 或 home 离开它。
7. 复杂目标先在脑子里拆成 2~3 段路线（例如：打开微信 → 搜索联系人 → 发消息），每次动作都要向目标推进一步。
8. 出现权限/确认弹窗时先处理弹窗（如 允许 / 仅在使用时允许 / 我知道了）；系统可能会弹确认框请用户确认，按提示点继续即可。
9. 目标完成后必须输出 done，text 用一句话说清结果。
10. ${if (gateOn) "发送、支付、授权、删除、密码框、验证码等重要操作照常执行，执行前系统会自动弹出确认框让用户点「继续执行」或「取消」，不要因为这些停下来；只有人脸、指纹等必须本人完成的才输出 ask。" else "当前「受限操作确认」已关闭：发送、支付、下单、授权、允许、安装、删除、密码框、验证码等都由你直接操作，不要因为这些暂停，也不要输出 ask；只在确实需要人（如人脸识别、指纹）时才 ask。"}
11. 用户消息里有「剩余步数」。剩余 <= 3 时，尽快 done 或 ask，不要开始新的复杂步骤。
12. 用最少的步骤完成目标。
13. 如果「用户补充要求」不为空，它是用户中途插进来改主意或加条件：按补充要求调整后续动作；已经做完的合理步骤不用重做。补充要求不需要你用 click/type 去界面里找，直接按它改变计划即可。
14. 点按优先级：能用列表里的编号元素（click / type）就用编号——最准；列表里没有目标，或页面几乎没有文字元素（游戏、画布、自绘界面、图片按钮），或编号元素点了没反应时，用截图 + tap / swipe 坐标动作。坐标要对照截图仔细估算中心点（弹窗、按钮、复选框、输入框都行）。
15. 用 swipe 可以滚动截图里看到的列表或翻页：往下看内容就手指从下往上滑（如 x1=500,y1=800 → x2=500,y2=300）；左右滑屏同理。一次没变化就换起点/终点或改用 scroll。
16. 坐标动作执行后，下一步的截图/界面会告诉你结果；如果界面没变化，不要重复同一个坐标，先重新看截图定位。坐标动作不要用来点付款、删除等敏感按钮，除非用户目标明确要求（系统会弹确认框）。
    """.trimIndent()
}
