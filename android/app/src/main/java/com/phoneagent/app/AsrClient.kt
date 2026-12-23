package com.phoneagent.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object AsrClient {
    // OpenAI 兼容的语音转写接口（硅基流动 / OpenAI whisper 等）
    fun transcribe(baseUrl: String, apiKey: String, model: String, wav: ByteArray, timeoutMs: Int = 60000): String {
        val base = baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) throw RuntimeException("没有填语音识别接口地址")
        val boundary = "----phoneagent" + System.currentTimeMillis()
        val conn = URL(base + "/audio/transcriptions").openConnection() as HttpURLConnection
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
                val mid =
                    "\r\n--$boundary\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n" + model + "\r\n"
                out.write(mid.toByteArray(Charsets.UTF_8))
                val tail = "--$boundary--\r\n"
                out.write(tail.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw RuntimeException("语音识别接口返回 $code：${text.take(200)}")
            val json = JSONObject(text)
            return json.optString("text").trim()
        } finally {
            conn.disconnect()
        }
    }
}
