package com.phoneagent.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

object LlmClient {

    data class Config(val provider: String, val baseUrl: String, val apiKey: String, val model: String)

    fun config(ctx: Context): Config {
        val provider = Prefs.getProvider(ctx)
        val key = Prefs.getKey(ctx).trim()
        var base = Prefs.getBaseUrl(ctx).trim()
        var model = Prefs.getModel(ctx).trim()
        if (base.isEmpty()) base = if (provider == "openai") "https://api.openai.com/v1" else "https://api.deepseek.com"
        if (model.isEmpty()) model = if (provider == "openai") "gpt-4o-mini" else "deepseek-chat"
        return Config(provider, base.trimEnd('/'), key, model)
    }

    // 视觉一步：把 JPEG（base64）作为 image_url 随用户消息发给模型（OpenAI 兼容多模态格式）
    fun chatVision(cfg: Config, system: String, user: String, jpegBase64: String, timeoutMs: Int = 90000): String {
        val conn = URL(cfg.baseUrl + "/chat/completions").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Authorization", "Bearer " + cfg.apiKey)

            val content = JSONArray()
                .put(JSONObject().put("type", "text").put("text", user))
                .put(
                    JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + jpegBase64))
                )
            val messages = JSONArray()
            messages.put(JSONObject().put("role", "system").put("content", system))
            messages.put(JSONObject().put("role", "user").put("content", content))

            val body = JSONObject()
                .put("model", cfg.model)
                .put("messages", messages)
                .put("temperature", 0.0)
                .put("stream", false)
            if (cfg.provider != "openai") body.put("max_tokens", 200)

            OutputStreamWriter(conn.outputStream, "UTF-8").use { w ->
                w.write(body.toString())
                w.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let {
                BufferedReader(InputStreamReader(it, "UTF-8")).use { r -> r.readText() }
            } ?: ""
            if (code !in 200..299) {
                throw RuntimeException("模型接口返回 $code：${text.take(300)}")
            }
            val json = JSONObject(text)
            val choices = json.optJSONArray("choices")
            val msg = choices?.optJSONObject(0)?.optJSONObject("message")
            val c = msg?.optString("content").orEmpty().ifBlank { msg?.optString("reasoning_content").orEmpty() }
            if (c.isBlank()) throw RuntimeException("模型没有返回内容：${text.take(300)}")
            return c
        } catch (e: SocketTimeoutException) {
            throw RuntimeException("请求模型超时，请检查网络")
        } finally {
            conn.disconnect()
        }
    }

    fun chat(cfg: Config, system: String, user: String, timeoutMs: Int = 60000): String {
        val conn = URL(cfg.baseUrl + "/chat/completions").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Authorization", "Bearer " + cfg.apiKey)

            val messages = JSONArray()
            messages.put(JSONObject().put("role", "system").put("content", system))
            messages.put(JSONObject().put("role", "user").put("content", user))

            val body = JSONObject()
                .put("model", cfg.model)
                .put("messages", messages)
                .put("temperature", 0.0)
                .put("stream", false)
            if (cfg.provider != "openai") body.put("max_tokens", 160)

            OutputStreamWriter(conn.outputStream, "UTF-8").use { w ->
                w.write(body.toString())
                w.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let {
                BufferedReader(InputStreamReader(it, "UTF-8")).use { r -> r.readText() }
            } ?: ""
            if (code !in 200..299) {
                throw RuntimeException("模型接口返回 $code：${text.take(300)}")
            }
            val json = JSONObject(text)
            val choices = json.optJSONArray("choices")
            val content = choices?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
            if (content.isBlank()) throw RuntimeException("模型没有返回内容：${text.take(300)}")
            return content
        } catch (e: SocketTimeoutException) {
            throw RuntimeException("请求模型超时，请检查网络")
        } finally {
            conn.disconnect()
        }
    }
}
