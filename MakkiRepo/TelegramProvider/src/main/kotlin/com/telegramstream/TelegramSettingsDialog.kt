package com.telegramstream

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** The screen opened from CloudStream: Settings > Extensions > Telegram > (gear icon). */
object TelegramSettingsDialog {

    fun show(context: Context) {
        val density = context.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(8), px(20), px(8))
        }

        fun header(title: String) {
            root.addView(TextView(context).apply {
                text = title
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, px(18), 0, px(4))
            })
        }

        fun note(message: String) {
            root.addView(TextView(context).apply {
                text = message
                textSize = 12f
                alpha = 0.7f
                setPadding(0, 0, 0, px(6))
            })
        }

        fun field(hintText: String, value: String, inputType: Int = InputType.TYPE_CLASS_TEXT, multiLine: Boolean = false): EditText {
            val et = EditText(context).apply {
                hint = hintText
                setText(value)
                this.inputType = inputType or if (multiLine) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
                if (multiLine) {
                    minLines = 2
                    maxLines = 5
                } else {
                    setSingleLine(true)
                }
            }
            root.addView(et)
            return et
        }

        fun toggle(label: String, checked: Boolean): Switch {
            val sw = Switch(context).apply {
                text = label
                isChecked = checked
                setPadding(0, px(6), 0, px(6))
            }
            root.addView(sw)
            return sw
        }

        // ---------------------------------------------------------------- Channels
        header("Channels")
        note("Public channel usernames, separated by commas or new lines. Each one becomes a row on the home page and is searched by plain-text search. Restart CloudStream after changing this list.")
        val channelsEt = field("mychannel, anotherchannel", TelegramSettings.channelsRaw, multiLine = true)

        // ---------------------------------------------------------------- Endpoint
        header("Telegram endpoint (API)")
        note("Base address used instead of https://t.me. Leave the default, or enter a mirror (https://telegram.me), your own gateway or a Cloudflare Worker.")
        val endpointEt = field(TelegramSettings.DEFAULT_ENDPOINT, TelegramSettings.endpointRaw, InputType.TYPE_TEXT_VARIATION_URI)
        val mirrorSw = toggle("Try telegram.me / telegram.dog if the endpoint fails", TelegramSettings.mirrorFallback)
        note("Web proxy (optional). Every page and video URL is sent through it. Use {url} where the encoded address goes, e.g. https://my-worker.workers.dev/?url={url}")
        val webProxyEt = field("https://my-worker.workers.dev/?url={url}", TelegramSettings.webProxyTemplate, InputType.TYPE_TEXT_VARIATION_URI)

        // ---------------------------------------------------------------- Proxy
        header("Proxy")
        note("An HTTP or SOCKS5 proxy used for loading channels, posters and playing videos. Videos are routed through a small local forwarder on this device (not available while casting).")
        val proxySw = toggle("Use proxy", TelegramSettings.proxyEnabled)

        val types = listOf(TelegramSettings.PROXY_HTTP, TelegramSettings.PROXY_SOCKS5)
        val typeSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, types)
            setSelection(types.indexOf(TelegramSettings.proxyType).coerceAtLeast(0))
        }
        root.addView(typeSpinner)

        val hostEt = field("Proxy host (e.g. 192.168.1.10)", TelegramSettings.proxyHost, InputType.TYPE_TEXT_VARIATION_URI)
        val portEt = field(
            "Port (e.g. 8080)",
            if (TelegramSettings.proxyPort > 0) TelegramSettings.proxyPort.toString() else "",
            InputType.TYPE_CLASS_NUMBER
        )
        val userEt = field("Username (optional)", TelegramSettings.proxyUser)
        val passEt = field(
            "Password (optional)",
            TelegramSettings.proxyPass,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        note("SOCKS5 with username/password is best-effort on Android. If it fails, use a SOCKS5 proxy without login or an HTTP proxy.")

        fun updateProxyFieldsEnabled(on: Boolean) {
            for (v in listOf<View>(typeSpinner, hostEt, portEt, userEt, passEt)) {
                v.isEnabled = on
                v.alpha = if (on) 1f else 0.5f
            }
        }
        updateProxyFieldsEnabled(proxySw.isChecked)
        proxySw.setOnCheckedChangeListener { _, checked -> updateProxyFieldsEnabled(checked) }
        typeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {}
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        fun save() {
            TelegramSettings.channelsRaw = channelsEt.text.toString()
            TelegramSettings.endpointRaw = endpointEt.text.toString()
            TelegramSettings.mirrorFallback = mirrorSw.isChecked
            TelegramSettings.webProxyTemplate = webProxyEt.text.toString()
            TelegramSettings.proxyEnabled = proxySw.isChecked
            TelegramSettings.proxyType = types[typeSpinner.selectedItemPosition.coerceIn(0, types.lastIndex)]
            TelegramSettings.proxyHost = hostEt.text.toString()
            TelegramSettings.proxyPort = portEt.text.toString().trim().toIntOrNull() ?: 0
            TelegramSettings.proxyUser = userEt.text.toString()
            TelegramSettings.proxyPass = passEt.text.toString()
        }

        val scroll = ScrollView(context).apply { addView(root) }

        val dialog = AlertDialog.Builder(context)
            .setTitle("Telegram settings")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                save()
                Toast.makeText(context, "Telegram settings saved", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Save & Test", null)
            .create()

        dialog.show()

        // Neutral button must not close the dialog, so its listener is set after show().
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            save()
            Toast.makeText(context, "Testing connection...", Toast.LENGTH_SHORT).show()
            Thread {
                val result = TelegramNet.testConnection()
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, result, Toast.LENGTH_LONG).show()
                }
            }.start()
        }
    }
}
