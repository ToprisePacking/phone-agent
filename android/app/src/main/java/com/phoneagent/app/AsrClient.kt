package com.phoneagent.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object AsrClient {
    // OpenAI 兼容的语音转写接口（硅基流动 / OpenAI whisper 等）
    fun transcribe(baseUrl: String, apiKey: String, model: String, wav: ByteArray, timeoutMs: Int = 60000): String {
        val base = baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) throw RuntimeException("没有填语音识别接口地址")
        val text = postMultipart(base + "/audio/transcriptions", apiKey, wav, model, timeoutMs)
        return JSONObject(text).optString("text").trim()
    }

    // DeepSeek 官方语音识别：POST {host}/v1/tools/asr（multipart 字段 file；16 位 PCM WAV；≤8MiB；≤120 秒）
    fun transcribeDeepSeek(baseUrl: String, apiKey: String, wav: ByteArray, timeoutMs: Int = 60000): String {
        if (apiKey.isBlank()) throw RuntimeException("没有填 DeepSeek API Key")
        val text = postMultipart(deepSeekAsrUrl(baseUrl), apiKey, wav, null, timeoutMs)
        return JSONObject(text).optString("text").trim()
    }

    fun deepSeekAsrUrl(baseUrl: String): String {
        var b = baseUrl.trim().trimEnd('/')
        if (b.isEmpty()) return "https://api.deepseek.com/v1/tools/asr"
        if (b.endsWith("/v1/tools/asr")) return b
        if (b.endsWith("/v1")) b = b.removeSuffix("/v1")
        return b + "/v1/tools/asr"
    }

    private fun postMultipart(url: String, apiKey: String, wav: ByteArray, model: String?, timeoutMs: Int): String {
        val boundary = "----phoneagent" + System.currentTimeMillis()
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            if (apiKey.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer " + apiKey)
            conn.outputStream.use { out ->
                val head =
                    "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"voice.wav\"\r\nContent-Type: audio/wav\r\n\r\n"
                out.write(head.toByteArray(Charsets.UTF_8))
                out.write(wav)
                if (model != null && model.isNotBlank()) {
                    val mid =
                        "\r\n--$boundary\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n" + model + "\r\n"
                    out.write(mid.toByteArray(Charsets.UTF_8))
                } else {
                    out.write("\r\n".toByteArray(Charsets.UTF_8))
                }
                out.write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val hint = when (code) {
                    400 -> "音频格式不对或缺 file"
                    408 -> "上传超时"
                    413 -> "音频超过 8MB"
                    429 -> "请求太频繁，稍后再试"
                    503 -> "语音识别服务繁忙，稍后再试"
                    504 -> "识别超时"
                    else -> text.take(160)
                }
                throw RuntimeException("语音识别接口返回 $code：$hint")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }
}
