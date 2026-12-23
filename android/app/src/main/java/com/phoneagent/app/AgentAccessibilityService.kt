package com.phoneagent.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.view.Display
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.LinearLayout
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class AgentAccessibilityService : AccessibilityService() {

    class NodeEntry(val id: Int, val node: AccessibilityNodeInfo)

    class Snapshot(val text: String, val entries: List<NodeEntry>, val pkg: String)

    private class Cand(
        val node: AccessibilityNodeInfo,
        val label: String,
        val flags: String,
        val rect: Rect,
        val clickable: Boolean,
        val centerX: Int,
        val centerY: Int
    )

    private val main = Handler(Looper.getMainLooper())
    private var confirmRoot: LinearLayout? = null

    // 顶部常驻条
    private var barRoot: LinearLayout? = null
    private var barText: TextView? = null
    private var barMic: TextView? = null
    private var barStop: TextView? = null
    private var barStatus: String = "替你点 · 空闲"
    private var barMode: String = "idle" // idle | run
    @Volatile
    private var barPersistent: Boolean = true

    // 顶部条语音
    private var barVoiceMode = 0 // 0=空闲 1=录音(ASR接口) 2=系统语音识别
    private var barAudioRecord: AudioRecord? = null
    @Volatile
    private var barRecording = false
    private val barPcm = ByteArrayOutputStream()
    private var barRecognizer: SpeechRecognizer? = null

    companion object {
        @Volatile
        var instance: AgentAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            serviceInfo = serviceInfo?.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                        AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                        AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            }
        } catch (_: Throwable) {
        }
        AgentLog.log("无障碍服务已连接")
        barPersistent = Prefs.isBarEnabled(this)
        barStatus = "替你点 · 空闲"
        barMode = "idle"
        main.post {
            if (barPersistent) {
                ensureBar()
                refreshBar()
            }
        }
    }

    // 界面变化事件计数，供引擎判断“动作后界面有没有动、动完了没有”
    @Volatile
    var lastUiEventAt: Long = 0L
        private set

    @Volatile
    var uiEvents: Long = 0L
        private set

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastUiEventAt = SystemClock.uptimeMillis()
        uiEvents++
    }

    override fun onInterrupt() {
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        main.post { removeBarNow() }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        main.post { removeBarNow() }
        super.onDestroy()
    }

    // ---------------- 读取界面 ----------------

    fun takeSnapshot(): Snapshot {
        val entries = ArrayList<NodeEntry>()
        val sb = StringBuilder()

        // 只取应用窗口（跳过输入法键盘窗口、系统栏），按层级从上到下
        val roots = ArrayList<AccessibilityNodeInfo>()
        try {
            val wins = windows
            if (wins != null) {
                val ordered = wins
                    .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                    .sortedByDescending { it.layer }
                for (w in ordered) {
                    val r = try {
                        w.root
                    } catch (_: Throwable) {
                        null
                    } ?: continue
                    if (r.packageName?.toString() == "com.android.systemui") continue
                    roots.add(r)
                }
            }
        } catch (_: Throwable) {
        }
        if (roots.isEmpty()) {
            val active = try {
                rootInActiveWindow
            } catch (_: Throwable) {
                null
            }
            if (active != null) roots.add(active)
        }
        if (roots.isEmpty()) {
            return Snapshot("（当前没有可读取的界面，可能在切换中）\n", entries, "")
        }
        val names = roots.mapNotNull { it.packageName?.toString() }.distinct()
        val pkg = names.firstOrNull().orEmpty()
        sb.append("当前应用：").append(names.joinToString(", ")).append('\n')

        val cands = ArrayList<Cand>()
        for (r in roots) {
            try {
                gather(r, cands, 0, intArrayOf(0))
            } catch (_: Throwable) {
            }
            if (cands.size >= 220) break
        }

        val seenKey = HashSet<String>()
        val kept = ArrayList<Cand>()
        for (c in cands) {
            val labelBase = if (c.label.isEmpty()) simpleClass(c.node.className?.toString()) else c.label
            val key = labelBase + "|" + c.flags + "|" + c.rect.toShortString()
            if (!seenKey.add(key)) continue
            if (!c.clickable && c.label.isNotEmpty()) {
                var covered = false
                for (k in kept) {
                    if (k.clickable && k.label == c.label && k.rect.contains(c.rect)) {
                        covered = true
                        break
                    }
                }
                if (covered) continue
            }
            kept.add(c)
            if (kept.size >= 80) break
        }

        for (c in kept) {
            val id = entries.size + 1
            entries.add(NodeEntry(id, c.node))
            sb.append('[').append(id).append("] ")
            if (c.label.isEmpty()) {
                sb.append(simpleClass(c.node.className?.toString()))
            } else {
                sb.append(c.label.take(48))
            }
            if (c.flags.isNotEmpty()) sb.append(' ').append(c.flags)
            sb.append('\n')
            if (sb.length > 4200) {
                sb.append("…（元素过多，已截断）\n")
                break
            }
        }
        if (entries.isEmpty()) sb.append("（屏幕上没有可识别的文字或控件）\n")
        return Snapshot(sb.toString(), entries, pkg)
    }

    private fun gather(node: AccessibilityNodeInfo, out: MutableList<Cand>, depth: Int, counter: IntArray) {
        if (out.size >= 220 || depth > 40 || counter[0] > 800) return
        counter[0]++
        try {
            if (node.isVisibleToUser) {
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val hint = if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString()?.trim().orEmpty() else ""
                val editable = node.isEditable
                val scrollable = node.isScrollable
                val checkable = node.isCheckable
                val clickable = node.isClickable
                val label = when {
                    node.isPassword -> "[密码框]"
                    text.isNotEmpty() -> text
                    desc.isNotEmpty() -> desc
                    hint.isNotEmpty() -> hint
                    else -> ""
                }
                if (label.isNotEmpty() || editable || scrollable) {
                    val marks = ArrayList<String>()
                    if (clickable) marks.add("点")
                    if (editable) marks.add("填")
                    if (scrollable) marks.add("滚")
                    if (checkable) marks.add(if (node.isChecked) "√" else "□")
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    out.add(Cand(node, label, marks.joinToString(","), r, clickable, r.centerX(), r.centerY()))
                }
            }
        } catch (_: Throwable) {
        }
        try {
            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                gather(c, out, depth + 1, counter)
                if (out.size >= 220) break
            }
        } catch (_: Throwable) {
        }
    }

    private fun simpleClass(name: String?): String {
        if (name.isNullOrEmpty()) return "控件"
        return name.substringAfterLast('.')
    }

    // ---------------- 执行动作 ----------------

    fun clickEntry(entry: NodeEntry): Boolean {
        try {
            entry.node.refresh()
        } catch (_: Throwable) {
        }
        var cur: AccessibilityNodeInfo? = entry.node
        var depth = 0
        while (cur != null && depth < 6) {
            try {
                if (cur.isEnabled && cur.isClickable) {
                    if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                }
            } catch (_: Throwable) {
            }
            cur = try {
                cur.parent
            } catch (_: Throwable) {
                null
            }
            depth++
        }
        return tap(entry.node)
    }

    private fun tap(node: AccessibilityNodeInfo): Boolean {
        val r = Rect()
        try {
            node.getBoundsInScreen(r)
        } catch (_: Throwable) {
            return false
        }
        return tapAt(r.centerX().toFloat(), r.centerY().toFloat())
    }

    fun tapAt(x: Float, y: Float): Boolean = tapPx(x, y, 70L)

    private fun tapPx(x: Float, y: Float, durationMs: Long): Boolean {
        return try {
            val path = Path()
            path.moveTo(x, y)
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(20L, 3000L)))
                .build()
            dispatchGesture(gesture, null, null)
        } catch (_: Throwable) {
            false
        }
    }

    // 归一化坐标（0~1000，左上为原点）→ 屏幕像素，供看图模式点按/长按
    fun tapNormalized(nx: Float, ny: Float, long: Boolean = false): Boolean {
        val dm = resources.displayMetrics
        return tapPx(nx / 1000f * dm.widthPixels, ny / 1000f * dm.heightPixels, if (long) 650L else 70L)
    }

    // 归一化坐标滑动/拖拽
    fun swipeNormalized(x1: Float, y1: Float, x2: Float, y2: Float, ms: Int = 300): Boolean {
        val dm = resources.displayMetrics
        return try {
            val path = Path()
            path.moveTo(x1 / 1000f * dm.widthPixels, y1 / 1000f * dm.heightPixels)
            path.lineTo(x2 / 1000f * dm.widthPixels, y2 / 1000f * dm.heightPixels)
            val stroke = GestureDescription.StrokeDescription(path, 0, ms.coerceIn(60, 3000).toLong())
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {
            false
        }
    }

    // 无障碍截屏（Android 11+，不需要 MediaProjection；个别页面禁止截屏会返回 null）
    @Volatile
    var lastShotAt: Long = 0L
        private set

    fun captureJpeg(maxDim: Int = 1280, quality: Int = 60): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val latch = CountDownLatch(1)
        var shot: Bitmap? = null
        try {
            val cb = object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    var hb: HardwareBuffer? = null
                    try {
                        hb = screenshot.hardwareBuffer
                        val b = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                        if (b != null) shot = b.copy(Bitmap.Config.ARGB_8888, false)
                    } catch (_: Throwable) {
                    } finally {
                        try {
                            hb?.close()
                        } catch (_: Throwable) {
                        }
                        latch.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    latch.countDown()
                }
            }
            val direct = java.util.concurrent.Executor { r -> r.run() }
            takeScreenshot(Display.DEFAULT_DISPLAY, direct, cb)
        } catch (_: Throwable) {
            return null
        }
        try {
            latch.await(2500, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        }
        val src = shot ?: return null
        return try {
            val w = src.width
            val h = src.height
            if (w <= 0 || h <= 0) return null
            val scale = minOf(1f, maxDim.toFloat() / maxOf(w, h))
            val out = if (scale < 1f) Bitmap.createScaledBitmap(src, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), true) else src
            val baos = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 90), baos)
            if (out !== src) out.recycle()
            src.recycle()
            lastShotAt = SystemClock.uptimeMillis()
            baos.toByteArray()
        } catch (_: Throwable) {
            null
        }
    }

    fun inputText(entry: NodeEntry, text: String): Boolean {
        try {
            entry.node.refresh()
        } catch (_: Throwable) {
        }
        val target = findEditable(entry.node) ?: entry.node
        try {
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        } catch (_: Throwable) {
        }
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        try {
            if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        } catch (_: Throwable) {
        }
        // 兜底：写入剪贴板后粘贴（部分 WebView / 定制输入框不支持 SET_TEXT）
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("agent", text))
            Thread.sleep(150)
            target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (_: Throwable) {
            false
        }
    }

    private fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        try {
            if (node.isEditable) return node
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(node)
            var visited = 0
            while (queue.isNotEmpty() && visited < 60) {
                val n = queue.removeFirst()
                visited++
                if (n.isEditable) return n
                for (i in 0 until n.childCount) {
                    val c = n.getChild(i) ?: continue
                    queue.add(c)
                }
            }
        } catch (_: Throwable) {
        }
        return null
    }

    fun scroll(direction: String): Boolean {
        val down = direction != "up"
        val root = try {
            rootInActiveWindow
        } catch (_: Throwable) {
            null
        }
        if (root != null) {
            val scrollable = findScrollable(root)
            if (scrollable != null) {
                val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                try {
                    if (scrollable.performAction(action)) return true
                } catch (_: Throwable) {
                }
            }
        }
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val fromY = if (down) dm.heightPixels * 0.72f else dm.heightPixels * 0.28f
        val toY = if (down) dm.heightPixels * 0.28f else dm.heightPixels * 0.72f
        return try {
            val path = Path()
            path.moveTo(cx, fromY)
            path.lineTo(cx, toY)
            val stroke = GestureDescription.StrokeDescription(path, 0, 350)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        } catch (_: Throwable) {
            false
        }
    }

    private fun findScrollable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val found = ArrayList<AccessibilityNodeInfo>()
        collectScrollable(node, found, 0)
        if (found.isEmpty()) return null
        var best: AccessibilityNodeInfo? = null
        var bestArea = -1L
        for (n in found) {
            try {
                val r = Rect()
                n.getBoundsInScreen(r)
                val area = r.width().toLong() * r.height().toLong()
                if (area > bestArea) {
                    bestArea = area
                    best = n
                }
            } catch (_: Throwable) {
            }
        }
        return best ?: found[0]
    }

    private fun collectScrollable(node: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (out.size >= 40 || depth > 40) return
        try {
            if (node.isScrollable && node.isVisibleToUser) out.add(node)
            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                collectScrollable(c, out, depth + 1)
                if (out.size >= 40) break
            }
        } catch (_: Throwable) {
        }
    }

    fun pressBack(): Boolean = try {
        performGlobalAction(GLOBAL_ACTION_BACK)
    } catch (_: Throwable) {
        false
    }

    fun pressHome(): Boolean = try {
        performGlobalAction(GLOBAL_ACTION_HOME)
    } catch (_: Throwable) {
        false
    }

    fun openApp(name: String): Boolean {
        val q = name.trim().lowercase()
        if (q.isEmpty()) return false
        return try {
            val intent = Intent(Intent.ACTION_MAIN, null)
            intent.addCategory(Intent.CATEGORY_LAUNCHER)
            val list = packageManager.queryIntentActivities(intent, 0)
            val hit = list.firstOrNull {
                try {
                    it.loadLabel(packageManager).toString().lowercase().contains(q)
                } catch (_: Throwable) {
                    false
                }
            } ?: list.firstOrNull { it.activityInfo.packageName.lowercase().contains(q) }
            if (hit == null) return false
            val launch = packageManager.getLaunchIntentForPackage(hit.activityInfo.packageName) ?: return false
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launch)
            true
        } catch (_: Throwable) {
            false
        }
    }

    // ---------------- 顶部常驻悬浮条（状态 + 语音 + 停止） ----------------

    fun ensureBar() {
        if (barRoot != null) return
        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val ll = LinearLayout(this)
            ll.orientation = LinearLayout.HORIZONTAL
            ll.gravity = Gravity.CENTER_VERTICAL
            ll.setPadding(dp(14), 0, dp(2), 0)
            ll.background = GradientDrawable().apply {
                setColor(0xE61F2937.toInt())
                cornerRadius = dp(24).toFloat()
            }
            ll.elevation = dp(6).toFloat()

            val tv = TextView(this)
            tv.setTextColor(0xFFFFFFFF.toInt())
            tv.textSize = 13f
            tv.maxWidth = dp(168)
            tv.maxLines = 1
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.setPadding(dp(2), dp(10), dp(2), dp(10))
            barText = tv
            ll.addView(tv)

            val mic = TextView(this)
            mic.text = "说"
            mic.setTextColor(0xFFFFD166.toInt())
            mic.textSize = 13f
            mic.setPadding(dp(12), dp(10), dp(12), dp(10))
            mic.setOnClickListener { onBarMicTap() }
            barMic = mic
            ll.addView(mic)

            val stop = TextView(this)
            stop.text = "停"
            stop.setTextColor(0xFFFF8080.toInt())
            stop.textSize = 13f
            stop.setPadding(dp(6), dp(10), dp(14), dp(10))
            stop.setOnClickListener { AgentEngine.requestStop() }
            barStop = stop
            ll.addView(stop)

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            lp.y = dp(40)
            wm.addView(ll, lp)
            barRoot = ll
            refreshBar()
        } catch (_: Throwable) {
        }
    }

    private fun refreshBar() {
        val t = barText ?: return
        t.text = barStatus
        barMic?.text = if (barVoiceMode == 1 || barVoiceMode == 2) "结束" else "说"
        barStop?.visibility = if (barMode == "run") View.VISIBLE else View.GONE
    }

    private fun removeBarNow() {
        try {
            barRoot?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
        } catch (_: Throwable) {
        }
        barRoot = null
        barText = null
        barMic = null
        barStop = null
    }

    // 引擎进度/状态（主线程调用由内部 post 保证）
    fun showOverlay(text: String) {
        barStatus = text
        barMode = if (AgentEngine.isRunning()) "run" else "idle"
        main.post {
            if (barPersistent) ensureBar()
            refreshBar()
        }
    }

    // 任务结束：回到空闲态（顶部条常驻，不销毁）
    fun hideOverlay() {
        barStatus = if (AgentEngine.isRunning()) barStatus else "替你点 · 空闲"
        barMode = if (AgentEngine.isRunning()) "run" else "idle"
        main.post {
            if (barPersistent) {
                ensureBar()
                refreshBar()
            } else {
                removeBarNow()
            }
        }
    }

    // App 内语音时的临时提示（不动 barMode）
    fun hud(text: String) {
        barStatus = text
        main.post { if (barRoot != null) refreshBar() }
    }

    fun hudReset() {
        barStatus = if (AgentEngine.isRunning()) "任务进行中" else "替你点 · 空闲"
        barMode = if (AgentEngine.isRunning()) "run" else "idle"
        main.post { if (barRoot != null) refreshBar() }
    }

    // App 里切换「顶部悬浮条」开关
    fun applyBarSetting() {
        barPersistent = Prefs.isBarEnabled(this)
        main.post {
            if (barPersistent) {
                ensureBar()
                refreshBar()
            } else {
                removeBarNow()
            }
        }
    }

    // ------- 顶部条语音：空闲时开新任务；任务运行中说 = 补充要求 -------

    private fun onBarMicTap() {
        if (barVoiceMode != 0) {
            if (barVoiceMode == 1) finishBarRecording() else cancelBarRecognizer()
            return
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            barStatus = "先在 App 里点「语音」授权麦克风"
            main.post { refreshBar() }
            return
        }
        if (VoiceUtil.route(this) >= 0) startBarRecording() else startBarSystemRecognizer()
    }

    private fun startBarRecording() {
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
            barStatus = "麦克风打不开"
            main.post { refreshBar() }
            return
        }
        barPcm.reset()
        barRecording = true
        try {
            r.startRecording()
        } catch (_: Throwable) {
            barRecording = false
            r.release()
            barStatus = "录音启动失败"
            main.post { refreshBar() }
            return
        }
        barAudioRecord = r
        barVoiceMode = 1
        barStatus = "正在听……说完点「结束」"
        main.post { refreshBar() }
        Thread {
            val buf = ShortArray(1600)
            try {
                while (barRecording) {
                    val n = r.read(buf, 0, buf.size)
                    if (n > 0) {
                        val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until n) bb.putShort(buf[i])
                        synchronized(barPcm) { barPcm.write(bb.array()) }
                    }
                }
            } catch (_: Throwable) {
            }
        }.apply { name = "bar-voice-rec" }.start()
    }

    private fun finishBarRecording() {
        barRecording = false
        val r = barAudioRecord
        barAudioRecord = null
        try {
            r?.stop()
        } catch (_: Throwable) {
        }
        try {
            r?.release()
        } catch (_: Throwable) {
        }
        val pcm = synchronized(barPcm) { barPcm.toByteArray() }
        barVoiceMode = 0
        if (pcm.size < 16000) {
            barStatus = "太短了，再说一次"
            main.post { refreshBar() }
            return
        }
        barStatus = "识别中……"
        main.post { refreshBar() }
        val ctx = applicationContext
        val modeLabel = if (VoiceUtil.route(this) == 1) "DeepSeek 语音识别" else "ASR 接口"
        Thread {
            try {
                val text = VoiceUtil.transcribe(ctx, VoiceUtil.wavBytes(pcm))
                main.post { handleBarVoice(text) }
            } catch (t: Throwable) {
                barStatus = "${modeLabel}失败：${t.message ?: "网络错误"}"
                main.post { refreshBar() }
            }
        }.apply { name = "bar-voice-asr" }.start()
    }

    private fun startBarSystemRecognizer() {
        val comp = VoiceUtil.pickComponent(this)
        if (comp == null) {
            barStatus = "没有可用语音识别：填 DeepSeek Key 或 ASR 接口"
            main.post { refreshBar() }
            return
        }
        try {
            barRecognizer?.destroy()
        } catch (_: Throwable) {
        }
        val r = try {
            SpeechRecognizer.createSpeechRecognizer(this, comp)
        } catch (_: Throwable) {
            null
        }
        if (r == null) {
            barStatus = "语音引擎启动失败"
            main.post { refreshBar() }
            return
        }
        barRecognizer = r
        barVoiceMode = 2
        barStatus = "正在听……（${VoiceUtil.labelOf(this, comp)}）"
        refreshBar()
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}

            override fun onBeginningOfSpeech() {}

            override fun onRmsChanged(rmsdB: Float) {}

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                barStatus = "识别中……"
                refreshBar()
            }

            override fun onError(error: Int) {
                barStatus = "语音识别失败（$error）"
                resetBarRecognizer()
                refreshBar()
            }

            override fun onResults(results: Bundle?) {
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                resetBarRecognizer()
                handleBarVoice(t)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (t.isNotEmpty()) {
                    barStatus = "听：$t"
                    refreshBar()
                }
            }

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
            r.startListening(intent)
        } catch (t: Throwable) {
            barStatus = "语音引擎启动失败：${t.message ?: ""}"
            resetBarRecognizer()
            refreshBar()
        }
    }

    private fun cancelBarRecognizer() {
        try {
            barRecognizer?.cancel()
        } catch (_: Throwable) {
        }
        resetBarRecognizer()
        barStatus = if (AgentEngine.isRunning()) "任务进行中" else "已取消"
        main.post { refreshBar() }
    }

    private fun resetBarRecognizer() {
        try {
            barRecognizer?.destroy()
        } catch (_: Throwable) {
        }
        barRecognizer = null
        barVoiceMode = 0
    }

    private fun handleBarVoice(text: String) {
        val t = text.trim()
        if (t.isEmpty()) {
            barStatus = "没听清，再说一次"
            refreshBar()
            return
        }
        if (AgentEngine.isRunning()) {
            AgentEngine.supplement(t)
            barStatus = "已补充：${t.take(18)}"
            barMode = "run"
        } else {
            barStatus = "开始：${t.take(18)}"
            barMode = "run"
            AgentEngine.start(applicationContext, t)
        }
        refreshBar()
    }

    // 敏感操作确认框：阻塞调用线程直到用户点「继续执行」/「取消」或超时
    fun askConfirm(message: String, timeoutSec: Int = 30): Boolean {
        val latch = CountDownLatch(1)
        val result = AtomicBoolean(false)
        main.post {
            try {
                val wm = getSystemService(WINDOW_SERVICE) as WindowManager
                removeConfirmView()
                val ll = LinearLayout(this)
                ll.orientation = LinearLayout.VERTICAL
                ll.setPadding(dp(16), dp(14), dp(16), dp(8))
                ll.background = GradientDrawable().apply {
                    setColor(0xF7FFFFFF.toInt())
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), 0xFFE5E7EB.toInt())
                }
                ll.elevation = dp(10).toFloat()

                val tv = TextView(this)
                tv.text = message
                tv.textSize = 14f
                tv.setTextColor(0xFF111827.toInt())
                tv.maxWidth = dp(260)
                ll.addView(tv)

                val row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = Gravity.END

                val cancel = TextView(this)
                cancel.text = "取消"
                cancel.textSize = 14f
                cancel.setTextColor(0xFF6B7280.toInt())
                cancel.setPadding(dp(16), dp(12), dp(12), dp(8))
                cancel.setOnClickListener {
                    result.set(false)
                    removeConfirmView()
                    latch.countDown()
                }

                val ok = TextView(this)
                ok.text = "继续执行"
                ok.textSize = 14f
                ok.setTextColor(0xFF2563EB.toInt())
                ok.setPadding(dp(16), dp(12), dp(12), dp(8))
                ok.setOnClickListener {
                    result.set(true)
                    removeConfirmView()
                    latch.countDown()
                }

                row.addView(cancel)
                row.addView(ok)
                ll.addView(row)

                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                )
                lp.gravity = Gravity.CENTER
                wm.addView(ll, lp)
                confirmRoot = ll
            } catch (_: Throwable) {
                latch.countDown()
            }
        }
        val answered = try {
            latch.await(timeoutSec.toLong(), TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            false
        }
        main.post { removeConfirmView() }
        return answered && result.get()
    }

    private fun removeConfirmView() {
        try {
            confirmRoot?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
        } catch (_: Throwable) {
        }
        confirmRoot = null
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
