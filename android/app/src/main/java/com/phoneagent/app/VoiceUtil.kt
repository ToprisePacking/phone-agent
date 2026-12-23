package com.phoneagent.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import java.nio.ByteBuffer
import java.nio.ByteOrder

object VoiceUtil {
    private fun candidates(ctx: Context): List<ComponentName> {
        return try {
            ctx.packageManager.queryIntentServices(Intent("android.speech.RecognitionService"), 0)
                .mapNotNull { ri -> ri.serviceInfo?.let { ComponentName(it.packageName, it.name) } }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun isGooglePackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("google") || p.contains("android.vending") || p.contains("gms")
    }

    // 选一个非谷歌的系统语音引擎（带缓存）
    fun pickComponent(ctx: Context): ComponentName? {
        val nonGoogle = candidates(ctx).filter { !isGooglePackage(it.packageName) }
        val cached = Prefs.getVoiceEngine(ctx)
        if (cached.isNotEmpty()) {
            val c = nonGoogle.firstOrNull { it.flattenToString() == cached || it.flattenToShortString() == cached }
            if (c != null) return c
        }
        val chosen = nonGoogle.firstOrNull() ?: return null
        Prefs.setVoiceEngine(ctx, chosen.flattenToString())
        return chosen
    }

    fun labelOf(ctx: Context, c: ComponentName): String {
        return try {
            val ri = ctx.packageManager.resolveService(Intent("android.speech.RecognitionService").setComponent(c), 0)
            ri?.loadLabel(ctx.packageManager)?.toString()?.takeIf { it.isNotBlank() } ?: c.packageName
        } catch (_: Throwable) {
            c.packageName
        }
    }

    // 16k 单声道 PCM16 → WAV
    fun wavBytes(pcm: ByteArray): ByteArray {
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

    // ---------------- 语音识别路由（App 内与顶部条共用） ----------------
    // 0 = 专用 ASR 接口（下面填的 base+model，OpenAI 兼容 /audio/transcriptions）
    // 1 = DeepSeek 官方语音识别（用上方 DeepSeek Key，POST /v1/tools/asr，零配置）
    // -1 = 没有可用接口，只能走手机自带非谷歌语音引擎

    // route==1 时用哪个 key：优先专用 ASR Key，否则用主 Key
    private fun route1Key(ctx: Context): String {
        val asrKey = Prefs.getAsrKey(ctx).trim()
        if (asrKey.isNotEmpty()) return asrKey
        return Prefs.getKey(ctx).trim()
    }

    // route==1 时用哪个 host：DeepSeek 模式用主 Base URL；否则用官方地址
    private fun route1Base(ctx: Context): String {
        val base = Prefs.getBaseUrl(ctx).trim()
        return if (base.contains("deepseek", ignoreCase = true)) base else "https://api.deepseek.com"
    }

    fun route(ctx: Context): Int {
        val base = Prefs.getAsrBase(ctx).trim()
        val model = Prefs.getAsrModel(ctx).trim()
        if (base.isNotEmpty() && model.isNotEmpty()) return 0
        if (Prefs.getProvider(ctx) == "deepseek" && Prefs.getKey(ctx).trim().isNotEmpty()) return 1
        if (Prefs.getAsrKey(ctx).trim().isNotEmpty()) return 1
        return -1
    }

    fun transcribe(ctx: Context, wav: ByteArray): String {
        return when (route(ctx)) {
            0 -> {
                val base = Prefs.getAsrBase(ctx).trim()
                val key = Prefs.getAsrKey(ctx).trim().ifEmpty {
                    if (base.contains("deepseek", ignoreCase = true)) Prefs.getKey(ctx).trim() else ""
                }
                AsrClient.transcribe(base, key, Prefs.getAsrModel(ctx).trim(), wav)
            }
            1 -> AsrClient.transcribeDeepSeek(route1Base(ctx), route1Key(ctx), wav)
            else -> throw RuntimeException("没有可用语音识别：填 DeepSeek Key，或在下面填 ASR 接口")
        }
    }

    fun routeLabel(ctx: Context): String {
        return when (route(ctx)) {
            0 -> "自定义 ASR 接口（${Prefs.getAsrModel(ctx).trim()}）"
            1 -> "DeepSeek 语音识别（用你的 DeepSeek Key，/v1/tools/asr）"
            else -> {
                val c = pickComponent(ctx)
                if (c != null) "手机自带语音引擎（${labelOf(ctx, c)}）" else "未配置（没有 DeepSeek Key，也没填 ASR 接口）"
            }
        }
    }
}
