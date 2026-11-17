package io.clairveil.sample.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.math.BigDecimal
import java.math.BigInteger

internal class SampleViews(val context: Context) {
    val ink = Color.rgb(29, 36, 34)
    val muted = Color.rgb(98, 108, 104)
    val accent = Color.rgb(8, 127, 91)
    val warning = Color.rgb(153, 86, 12)
    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
    fun column(): LinearLayout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun row(): LinearLayout = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    fun page(content: LinearLayout): ScrollView = ScrollView(context).apply { isFillViewport = true; addView(content.apply { setPadding(dp(20), dp(12), dp(20), dp(24)) }) }
    fun text(value: String = "", size: Float = 14f, bold: Boolean = false, mono: Boolean = false): TextView = TextView(context).apply {
        text = value; textSize = size; setTextColor(ink); setTextIsSelectable(true)
        if (mono) typeface = Typeface.MONOSPACE else if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }
    fun section(parent: LinearLayout, title: String) { parent.addView(text(title, 16f, bold = true).apply { setPadding(0, dp(20), 0, dp(8)) }) }
    fun divider(parent: LinearLayout) { parent.addView(View(context).apply { setBackgroundColor(Color.rgb(225, 230, 227)) }, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(12); bottomMargin = dp(8) }) }
    fun button(label: String, tag: String, action: () -> Unit): Button = Button(context).apply { text = label; isAllCaps = false; this.tag = tag; minHeight = dp(48); setOnClickListener { action() } }
    fun icon(resource: Int, label: String, action: () -> Unit): ImageButton = ImageButton(context).apply {
        setImageResource(resource); contentDescription = label
        if (Build.VERSION.SDK_INT >= 26) tooltipText = label
        val value = android.util.TypedValue(); context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, value, true); setBackgroundResource(value.resourceId)
        imageTintList = android.content.res.ColorStateList.valueOf(accent)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)); setPadding(dp(12), dp(12), dp(12), dp(12)); setOnClickListener { action() }
    }
    fun field(parent: LinearLayout, label: String, tag: String, numeric: Boolean = false, secret: Boolean = false, multiline: Boolean = false): EditText {
        parent.addView(text(label, 12f).apply { setTextColor(muted) })
        return EditText(context).apply {
            this.tag = tag; textSize = 14f; minHeight = dp(48); maxLines = if (multiline) 6 else 2
            inputType = when { secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; numeric -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
            if (multiline) inputType = inputType or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            if (secret) { isSaveEnabled = false; if (Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO }
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
    }
    fun spinner(values: List<String>, tag: String): Spinner = Spinner(context).apply { this.tag = tag; adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, values); minimumHeight = dp(48) }
    fun address(parent: LinearLayout, label: String): TextView {
        section(parent, label)
        val value = text("--", 12f, mono = true)
        parent.addView(row().apply { addView(value, LinearLayout.LayoutParams(0, -2, 1f)); addView(icon(android.R.drawable.ic_menu_save, "Copy $label") { copy(label, value.text.toString()) }) })
        return value
    }
    fun copy(label: String, value: String) { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, value)); Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show() }
    fun amount(value: BigInteger?, exponent: Int, symbol: String): String = value?.let { BigDecimal(it).movePointLeft(exponent).stripTrailingZeros().toPlainString() + " " + symbol } ?: "--"
}
