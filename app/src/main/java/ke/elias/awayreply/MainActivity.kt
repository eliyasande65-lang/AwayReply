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
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val teal = Color.parseColor("#004f56")
    private val cyan = Color.parseColor("#b5ffff")
    private lateinit var box: LinearLayout
    private lateinit var logView: TextView
    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setGravity(Gravity.CENTER_HORIZONTAL)
            setPadding(40, 60, 40, 60)
        }
        label("J.A.R.V.I.S.", 28f)
        val key = field("Gemini API key", "key", "", true)
        val model = field("Model", "model", ReplyService.DEFAULT_MODEL, false)
        val notes = field("Notes for replies (your style, when you'll be back)", "notes", "", false)

        button("Save") {
            prefs.edit()
                .putString("key", key.text.toString().trim())
                .putString("model", model.text.toString().trim())
                .putString("notes", notes.text.toString())
                .apply()
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        }
        button("Grant notification access") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        lateinit var away: Button
        away = button(awayText()) {
            prefs.edit().putBoolean("away", !prefs.getBoolean("away", false)).apply()
            away.text = awayText()
        }
        button("Refresh log") { showLog() }
        button("Clear log") {
            deleteFile("log.txt")
            showLog()
        }
        logView = label("", 14f)
        logView.setTextIsSelectable(true)
        label("J.A.R.V.I.S. 1.1", 13f).setTypeface(null, Typeface.BOLD)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
            addView(box)
        })
        box.alpha = 0f
        box.animate().alpha(1f).setDuration(600).start()
    }

    override fun onResume() {
        super.onResume()
        showLog()
    }

    private fun showLog() {
        val access = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        val status = "Notification access: " + if (access) "granted" else "NOT granted"
        logView.text = status + "\n\n" + ReplyService.readLog(this).ifEmpty { "No messages yet" }
    }

    private fun awayText() = if (prefs.getBoolean("away", false)) "Away mode: ON" else "Away mode: OFF"

    private fun add(v: View) {
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.setMargins(0, 14, 0, 14)
        box.addView(v, lp)
    }

    private fun label(t: String, size: Float) = TextView(this).also {
        it.text = t
        it.textSize = size
        it.setTextColor(cyan)
        it.gravity = Gravity.CENTER
        add(it)
    }

    private fun field(title: String, pref: String, def: String, secret: Boolean): EditText {
        label(title, 14f)
        return EditText(this).also {
            it.setText(prefs.getString(pref, def))
            it.setTextColor(cyan)
            it.gravity = Gravity.CENTER
            it.inputType = InputType.TYPE_CLASS_TEXT or
                if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_MULTI_LINE
            add(it)
        }
    }

    private fun button(t: String, onTap: () -> Unit) = Button(this).also { b ->
        b.text = t
        b.setTextColor(cyan)
        b.background = GradientDrawable().apply { setColor(teal); setCornerRadius(40f) }
        b.setOnClickListener {
            b.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80).withEndAction {
                b.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
            }.start()
            onTap()
        }
        add(b)
    }
}
