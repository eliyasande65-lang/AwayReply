package ke.elias.awayreply

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class ReplyService : NotificationListenerService() {
    private val worker = Executors.newSingleThreadExecutor()
    private val lastReply = HashMap<String, Long>()
    private val startedAt = System.currentTimeMillis()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != "com.whatsapp") return
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("away", false)) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = n.extras
        if (extras.getBoolean("android.isGroupConversation", false)) return

        val name = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: return
        val allowed = prefs.getString("contacts", "")!!.split("\n", ",")
            .map { it.trim() }.filter { it.isNotEmpty() }
        if (allowed.none { it.equals(name, ignoreCase = true) }) return

        @Suppress("DEPRECATION")
        val last = extras.getParcelableArray("android.messages")?.lastOrNull() as? Bundle
        // A message without a sender is one I wrote myself
        if (last != null && last.get("sender") == null && last.get("sender_person") == null) return
        val text = (last?.getCharSequence("text")
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: return
        val time = last?.getLong("time") ?: n.`when`
        if (time < startedAt) return

        val action = n.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() } ?: return
        val now = System.currentTimeMillis()
        if (now - (lastReply[name] ?: 0L) < 5 * 60_000) return
        lastReply[name] = now

        worker.execute {
            try {
                val reply = "(Auto-reply) " + askGemini(text)
                if (!prefs.getBoolean("away", false)) return@execute
                val inputs = action.remoteInputs!!
                val results = Bundle()
                inputs.forEach { results.putCharSequence(it.resultKey, reply) }
                val intent = Intent()
                RemoteInput.addResultsToIntent(inputs, intent, results)
                action.actionIntent.send(this, 0, intent)
                log("$name: $text\n→ $reply")
            } catch (e: Exception) {
                log("Error for $name: ${e.message}")
            }
        }
    }

    private fun askGemini(message: String): String {
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val model = prefs.getString("model", DEFAULT_MODEL)!!
        val rules = "You answer a WhatsApp message for the phone's owner, who is away. " +
            "Reply briefly in the sender's language. Never promise money, meetings or decisions, " +
            "and never invent facts. Say the owner will reply personally later. " +
            "Owner's notes: " + prefs.getString("notes", "")
        fun parts(s: String) = JSONObject().put("parts", JSONArray().put(JSONObject().put("text", s)))
        val body = JSONObject()
            .put("systemInstruction", parts(rules))
            .put("contents", JSONArray().put(parts(message).put("role", "user")))
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", prefs.getString("key", "")!!)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            if (c.responseCode != 200) throw Exception("Gemini HTTP ${c.responseCode}")
            val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val out = json.getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            val answer = (0 until out.length()).map { out.getJSONObject(it) }
                .filter { !it.optBoolean("thought") }
                .joinToString("") { it.optString("text") }.trim()
            if (answer.isEmpty()) throw Exception("Empty answer")
            return answer
        } finally {
            c.disconnect()
        }
    }

    private fun log(line: String) {
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val stamp = SimpleDateFormat("dd MMM HH:mm", Locale.US).format(Date())
        val all = "$stamp  $line\n\n" + prefs.getString("log", "")
        prefs.edit().putString("log", all.take(4000)).apply()
    }

    companion object { const val DEFAULT_MODEL = "gemini-3.5-flash-lite" }
}
