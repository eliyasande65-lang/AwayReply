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

    override fun onListenerConnected() { running = this; log(this, "Listener connected") }

    override fun onListenerDisconnected() {
        running = null
        log(this, "Listener disconnected, reconnecting")
        requestRebind(ComponentName(this, ReplyService::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // Supported inbox apps. Replies are sent only when the notification exposes
        // an Android RemoteInput action; ordinary Facebook notifications are ignored.
        val supportedPackages = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.facebook.orca",   // Facebook Messenger
            "com.facebook.katana", // Facebook app inbox notifications, when reply is supported
            "com.facebook.lite"    // Facebook Lite inbox notifications, when inline reply is supported
        )
        if (sbn.packageName !in supportedPackages) return
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (title.isBlank()) return
        val name = title.replace(Regex("\\s*\\(\\d+ [^)]*\\)$"), "").trim()

        @Suppress("DEPRECATION")
        val messages = extras.getParcelableArray("android.messages")
        val last = messages?.lastOrNull() as? Bundle
        if (last == null) {
            // Do not fall back to EXTRA_TEXT: it does not identify who sent the message.
            log(this, "Ignored notification without sender metadata for $name")
            return
        }

        val senderText = last.getCharSequence("sender")?.toString()?.trim().orEmpty()
        val senderPerson = last.getParcelable<android.app.Person>("sender_person")
        val senderName = (senderPerson?.name?.toString() ?: senderText).trim()
        val normalizedSender = senderName.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]"), "")
        val normalizedContact = name.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]"), "")

        // In a one-to-one WhatsApp notification, the incoming sender must be the
        // contact shown in the notification title. Self-authored MessagingStyle
        // entries have a null sender on many Android/WhatsApp versions; some versions
        // expose the device's own display name instead. Reject both cases.
        if (senderName.isBlank() ||
            normalizedSender in setOf("you", "me", "yourself") ||
            normalizedSender != normalizedContact) {
            log(this, "Ignored non-contact/self message in $name (sender='$senderName')")
            return
        }

        val text = last.getCharSequence("text")?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        // Never answer JARVIS messages. The prefix is visible in WhatsApp and
        // provides a reliable marker for ignoring our own automated replies.
        if (text.startsWith(AUTO_REPLY_PREFIX, ignoreCase = true)) {
            log(this, "Ignored JARVIS-tagged message from $name")
            return
        }
        val time = last.getLong("time", n.`when`)
        val now = System.currentTimeMillis()
        if (now - time > 2 * 60_000 || time - now > 60_000) return

        // Keep each contact's conversation isolated by app and persistent.
        val shortcutId = extras.getString("android.shortcutId").orEmpty()
        val contactIdentity = "${sbn.packageName}|${shortcutId.ifBlank { normalizedContact }}"

        // Ignore notification echoes of replies already sent.
        val outgoing = getSharedPreferences("outgoing_guard", Context.MODE_PRIVATE)
        val outgoingKey = "sent_" + sha256("$contactIdentity|${text.lowercase(Locale.ROOT)}")
        val sentAt = outgoing.getLong(outgoingKey, 0L)
        if (sentAt > 0L && now - sentAt in 0L..120_000L) {
            log(this, "Ignored own-reply notification echo for $name")
            return
        }


        fun skip(why: String) = log(this, "$name: $text\n(not replied: $why)")
        if (extras.getBoolean("android.isGroupConversation", false)) return skip("group chat")
        if (!prefs.getBoolean("away", false)) return skip("Away mode is off")
        val action = n.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
            ?: return skip("no Reply button on the notification")
        if (prefs.getString("key", "").isNullOrBlank()) return skip("Gemini API key is missing")

        // Persist only messages that are eligible for a reply. This survives service
        // restarts and prevents duplicate notification updates from triggering Gemini twice.
        val messageId = sha256("$contactIdentity|$time|${text.lowercase(Locale.ROOT)}")
        val processed = getSharedPreferences("processed_messages", Context.MODE_PRIVATE)
        val processedAt = processed.getLong(messageId, 0L)
        if (processedAt > 0L && now - processedAt < 24 * 60 * 60_000L) return
        if (!seen.add(messageId)) return
        if (seen.size > 300) seen.remove(seen.first())
        if (!processed.edit().putLong(messageId, now).commit()) {
            log(this, "Could not persist duplicate guard for $name; skipped to avoid repeat replies")
            return
        }

        log(this, "$name: $text")

        worker.execute {
            try {
                val answer = askGemini(contactIdentity, name, text)
                if (!prefs.getBoolean("away", false)) return@execute
                val reply = AUTO_REPLY_PREFIX + answer
                saveRecord(this, name, "Incoming: " + text)
                if (requiresOwnerApproval(text)) {
                    saveApproval(this, JSONObject().put("id", messageId).put("contact", name).put("notification_key", sbn.key).put("incoming", text).put("suggestion", answer).put("created", System.currentTimeMillis()).put("status", "pending"))
                    log(this, "Needs your approval in JARVIS Desk: " + name)
                    return@execute
                }
                // Record before dispatch: WhatsApp may immediately repost our sent text.
                val guardKey = "sent_" + sha256("$contactIdentity|"+reply.lowercase(Locale.ROOT))
                getSharedPreferences("outgoing_guard", Context.MODE_PRIVATE)
                    .edit().putLong(guardKey, System.currentTimeMillis()).apply()
                val inputs = action.remoteInputs!!
                val results = Bundle()
                inputs.forEach { results.putCharSequence(it.resultKey, reply) }
                val intent = Intent()
                RemoteInput.addResultsToIntent(inputs, intent, results)
                action.actionIntent.send(this, 0, intent)
                saveRecord(this, name, "JARVIS sent: " + reply)
                log(this, "To $name: $reply")
            } catch (e: Exception) {
                // Allow a genuine retry after a failed Gemini/send attempt.
                getSharedPreferences("processed_messages", Context.MODE_PRIVATE)
                    .edit().remove(messageId).apply()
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
            You are J.A.R.V.I.S., a capable, natural messaging assistant replying on behalf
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
            - Return only the message body. The app itself adds the required "[Auto] ~ " prefix.
              Never add that prefix yourself. No labels, analysis or quotation marks.
            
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

    private fun requiresOwnerApproval(message: String): Boolean {
        val t = message.lowercase(Locale.ROOT)
        val triggers = listOf("send money", "mpesa", "m-pesa", "payment", "lend me", "borrow", "book for me", "reserve", "are you coming", "can you come", "will you attend", "promise", "approve", "permission", "share your", "your password", "your pin")
        return triggers.any { t.contains(it) } || (t.contains("?") && listOf("can you", "could you", "will you", "would you", "should i", "do you agree").any { t.contains(it) })
    }
    private fun saveRecord(c: Context, contact: String, detail: String) {
        val p = c.getSharedPreferences("jarvis_desk", Context.MODE_PRIVATE)
        val a = try { JSONArray(p.getString("records", "[]")) } catch (_: Exception) { JSONArray() }
        a.put(JSONObject().put("contact", contact).put("detail", detail).put("created", System.currentTimeMillis()))
        while (a.length() > 500) a.remove(0)
        p.edit().putString("records", a.toString()).apply()
    }
    private fun saveApproval(c: Context, item: JSONObject) {
        val p = c.getSharedPreferences("jarvis_desk", Context.MODE_PRIVATE)
        val a = try { JSONArray(p.getString("approvals", "[]")) } catch (_: Exception) { JSONArray() }
        a.put(item)
        p.edit().putString("approvals", a.toString()).apply()
    }
    fun approveItem(id: String): Boolean {
        val p = getSharedPreferences("jarvis_desk", Context.MODE_PRIVATE)
        val a = try { JSONArray(p.getString("approvals", "[]")) } catch (_: Exception) { JSONArray() }
        for (i in 0 until a.length()) {
            val item = a.optJSONObject(i) ?: continue
            if (item.optString("id") != id || item.optString("status") != "pending") continue
            val sbn = activeNotifications?.firstOrNull { it.key == item.optString("notification_key") } ?: return false
            val action = sbn.notification.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() } ?: return false
            val inputs = action.remoteInputs ?: return false
            val reply = AUTO_REPLY_PREFIX + item.optString("suggestion")
            val data = Bundle()
            inputs.forEach { data.putCharSequence(it.resultKey, reply) }
            val intent = Intent()
            RemoteInput.addResultsToIntent(inputs, intent, data)
            action.actionIntent.send(this, 0, intent)
            item.put("status", "approved")
            p.edit().putString("approvals", a.toString()).apply()
            saveRecord(this, item.optString("contact"), "Owner approved and sent: " + reply)
            return true
        }
        return false
    }

    private fun sha256(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        @Volatile var running: ReplyService? = null
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        private const val AUTO_REPLY_PREFIX = "[Auto] ~ "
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
