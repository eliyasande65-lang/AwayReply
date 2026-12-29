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
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class ReplyService : NotificationListenerService() {
    private val worker = Executors.newSingleThreadExecutor()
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
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (title.isBlank()) return
        val name = title.replace(Regex("\\s*\\(\\d+ [^)]*\\)$"), "").trim()

        @Suppress("DEPRECATION")
        val last = extras.getParcelableArray("android.messages")?.lastOrNull() as? Bundle
        // A message without a sender is one I wrote myself.
        if (last != null && last.get("sender") == null && last.get("sender_person") == null) return
        val text = (last?.getCharSequence("text")
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        val time = last?.getLong("time") ?: n.`when`
        val now = System.currentTimeMillis()
        if (now - time > 2 * 60_000 || time - now > 60_000) return

        // Keep each WhatsApp contact's conversation isolated and persistent.
        val shortcutId = extras.getString("android.shortcutId").orEmpty()
        val contactIdentity = "${sbn.packageName}|${shortcutId.ifBlank { name.lowercase(Locale.ROOT) }}"

        // RemoteInput replies can cause WhatsApp to repost a notification containing our
        // own reply. Remember replies before sending and ignore matching notification echoes.
        val outgoing = getSharedPreferences("outgoing_guard", Context.MODE_PRIVATE)
        val outgoingKey = "sent_" + sha256("$contactIdentity|${text.lowercase(Locale.ROOT)}")
        val sentAt = outgoing.getLong(outgoingKey, 0L)
        if (sentAt > 0L && now - sentAt in 0L..60_000L) {
            log(this, "Ignored own-reply notification echo for $name")
            return
        }

        val messageId = "${sbn.key}|$time|$text"
        if (!seen.add(messageId)) return
        if (seen.size > 300) seen.remove(seen.first())

        fun skip(why: String) = log(this, "$name: $text\n(not replied: $why)")
        if (extras.getBoolean("android.isGroupConversation", false)) return skip("group chat")
        if (!prefs.getBoolean("away", false)) return skip("Away mode is off")
        val action = n.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
            ?: return skip("no Reply button on the notification")
        if (prefs.getString("key", "").isNullOrBlank()) return skip("Gemini API key is missing")

        log(this, "$name: $text")

        worker.execute {
            try {
                val reply = askGemini(contactIdentity, name, text)
                if (!prefs.getBoolean("away", false)) return@execute
                // Record before dispatch: WhatsApp may immediately repost our sent text.
                val guardKey = "sent_" + sha256("$contactIdentity|${reply.lowercase(Locale.ROOT)}")
                getSharedPreferences("outgoing_guard", Context.MODE_PRIVATE)
                    .edit().putLong(guardKey, System.currentTimeMillis()).apply()
                val inputs = action.remoteInputs!!
                val results = Bundle()
                inputs.forEach { results.putCharSequence(it.resultKey, reply) }
                val intent = Intent()
                RemoteInput.addResultsToIntent(inputs, intent, results)
                action.actionIntent.send(this, 0, intent)
                log(this, "To $name: $reply")
            } catch (e: Exception) {
                log(this, "Error for $name: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Sends the recent conversation with this contact, not just the latest message.
     * History is committed after Gemini returns a usable answer.
     */
    private fun askGemini(contactIdentity: String, contactName: String, message: String): String {
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val memory = getSharedPreferences("conversation_memory", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("key", "").orEmpty().trim()
        if (apiKey.isEmpty()) throw Exception("Gemini API key is missing")

        val model = prefs.getString("model", DEFAULT_MODEL)?.trim().takeUnless { it.isNullOrBlank() }
            ?: DEFAULT_MODEL
        val memoryKey = "contact_" + sha256(contactIdentity)
        val previous = try {
            JSONArray(memory.getString(memoryKey, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }

        val rules = """
            You are AwayReply, a capable, natural WhatsApp conversation assistant replying on behalf
            of the phone's owner. You are chatting directly with the contact, not writing an
            out-of-office notice.

            CONVERSATION RULES:
            - Answer the person's actual question or message directly and helpfully.
            - Maintain context using the complete conversation history provided. Short replies such
              as "yes", "no", "okay", "that one", "why?", "when?" and emojis refer to earlier
              messages where appropriate. Resolve what they mean from the conversation before
              answering. Never treat a short reply as an unrelated new conversation.
            - Ask a natural follow-up when clarification is genuinely needed.
            - Be warm, human, concise and conversational. Match the contact's language and tone.
            - Do not repeatedly announce that the owner is unavailable. Do not say "the owner will
              reply later" unless the contact specifically asks to speak to the owner or the matter
              clearly requires the owner's personal decision.
            - You may answer general questions and continue ordinary conversation. Do not pretend
              to be the owner for personal experiences, claim to have performed real-world actions,
              or make commitments on the owner's behalf.
            - Never invent private facts, money transfers, appointments, decisions or promises.
              If you do not know something personal, say so naturally and offer to pass it on.
            - Return only the message to send. No labels, analysis, quotation marks or "Auto-reply:".
            
            Contact name: $contactName
            Owner's reply preferences and notes:
            ${prefs.getString("notes", "").orEmpty().ifBlank { "No additional notes supplied." }}
        """.trimIndent()

        fun parts(s: String) = JSONObject()
            .put("parts", JSONArray().put(JSONObject().put("text", s)))

        val contents = JSONArray()
        for (i in 0 until previous.length()) {
            val item = previous.optJSONObject(i) ?: continue
            val role = item.optString("role")
            val content = item.optString("text")
            if ((role == "user" || role == "model") && content.isNotBlank()) {
                contents.put(parts(content).put("role", role))
            }
        }
        contents.put(parts(message).put("role", "user"))

        val body = JSONObject()
            .put("systemInstruction", parts(rules))
            .put("contents", contents)
            .put("generationConfig", JSONObject()
                .put("temperature", 0.7)
                .put("maxOutputTokens", 220))

        val connection = URL(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        ).openConnection() as HttpURLConnection

        val answer: String
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 45000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("x-goog-api-key", apiKey)
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val status = connection.responseCode
            val responseText = (if (status in 200..299) connection.inputStream
                else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val detail = try {
                    JSONObject(responseText).optJSONObject("error")?.optString("message")
                } catch (_: Exception) { null }
                throw Exception("Gemini HTTP $status${detail?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}")
            }

            val json = JSONObject(responseText)
            val candidates = json.optJSONArray("candidates")
                ?: throw Exception("Gemini returned no candidates")
            if (candidates.length() == 0) throw Exception("Gemini returned an empty response")
            val candidate = candidates.getJSONObject(0)
            val outputParts = candidate.optJSONObject("content")?.optJSONArray("parts")
                ?: throw Exception("Gemini returned no message text")
            answer = (0 until outputParts.length())
                .map { outputParts.getJSONObject(it) }
                .filter { !it.optBoolean("thought") }
                .joinToString("") { it.optString("text") }
                .trim()
            if (answer.isBlank()) {
                val reason = candidate.optString("finishReason", "unknown")
                throw Exception("Gemini produced no reply (finish reason: $reason)")
            }
        } finally {
            connection.disconnect()
        }

        // Save the new exchange, retaining the latest 24 messages (12 exchanges).
        val updated = JSONArray()
        val start = (previous.length() - MAX_HISTORY_MESSAGES).coerceAtLeast(0)
        for (i in start until previous.length()) {
            val item = previous.optJSONObject(i) ?: continue
            updated.put(JSONObject().put("role", item.optString("role")).put("text", item.optString("text")))
        }
        updated.put(JSONObject().put("role", "user").put("text", message))
        updated.put(JSONObject().put("role", "model").put("text", answer))
        memory.edit().putString(memoryKey, updated.toString()).apply()
        return answer
    }

    private fun sha256(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        private const val MAX_HISTORY_MESSAGES = 24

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
