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
}
