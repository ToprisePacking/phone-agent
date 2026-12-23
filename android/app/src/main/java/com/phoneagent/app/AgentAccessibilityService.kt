package com.phoneagent.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView

class AgentAccessibilityService : AccessibilityService() {

    class NodeEntry(val id: Int, val node: AccessibilityNodeInfo)

    class Snapshot(val text: String, val entries: List<NodeEntry>)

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
    private var overlayRoot: LinearLayout? = null
    private var overlayText: TextView? = null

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
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        hideOverlay()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        hideOverlay()
        super.onDestroy()
    }

    // ---------------- 读取界面 ----------------

    fun takeSnapshot(): Snapshot {
        val entries = ArrayList<NodeEntry>()
        val sb = StringBuilder()
        val root: AccessibilityNodeInfo? = try {
            rootInActiveWindow
        } catch (_: Throwable) {
            null
        }
        if (root == null) {
            return Snapshot("（当前没有可读取的界面，可能在切换中）\n", entries)
        }
        sb.append("当前应用：").append(root.packageName?.toString().orEmpty()).append('\n')

        val cands = ArrayList<Cand>()
        try {
            gather(root, cands, 0, intArrayOf(0))
        } catch (_: Throwable) {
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
            if (kept.size >= 110) break
        }

        for (c in kept) {
            val id = entries.size + 1
            entries.add(NodeEntry(id, c.node))
            sb.append('[').append(id).append("] ")
            if (c.label.isEmpty()) {
                sb.append(simpleClass(c.node.className?.toString()))
            } else {
                sb.append('"').append(c.label.take(70)).append('"')
            }
            if (c.flags.isNotEmpty()) sb.append(' ').append(c.flags)
            sb.append(" @").append(c.centerX).append(',').append(c.centerY).append('\n')
            if (sb.length > 6500) {
                sb.append("…（元素过多，已截断）\n")
                break
            }
        }
        if (entries.isEmpty()) sb.append("（屏幕上没有可识别的文字或控件）\n")
        return Snapshot(sb.toString(), entries)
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
                    if (clickable) marks.add("可点")
                    if (editable) marks.add("输入框")
                    if (scrollable) marks.add("可滚动")
                    if (checkable) marks.add("checked=" + node.isChecked)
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

    fun tapAt(x: Float, y: Float): Boolean {
        return try {
            val path = Path()
            path.moveTo(x, y)
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
                .build()
            dispatchGesture(gesture, null, null)
        } catch (_: Throwable) {
            false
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
        return try {
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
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
        try {
            if (node.isScrollable && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                val r = findScrollable(c)
                if (r != null) return r
            }
        } catch (_: Throwable) {
        }
        return null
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

    // ---------------- 状态悬浮条 ----------------

    fun showOverlay(text: String) {
        main.post {
            try {
                if (overlayRoot == null) {
                    val wm = getSystemService(WINDOW_SERVICE) as WindowManager
                    val ll = LinearLayout(this)
                    ll.orientation = LinearLayout.HORIZONTAL
                    ll.gravity = Gravity.CENTER_VERTICAL
                    ll.setPadding(dp(14), 0, 0, 0)
                    val bg = GradientDrawable()
                    bg.setColor(0xE61F2937.toInt())
                    bg.cornerRadius = dp(24).toFloat()
                    ll.background = bg
                    ll.elevation = dp(6).toFloat()

                    val tv = TextView(this)
                    tv.setTextColor(0xFFFFFFFF.toInt())
                    tv.textSize = 13f
                    tv.maxWidth = dp(200)
                    tv.maxLines = 1
                    tv.ellipsize = TextUtils.TruncateAt.END
                    tv.setPadding(dp(2), dp(10), dp(2), dp(10))
                    overlayText = tv
                    ll.addView(tv)

                    val stop = TextView(this)
                    stop.text = "停止"
                    stop.setTextColor(0xFFFF8080.toInt())
                    stop.textSize = 13f
                    stop.setPadding(dp(12), dp(10), dp(12), dp(10))
                    stop.setOnClickListener { AgentEngine.requestStop() }
                    ll.addView(stop)

                    val lp = WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT
                    )
                    lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    lp.y = dp(44)
                    wm.addView(ll, lp)
                    overlayRoot = ll
                }
                overlayText?.text = text
            } catch (_: Throwable) {
            }
        }
    }

    fun hideOverlay() {
        main.post {
            try {
                overlayRoot?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
            } catch (_: Throwable) {
            }
            overlayRoot = null
            overlayText = null
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
