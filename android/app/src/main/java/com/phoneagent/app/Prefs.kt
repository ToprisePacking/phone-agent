package com.phoneagent.app

import android.content.Context

object Prefs {
    private const val NAME = "agent_prefs"

    private fun sp(c: Context) = c.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun getProvider(c: Context): String = sp(c).getString("provider", "deepseek") ?: "deepseek"

    fun setProvider(c: Context, v: String) {
        sp(c).edit().putString("provider", v).apply()
    }

    fun getKey(c: Context): String = sp(c).getString("api_key", "") ?: ""

    fun setKey(c: Context, v: String) {
        sp(c).edit().putString("api_key", v).apply()
    }

    fun getModel(c: Context): String = sp(c).getString("model", "") ?: ""

    fun setModel(c: Context, v: String) {
        sp(c).edit().putString("model", v).apply()
    }

    fun getBaseUrl(c: Context): String = sp(c).getString("base_url", "") ?: ""

    fun setBaseUrl(c: Context, v: String) {
        sp(c).edit().putString("base_url", v).apply()
    }

    fun getAsrBase(c: Context): String = sp(c).getString("asr_base", "") ?: ""

    fun setAsrBase(c: Context, v: String) {
        sp(c).edit().putString("asr_base", v).apply()
    }

    fun getAsrKey(c: Context): String = sp(c).getString("asr_key", "") ?: ""

    fun setAsrKey(c: Context, v: String) {
        sp(c).edit().putString("asr_key", v).apply()
    }

    fun getAsrModel(c: Context): String = sp(c).getString("asr_model", "") ?: ""

    fun setAsrModel(c: Context, v: String) {
        sp(c).edit().putString("asr_model", v).apply()
    }

    fun getVoiceEngine(c: Context): String = sp(c).getString("voice_engine", "") ?: ""

    fun setVoiceEngine(c: Context, v: String) {
        sp(c).edit().putString("voice_engine", v).apply()
    }

    fun isBarEnabled(c: Context): Boolean = sp(c).getBoolean("bar_on", true)

    fun setBarEnabled(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("bar_on", v).apply()
    }

    // 受限操作确认开关：true（默认，发送/支付/授权/删除/密码/验证码等先弹窗等确认）；false = 全部直接执行（批量测试用）
    fun isGateEnabled(c: Context): Boolean = sp(c).getBoolean("gate_on", true)

    fun setGateEnabled(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("gate_on", v).apply()
    }

    // 看图操作：每步截屏随消息发给视觉模型
    fun isVisionEnabled(c: Context): Boolean = sp(c).getBoolean("vision_on", true)

    fun setVisionEnabled(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("vision_on", v).apply()
    }
}
