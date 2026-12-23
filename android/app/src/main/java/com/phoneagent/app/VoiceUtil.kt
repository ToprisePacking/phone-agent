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
}
