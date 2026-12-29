package ke.elias.awayreply

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class ReplyService : NotificationListenerService() {
    private val worker = Executors.newSingleThreadExecutor()
    private val lastReply = HashMap<String, Long>()
    private val seen = LinkedHashSet<String>()

    override fun onListenerConnected() = log(this, "Listener connected")

    override fun onListenerDisconnected() {
        log(this, "Listener disconnected, reconnecting")
        requestRebind(ComponentName(this, ReplyService::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != "com.whatsapp" && sbn.packageName != "com.whatsapp.w4b") return
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        // Contact name, username or number: whatever WhatsApp shows
        val name = title.replace(Regex("\\s*\\(\\d+ [^)]*\\)$"), "").trim()

        @Suppress("DEPRECATION")
        val last = extras.getParcelableArray("android.messages")?.lastOrNull() as? Bundle
        // A message without a sender is one I wrote myself
        if (last != null && last.get("sender") == null && last.get("sender_person") == null) return
        val text = (last?.getCharSequence("text")
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: return
        val time = last?.getLong("time") ?: n.`when`
        val now = System.currentTimeMillis()
        if (now - time > 2 * 60_000) return
        if (!seen.add("${sbn.key}|$time|$text")) return
        if (seen.size > 200) seen.remove(seen.first())

        fun skip(why: String) = log(this, "$name: $text\n(not replied: $why)")
        if (extras.getBoolean("android.isGroupConversation", false)) return skip("group chat")
        if (!prefs.getBoolean("away", false)) return skip("Away mode is off")
        val action = n.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
            ?: return skip("no Reply button on the notification")
        if (now - (lastReply[sbn.key] ?: 0L) < 60_000) return skip("replied less than a minute ago")
        lastReply[sbn.key] = now
        log(this, "$name: $text")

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
                log(this, "To $name: $reply")
            } catch (e: Exception) {
                log(this, "Error for $name: ${e.message}")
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

    companion object {
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

        @Synchronized
        fun log(c: Context, line: String) {
            val stamp = SimpleDateFormat("dd MMM HH:mm", Locale.US).format(Date())
            val all = "$stamp  $line\n\n" + readLog(c)
            File(c.filesDir, "log.txt").writeText(all.take(100_000))
        }

        @Synchronized
        fun readLog(c: Context): String {
            val f = File(c.filesDir, "log.txt")
            return if (f.exists()) f.readText() else ""
        }
    }
}
