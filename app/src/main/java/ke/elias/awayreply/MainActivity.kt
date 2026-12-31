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

class MainActivity : Activity() {
    private val teal = Color.parseColor("#06384b")
    private val cyan = Color.parseColor("#9af5ff")
    private val panel = Color.parseColor("#102330")
    private val muted = Color.parseColor("#8ba7b5")
    private val backgroundColor = Color.rgb(3, 12, 22)

    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }
    private val deskPrefs by lazy { getSharedPreferences("jarvis_desk", Context.MODE_PRIVATE) }

    private lateinit var pageHost: FrameLayout
    private lateinit var pages: List<View>
    private lateinit var navButtons: List<TextView>
    private lateinit var deskContent: LinearLayout
    private lateinit var activityContent: LinearLayout
    private lateinit var keyField: EditText
    private lateinit var modelField: EditText
    private lateinit var notesField: EditText
    private lateinit var notificationStatus: TextView
    private var deskTab = "approvals"
    private var activityFilter = "all"
    private var activePage = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(backgroundColor)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(10))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.jarvis_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        }
        header.addView(logo)
        val heading = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        heading.addView(text("J.A.R.V.I.S.", 21f, true))
        heading.addView(text("PERSONAL AI • COMMUNICATION • RECORDS", 9f, false, muted))
        header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        val statusDot = text("●", 15f, true, cyan)
        header.addView(statusDot)
        root.addView(header)

        val navScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(4), dp(10), dp(10))
        }
        val titles = listOf("Overview", "JARVIS Desk", "Activity", "Settings")
        val builtPages = listOf(buildOverview(), buildDesk(), buildActivity(), buildSettings())
        pages = builtPages
        navButtons = titles.mapIndexed { index, title ->
            val b = TextView(this).apply {
                text = title
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(17), dp(11), dp(17), dp(11))
                setOnClickListener { selectPage(index) }
            }
            nav.addView(b, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(3), 0, dp(3), 0) })
            b
        }
        navScroll.addView(nav)
        root.addView(navScroll)

        pageHost = FrameLayout(this)
        builtPages.forEach { pageHost.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(pageHost, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        selectPage(0)
        refreshOverview()
        refreshDesk()
        refreshActivity()
    }

    override fun onResume() {
        super.onResume()
        if (::pages.isInitialized) {
            refreshOverview()
            refreshDesk()
            refreshActivity()
        }
    }

    private fun buildOverview(): View {
        val content = pageColumn()
        val hero = card()
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.jarvis_logo)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(150), dp(120))
        }
        hero.addView(logo)
        hero.addView(text("Your personal communication assistant", 17f, true))
        hero.addView(text("Manage conversations, approvals and activity from one place.", 13f, false, muted))
        content.addView(hero)
        val status = card()
        status.addView(text("SYSTEM STATUS", 12f, true, muted))
        notificationStatus = text("", 14f, true)
        status.addView(notificationStatus)
        content.addView(status)
        val mode = card()
        mode.addView(text("AUTO-REPLY MODE", 12f, true, muted))
        val away = Button(this).apply {
            text = awayText()
            setTextColor(Color.WHITE)
            background = rounded(teal, 30f)
            setOnClickListener {
                prefs.edit().putBoolean("away", !prefs.getBoolean("away", false)).apply()
                text = awayText()
                refreshOverview()
            }
        }
        mode.addView(away)
        content.addView(mode)
        val access = Button(this).apply {
            text = "Grant notification access"
            setTextColor(Color.WHITE)
            background = rounded(teal, 30f)
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        content.addView(access)
        content.addView(text("Quick guide", 17f, true))
        content.addView(cardText("1. Add your Gemini API key in Settings.\n2. Grant notification access.\n3. Turn Auto-reply mode ON when you are away.\n4. Review important decisions in JARVIS Desk.", 13f))
        return scroll(content)
    }

    private fun buildDesk(): View {
        val content = pageColumn()
        content.addView(text("JARVIS DESK", 22f, true))
        content.addView(text("Review decisions and keep track of conversations.", 13f, false, muted))
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabs.addView(chip("Approvals") { deskTab = "approvals"; refreshDesk() }, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(chip("Records") { deskTab = "records"; refreshDesk() }, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(tabs)
        deskContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(deskContent)
        return scroll(content)
    }

    private fun buildActivity(): View {
        val content = pageColumn()
        content.addView(text("ACTIVITY", 22f, true))
        content.addView(text("A readable timeline of JARVIS events and message handling.", 13f, false, muted))
        val filters = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("all" to "All", "replies" to "Replies", "alerts" to "Alerts").forEach { (key, title) ->
            filters.addView(chip(title) { activityFilter = key; refreshActivity() },
                LinearLayout.LayoutParams(0, -2, 1f))
        }
        content.addView(filters)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        actions.addView(text("Recent events", 15f, true), LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(smallButton("Refresh") { refreshActivity() })
        actions.addView(smallButton("Clear") {
            deleteFile("log.txt")
            refreshActivity()
            toast("Activity log cleared")
        })
        content.addView(actions)
        activityContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(activityContent)
        return scroll(content)
    }

    private fun buildSettings(): View {
        val content = pageColumn()
        content.addView(text("SETTINGS", 22f, true))
        content.addView(text("Configure the Gemini connection and JARVIS behaviour.", 13f, false, muted))
        val connection = card()
        connection.addView(text("GEMINI CONNECTION", 12f, true, muted))
        keyField = EditText(this).apply {
            setText(prefs.getString("key", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(muted)
            setHint("Gemini API key")
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            textSize = 14f
        }
        val keyRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        keyRow.addView(keyField, LinearLayout.LayoutParams(0, dp(54), 1f))
        val visibility = Button(this).apply {
            text = "SHOW"
            setTextColor(cyan)
            background = rounded(teal, 18f)
            setOnClickListener {
                val visible = keyField.inputType and InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD != 0
                val cursor = keyField.selectionStart.coerceAtLeast(0)
                keyField.inputType = if (visible) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                }
                text = if (visible) "SHOW" else "HIDE"
                keyField.setSelection(cursor.coerceAtMost(keyField.text.length))
            }
        }
        keyRow.addView(visibility)
        connection.addView(keyRow)
        connection.addView(text("Your key stays in the app's private settings.", 11f, false, muted))
        modelField = editField("Gemini model", prefs.getString("model", ReplyService.DEFAULT_MODEL).orEmpty())
        connection.addView(modelField)
        content.addView(connection)

        val behaviour = card()
        behaviour.addView(text("OWNER INSTRUCTIONS", 12f, true, muted))
        notesField = editField("Preferences and instructions", prefs.getString("notes", "").orEmpty(), true)
        behaviour.addView(notesField)
        content.addView(behaviour)
        val save = Button(this).apply {
            text = "SAVE SETTINGS"
            setTextColor(Color.WHITE)
            background = rounded(teal, 30f)
            setOnClickListener {
                prefs.edit()
                    .putString("key", keyField.text.toString().trim())
                    .putString("model", modelField.text.toString().trim())
                    .putString("notes", notesField.text.toString())
                    .apply()
                toast("Settings saved")
            }
        }
        content.addView(save)
        return scroll(content)
    }

    private fun refreshOverview() {
        if (!::notificationStatus.isInitialized) return
        val granted = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        notificationStatus.text = "Notification access: " + if (granted) "Granted" else "Not granted"
        notificationStatus.setTextColor(if (granted) cyan else Color.rgb(255, 174, 105))
    }

    private fun refreshDesk() {
        if (!::deskContent.isInitialized) return
        deskContent.removeAllViews()
        val approvals = readArray("approvals")
        val records = readArray("records")
        if (deskTab == "approvals") {
            val pending = (0 until approvals.length()).mapNotNull { approvals.optJSONObject(it) }
                .filter { it.optString("status") == "pending" }.reversed()
            deskContent.addView(sectionHeading("PENDING APPROVALS", pending.size.toString()))
            if (pending.isEmpty()) deskContent.addView(emptyCard("You're all caught up. No pending approvals."))
            pending.forEach { item ->
                val c = card()
                c.addView(text("FROM  " + item.optString("contact"), 15f, true))
                c.addView(cardText(item.optString("incoming"), 13f))
                c.addView(text("JARVIS SUGGESTION", 10f, true, muted))
                c.addView(cardText(item.optString("suggestion"), 13f))
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(actionButton("APPROVE & SEND", true) {
                    val service = ReplyService.running
                    if (service == null) toast("Reconnect notification access, then try again.")
                    else if (service.approveItem(item.optString("id"))) {
                        toast("Approved and sent.")
                        refreshDesk()
                        refreshActivity()
                    } else toast("Could not send. Keep the original notification active and try again.")
                }, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(actionButton("DISMISS", false) {
                    item.put("status", "dismissed")
                    deskPrefs.edit().putString("approvals", approvals.toString()).apply()
                    refreshDesk()
                }, LinearLayout.LayoutParams(0, -2, 1f))
                c.addView(row)
                deskContent.addView(c)
            }
        } else {
            deskContent.addView(sectionHeading("CONVERSATION RECORDS", records.length().toString()))
            if (records.length() == 0) deskContent.addView(emptyCard("No records yet. JARVIS will build a conversation activity trail here."))
            for (i in records.length() - 1 downTo maxOf(0, records.length() - 100)) {
                val item = records.optJSONObject(i) ?: continue
                val c = card()
                c.addView(text(item.optString("contact"), 14f, true))
                c.addView(cardText(item.optString("detail"), 13f))
                c.addView(text(formatTime(item.optLong("created")), 10f, false, muted))
                deskContent.addView(c)
            }
        }
    }

    private fun refreshActivity() {
        if (!::activityContent.isInitialized) return
        activityContent.removeAllViews()
        val raw = ReplyService.readLog(this)
        val entries = raw.split(Regex("\\n\\s*\\n"))
            .map { it.trim() }.filter { it.isNotBlank() }
        val filtered = entries.filter { entry ->
            val lower = entry.lowercase()
            when (activityFilter) {
                "replies" -> lower.contains("to ") || lower.contains("sent:") || lower.contains("approved and sent")
                "alerts" -> listOf("error", "ignored", "not replied", "disconnected", "missing", "no reply", "approval").any { lower.contains(it) }
                else -> true
            }
        }
        if (filtered.isEmpty()) {
            activityContent.addView(emptyCard(if (entries.isEmpty()) "No activity yet. Events will appear here as JARVIS works." else "No events in this category."))
            return
        }
        filtered.take(150).forEach { entry ->
            val lines = entry.lines()
            val stamp = lines.firstOrNull().orEmpty()
            val body = lines.drop(1).joinToString("\n").trim().ifBlank { entry }
            val lower = body.lowercase()
            val isError = listOf("error", "ignored", "not replied", "missing", "disconnected").any { lower.contains(it) }
            val isReply = lower.contains("to ") || lower.contains("sent:")
            val c = card()
            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val category = when { isError -> "NOTICE"; isReply -> "REPLY"; else -> "EVENT" }
            val categoryColor = if (isError) Color.rgb(255, 184, 115) else cyan
            top.addView(text(category, 10f, true, categoryColor), LinearLayout.LayoutParams(0, -2, 1f))
            top.addView(text(stamp, 10f, false, muted))
            c.addView(top)
            c.addView(cardText(body, 13f))
            activityContent.addView(c)
        }
    }

    private fun readArray(key: String): JSONArray = try {
        JSONArray(deskPrefs.getString(key, "[]"))
    } catch (_: Exception) { JSONArray() }

    private fun selectPage(index: Int) {
        activePage = index
        pages.forEachIndexed { i, view -> view.visibility = if (i == index) View.VISIBLE else View.GONE }
        navButtons.forEachIndexed { i, button ->
            button.setTextColor(if (i == index) cyan else muted)
            button.background = if (i == index) rounded(teal, 24f) else rounded(Color.TRANSPARENT, 24f)
            button.setTypeface(null, if (i == index) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun pageColumn() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(14), dp(18), dp(28))
    }

    private fun scroll(content: View) = ScrollView(this).apply {
        isFillViewport = true
        addView(content)
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = rounded(panel, 20f, teal)
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.setMargins(0, dp(7), 0, dp(9))
        layoutParams = lp
    }

    private fun cardText(value: String, size: Float) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(Color.WHITE)
        setPadding(0, dp(5), 0, dp(5))
    }

    private fun emptyCard(message: String) = card().apply {
        addView(text(message, 13f, false, muted))
    }

    private fun sectionHeading(title: String, count: String) =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(10), dp(4), dp(4))
            addView(text(title, 11f, true, muted), LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(count, 12f, true, cyan))
        }

    private fun chip(title: String, onTap: () -> Unit) = TextView(this).apply {
        text = title
        gravity = Gravity.CENTER
        textSize = 12f
        setTextColor(cyan)
        background = rounded(teal, 22f)
        setPadding(dp(8), dp(12), dp(8), dp(12))
        setOnClickListener { onTap(); refreshDesk(); refreshActivity() }
    }

    private fun actionButton(title: String, primary: Boolean, onTap: () -> Unit) = Button(this).apply {
        text = title
        textSize = 10f
        setTextColor(Color.WHITE)
        background = rounded(if (primary) Color.rgb(0, 112, 130) else Color.rgb(55, 69, 80), 24f)
        setOnClickListener { onTap() }
    }

    private fun smallButton(title: String, onTap: () -> Unit) = TextView(this).apply {
        text = title
        textSize = 11f
        setTextColor(cyan)
        setPadding(dp(9), dp(8), dp(9), dp(8))
        setOnClickListener { onTap() }
    }

    private fun editField(hintText: String, value: String, multiline: Boolean = false) = EditText(this).apply {
        setText(value)
        hint = hintText
        setTextColor(Color.WHITE)
        setHintTextColor(muted)
        textSize = 14f
        inputType = if (multiline) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            else InputType.TYPE_CLASS_TEXT
        if (multiline) minLines = 3
        setPadding(dp(10), dp(10), dp(10), dp(10))
    }

    private fun text(value: String, size: Float, bold: Boolean, color: Int = cyan) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        setPadding(0, dp(4), 0, dp(4))
        if (bold) setTypeface(null, Typeface.BOLD)
    }

    private fun rounded(color: Int, radius: Float, stroke: Int? = null) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius.toInt()).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun awayText() = if (prefs.getBoolean("away", false)) "AUTO-REPLY: ON" else "AUTO-REPLY: OFF"
    private fun formatTime(value: Long): String =
        if (value > 0L) java.text.SimpleDateFormat("dd MMM yyyy • HH:mm", java.util.Locale.getDefault()).format(java.util.Date(value))
        else "Time unavailable"
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
