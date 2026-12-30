package org.pebbleos.phone

import android.app.AlertDialog
import android.content.Context
import android.text.InputFilter
import android.widget.EditText
import android.widget.Toast
import org.pebbleos.bridge.ui.Ui

internal class DisplayPresets(private val context: Context) {
    private val preferences = context.getSharedPreferences("displayPresets", Context.MODE_PRIVATE)
    private val saved get() = preferences.all.mapNotNull { (name, value) ->
        DisplayStyle.decode(value as? String)?.let { style -> name to style }
    }.sortedBy { (name, _) -> name.lowercase() }

    fun show(draft: DisplayStyle, load: (DisplayStyle) -> Unit) {
        val presets = saved
        val choices = listOf("Save preview as new preset") + presets.map { it.first }
        AlertDialog.Builder(context).setTitle("Presets on this phone")
            .setItems(choices.toTypedArray()) { _, selected ->
                if (selected == 0) {
                    namePreset(draft)
                } else {
                    val (name, style) = presets[selected - 1]
                    manage(name, style, draft, load)
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun manage(name: String, style: DisplayStyle, draft: DisplayStyle, load: (DisplayStyle) -> Unit) {
        AlertDialog.Builder(context).setTitle("$name\n${style.summary}")
            .setItems(arrayOf("Preview preset", "Replace with preview", "Rename", "Delete")) { _, selected ->
                when (selected) {
                    0 -> load(style)
                    1 -> confirm("Replace “$name”?", draft.summary, "Replace") {
                        preferences.edit().putString(name, draft.encode()).apply()
                    }
                    2 -> namePreset(style, name)
                    3 -> confirm("Delete “$name”?", "Watch settings will stay the same.", "Delete") {
                        preferences.edit().remove(name).apply()
                    }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun namePreset(style: DisplayStyle, original: String? = null) {
        val field = EditText(context).apply {
            hint = "Preset name"
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(32))
            setText(original.orEmpty())
            selectAll()
        }
        val content = Ui.column(context).apply {
            val inset = Ui.dp(context, 20f)
            setPadding(inset, 0, inset, 0)
            addView(field)
        }
        val dialog = AlertDialog.Builder(context).setTitle(if (original == null) { "Save preset" } else { "Rename preset" })
            .setMessage(style.summary).setView(content)
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = field.text.toString().trim()
            when {
                name.isBlank() -> field.error = "Enter a name."
                saved.any { (existing, _) -> existing != original && existing.equals(name, ignoreCase = true) } ->
                    field.error = "This name is in use."
                else -> {
                    val editor = preferences.edit()
                    if (original != null) {
                        editor.remove(original)
                    }
                    editor.putString(name, style.encode()).apply()
                    dialog.dismiss()
                    Toast.makeText(context, "Preset saved on this phone.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun confirm(title: String, detail: String, action: String, done: () -> Unit) {
        AlertDialog.Builder(context).setTitle(title).setMessage(detail)
            .setPositiveButton(action) { _, _ -> done() }.setNegativeButton("Cancel", null).show()
    }
}
