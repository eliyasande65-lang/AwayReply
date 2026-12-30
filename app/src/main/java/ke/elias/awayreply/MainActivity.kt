package ke.elias.awayreply

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private val teal = Color.parseColor("#06384b")
    private val cyan = Color.parseColor("#9af5ff")
    private val panel = Color.parseColor("#102330")
    private lateinit var box: LinearLayout
    private lateinit var desk: LinearLayout
    private lateinit var logView: TextView
    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }
    private val deskPrefs by lazy { getSharedPreferences("jarvis_desk", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 28, 28, 36)
            setBackgroundColor(Color.rgb(3, 12, 22))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.jarvis_logo)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(220, 180)
        }
        add(logo)
        label("J.A.R.V.I.S.", 28f)
        label("PERSONAL AI • COMMUNICATION • RECORDS", 11f)

        val key = field("Gemini API key", "key", "", true)
        val model = field("Gemini model", "model", ReplyService.DEFAULT_MODEL, false)
        val notes = field("Owner preferences and instructions", "notes", "", false)
        button("Save settings") {
            prefs.edit().putString("key", key.text.toString().trim())
                .putString("model", model.text.toString().trim())
                .putString("notes", notes.text.toString()).apply()
            toast("Settings saved")
        }
        button("Grant notification access") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        lateinit var away: Button
        away = button(awayText()) {
            prefs.edit().putBoolean("away", !prefs.getBoolean("away", false)).apply()
            away.text = awayText()
        }

        label("JARVIS DESK", 21f)
        label("Messages that need your decision, plus your activity records.", 12f)
        desk = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        add(desk)
        button("Refresh JARVIS Desk") { refreshDesk() }

        label("ACTIVITY LOG", 18f)
        logView = label("", 12f)
        logView.setTextIsSelectable(true)
        button("Refresh log") { showLog() }
        button("Clear activity log") { deleteFile("log.txt"); showLog() }
        label("J.A.R.V.I.S. 2.0", 12f).setTypeface(null, Typeface.BOLD)

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(box)
        })
        refreshDesk()
        showLog()
    }

    override fun onResume() {
        super.onResume()
        if (::logView.isInitialized) showLog()
        if (::desk.isInitialized) refreshDesk()
    }

    private fun refreshDesk() {
        if (!::desk.isInitialized) return
        desk.removeAllViews()
        val approvals = try { JSONArray(deskPrefs.getString("approvals", "[]")) } catch (_: Exception) { JSONArray() }
        var pending = 0
        for (i in approvals.length() - 1 downTo 0) {
            val item = approvals.optJSONObject(i) ?: continue
            if (item.optString("status") != "pending") continue
            pending++
            val card = card()
            card.addView(cardText("From: " + item.optString("contact"), 16f, true))
            card.addView(cardText(item.optString("incoming"), 14f, false))
            card.addView(cardText("JARVIS suggestion: " + item.optString("suggestion"), 14f, false))
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            val approve = Button(this).apply {
                text = "APPROVE & SEND"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.rgb(0, 112, 130))
                setOnClickListener {
                    val service = ReplyService.running
                    if (service == null) {
                        toast("Reconnect notification access, then try again.")
                    } else if (service.approveItem(item.optString("id"))) {
                        toast("Approved and sent.")
                        refreshDesk()
                        showLog()
                    } else {
                        toast("Could not send. Keep the original WhatsApp notification active and try again.")
                    }
                }
            }
            val dismiss = Button(this).apply {
                text = "DISMISS"
                setOnClickListener {
                    item.put("status", "dismissed")
                    deskPrefs.edit().putString("approvals", approvals.toString()).apply()
                    refreshDesk()
                }
            }
            actions.addView(approve, LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(dismiss, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(actions)
            desk.addView(card)
        }
        if (pending == 0) desk.addView(cardText("You're all caught up. No pending approvals.", 14f, false))

        desk.addView(cardText("RECENT RECORDS", 17f, true))
        val records = try { JSONArray(deskPrefs.getString("records", "[]")) } catch (_: Exception) { JSONArray() }
        if (records.length() == 0) desk.addView(cardText("No records yet. JARVIS will build a conversation activity trail here.", 13f, false))
        for (i in records.length() - 1 downTo maxOf(0, records.length() - 30)) {
            val r = records.optJSONObject(i) ?: continue
            desk.addView(cardText(r.optString("contact") + " — " + r.optString("detail"), 13f, false))
        }
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(18, 14, 18, 14)
        background = GradientDrawable().apply { setColor(panel); cornerRadius = 22f; setStroke(1, teal) }
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.setMargins(0, 8, 0, 12)
        layoutParams = lp
    }

    private fun cardText(text: String, size: Float, strong: Boolean) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(cyan)
        setPadding(4, 7, 4, 7)
        if (strong) setTypeface(null, Typeface.BOLD)
    }

    private fun showLog() {
        if (!::logView.isInitialized) return
        val access = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        val status = "Notification access: " + if (access) "granted" else "NOT granted"
        logView.text = status + "\n\n" + ReplyService.readLog(this).ifEmpty { "No messages yet" }
    }

    private fun awayText() = if (prefs.getBoolean("away", false)) "Away mode: ON" else "Away mode: OFF"
    private fun add(v: View) {
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.setMargins(0, 8, 0, 8)
        box.addView(v, lp)
    }
    private fun label(t: String, size: Float) = TextView(this).also {
        it.text = t; it.textSize = size; it.setTextColor(cyan); it.gravity = Gravity.CENTER
        it.setPadding(4, 8, 4, 8); add(it)
    }
    private fun field(title: String, pref: String, def: String, secret: Boolean): EditText {
        label(title, 13f)
        return EditText(this).also {
            it.setText(prefs.getString(pref, def)); it.setTextColor(Color.WHITE)
            it.setHintTextColor(Color.GRAY); it.gravity = Gravity.CENTER
            it.setHint(title)
            it.inputType = InputType.TYPE_CLASS_TEXT or
                if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_MULTI_LINE
            add(it)
        }
    }
    private fun button(t: String, onTap: () -> Unit) = Button(this).also { b ->
        b.text = t; b.setTextColor(Color.WHITE)
        b.background = GradientDrawable().apply { setColor(teal); cornerRadius = 36f }
        b.setOnClickListener { onTap() }; add(b)
    }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
