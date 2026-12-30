package org.pebbleos.phone

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import com.google.android.gms.wearable.DataMap
import java.time.ZoneId
import org.pebbleos.bridge.AmbientStyle
import org.pebbleos.bridge.AmbientStyle.*
import org.pebbleos.bridge.WatchOptions.*
import org.pebbleos.bridge.ui.AmbientClock
import org.pebbleos.bridge.ui.Ui
import org.pebbleos.phone.PhoneUi.*

class AmbientEditor : DialogFragment() {
    companion object {
        private const val RESULT = "ambientEditor"

        private fun watch(context: Context) =
            context.getSharedPreferences("bridge", Context.MODE_PRIVATE).getString("watch", null)

        private fun label(choice: Enum<*>): String = when (choice) {
            DateLine.DAY_DATE -> "Day and date"
            DateLine.DATE -> "Month and day"
            DateLine.WEEKDAY -> "Day of the week"
            DateLine.NUMERIC -> "Numeric date"
            else -> choice.name.lowercase().replaceFirstChar { it.uppercase() }
        }

        internal fun summary(options: DataMap): String {
            val style = AmbientStyle.decode(options.getString(AmbientStyle.KEY))
            return listOf(style.layout(), style.font(), style.ink()).joinToString(" · ", transform = ::label)
        }

        internal fun listen(activity: FragmentActivity, onSave: (DataMap) -> Unit) {
            activity.supportFragmentManager.setFragmentResultListener(RESULT, activity) { _, result ->
                if (watch(activity) != result.getString("watch")) {
                    Toast.makeText(activity, "Watch selection changed. Reopen clock settings.", Toast.LENGTH_LONG).show()
                } else {
                    onSave(DataMap().apply {
                        putString(AmbientStyle.KEY, result.getString(AmbientStyle.KEY, AmbientStyle.DEFAULT))
                        putBoolean(AOD_DATE, result.getBoolean(AOD_DATE, DEFAULT_AOD_DATE))
                        putBoolean(AOD_BATTERY, result.getBoolean(AOD_BATTERY, DEFAULT_AOD_BATTERY))
                    })
                }
            }
        }

        internal fun show(activity: FragmentActivity, options: DataMap) {
            val manager = activity.supportFragmentManager
            if (manager.isStateSaved || manager.findFragmentByTag(RESULT) != null) {
                return
            }
            val editor = AmbientEditor()
            editor.arguments = Bundle().apply {
                putString("watch", watch(activity))
                putString(AmbientStyle.KEY, options.getString(AmbientStyle.KEY))
                putBoolean(AOD_DATE, options.getBoolean(AOD_DATE, DEFAULT_AOD_DATE))
                putBoolean(AOD_BATTERY, options.getBoolean(AOD_BATTERY, DEFAULT_AOD_BATTERY))
            }
            editor.show(manager, RESULT)
        }
    }

    private lateinit var style: AmbientStyle
    private var showDate = DEFAULT_AOD_DATE
    private var showBattery = DEFAULT_AOD_BATTERY
    private var lowBit = false
    private lateinit var clock: AmbientClock
    private lateinit var preview: View
    private lateinit var sheet: WatchStyleDialog
    private val controls get() = sheet.controls
    private lateinit var modeButton: Button
    private var picker: AlertDialog? = null

    private fun saveDraft(target: Bundle) {
        target.putString("watch", requireArguments().getString("watch"))
        target.putString(AmbientStyle.KEY, style.encode())
        target.putBoolean(AOD_DATE, showDate)
        target.putBoolean(AOD_BATTERY, showBattery)
        target.putBoolean("lowBit", lowBit)
    }

    override fun onSaveInstanceState(state: Bundle) {
        saveDraft(state)
        super.onSaveInstanceState(state)
    }

    override fun onCreateDialog(state: Bundle?): Dialog {
        val draft = state ?: requireArguments()
        style = AmbientStyle.decode(draft.getString(AmbientStyle.KEY))
        showDate = draft.getBoolean(AOD_DATE, DEFAULT_AOD_DATE)
        showBattery = draft.getBoolean(AOD_BATTERY, DEFAULT_AOD_BATTERY)
        lowBit = draft.getBoolean("lowBit")
        val context = requireContext()
        clock = AmbientClock(context, true)
        preview = clockView(clock, true)
        sheet = WatchStyleDialog(context, "Minimal clock", preview, dirty = ::hasChanges) {
            parentFragmentManager.setFragmentResult(RESULT, Bundle().also(::saveDraft))
            dismiss()
        }
        modeButton = sheet.previewAction("Monochrome") {
            lowBit = !lowBit
            updatePreview()
        }
        preview.apply {
            isFocusable = true
            setOnClickListener { modeButton.performClick() }
        }
        refresh()
        return sheet
    }

    private fun hasChanges(): Boolean {
        val original = requireArguments()
        return style != AmbientStyle.decode(original.getString(AmbientStyle.KEY)) ||
            showDate != original.getBoolean(AOD_DATE, DEFAULT_AOD_DATE) ||
            showBattery != original.getBoolean(AOD_BATTERY, DEFAULT_AOD_BATTERY)
    }

    private fun clockView(renderer: AmbientClock, main: Boolean) = object : View(requireContext()) {
        override fun onDraw(canvas: Canvas) {
            renderer.draw(canvas, width, height, main && lowBit, true, showDate, showBattery)
        }
    }

    private fun updatePreview() {
        sheet.caption.text = if (lowBit) "Monochrome preview" else "Colour preview"
        sheet.note.text = if (showBattery) "Phone time · Sample battery at 78%" else "Phone time"
        modeButton.text = if (lowBit) "Show colour" else "Monochrome"
        preview.contentDescription = modeButton.text
        preview.invalidate()
    }

    override fun onDestroyView() {
        picker?.dismiss()
        picker = null
        super.onDestroyView()
    }

    private fun refresh() {
        clock.configure(style)
        updatePreview()
        val context = requireContext()
        controls.removeAllViews()
        add(controls, title(context, "Layout", 17, INK), 8)
        layoutChoices()
        colourChoices()
        val settings = group(context)
        choice(settings, "Font", Font.values().toList(), style.font()) {
            style = AmbientStyle(style.layout(), it, style.ink(), style.dateLine(), style.zone())
        }
        val date = style.dateLine().takeIf { showDate }
        choice(settings, "Date", listOf(null) + DateLine.values(), date) {
            showDate = it != null
            style = AmbientStyle(style.layout(), style.font(), style.ink(), it ?: style.dateLine(), style.zone())
        }
        join(settings, toggle(context, "Watch battery", "Show the remaining percentage", showBattery) {
            showBattery = !showBattery
            refresh()
        })
        join(settings, row(context, "Second time zone", style.city().ifBlank { "Off" }, ::chooseZone))
        add(controls, settings, 12)
        add(controls, text(context, "Monochrome simulates a low-bit display. Your watch sets its own time and brightness.", 14, MUTED), 12)
        add(controls, button(context, "Restore defaults", SURFACE, FOREST, LINE) {
            style = AmbientStyle.decode(AmbientStyle.DEFAULT)
            showDate = DEFAULT_AOD_DATE
            showBattery = DEFAULT_AOD_BATTERY
            lowBit = false
            refresh()
        }, 8)
    }

    private fun layoutChoices() {
        val context = requireContext()
        val screen = resources.configuration
        val columns = if (screen.screenWidthDp < 352 || screen.fontScale > 1.15f) 2 else 4
        for (layouts in Layout.values().toList().chunked(columns)) {
            val row = LinearLayout(context)
            for (layout in layouts) {
                val variant = AmbientStyle(layout, style.font(), style.ink(), style.dateLine(), style.zone())
                val selected = layout == style.layout()
                val renderer = AmbientClock(context, true).apply { configure(variant) }
                val tile = Ui.column(context).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(context, 10), 0, dp(context, 8))
                    contentDescription = label(layout)
                    isSelected = selected
                    isFocusable = true
                    background = if (selected) tap(context, MINT, 16, FOREST) else tap(context, SURFACE, 16, LINE)
                    setOnClickListener {
                        style = variant
                        refresh()
                    }
                }
                val size = dp(context, 50)
                tile.addView(clockView(renderer, false).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.BLACK)
                    }
                    clipToOutline = true
                }, LinearLayout.LayoutParams(size, size))
                tile.addView(title(context, label(layout), 13, if (selected) FOREST else INK).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(context, 6), 0, 0)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                row.addView(tile, LinearLayout.LayoutParams(0, -1, 1f).apply {
                    if (row.childCount > 0) marginStart = dp(context, 6)
                })
            }
            add(controls, row, 10)
        }
    }

    private fun colourChoices() {
        val context = requireContext()
        add(controls, title(context, "Colour · ${label(style.ink())}", 17, INK), 4)
        val swatches = if (resources.configuration.screenWidthDp < 336) 3 else 6
        for (colours in Ink.values().toList().chunked(swatches)) {
            val row = LinearLayout(context)
            for (colour in colours) {
                val selected = style.ink() == colour
                val option = FrameLayout(context).apply {
                    contentDescription = label(colour)
                    isFocusable = true
                    isSelected = selected
                    background = tap(context, PAPER, 16, 0)
                    setOnClickListener {
                        style = AmbientStyle(style.layout(), style.font(), colour, style.dateLine(), style.zone())
                        lowBit = false
                        refresh()
                    }
                }
                val dot = View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(colour.argb)
                        setStroke(dp(context, if (selected) 2 else 1), context.getColor(if (selected) FOREST else LINE))
                    }
                }
                option.addView(dot, FrameLayout.LayoutParams(dp(context, 36), dp(context, 36), Gravity.CENTER))
                if (selected) {
                    option.addView(icon(context, R.drawable.ic_check, ON_LIME),
                        FrameLayout.LayoutParams(dp(context, 20), dp(context, 20), Gravity.CENTER))
                }
                row.addView(option, LinearLayout.LayoutParams(0, dp(context, 50), 1f))
            }
            add(controls, row, 10)
        }
    }

    private fun <Choice : Enum<*>?> choice(parent: LinearLayout, name: String, choices: List<Choice>, current: Choice, apply: (Choice) -> Unit) {
        val labels = choices.map { it?.let(::label) ?: "Off" }
        val selected = choices.indexOf(current)
        val context = requireContext()
        join(parent, row(context, name, labels[selected]) {
            picker = AlertDialog.Builder(context).setTitle(name)
                .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                    dialog.dismiss()
                    apply(choices[index])
                    refresh()
                }.setNegativeButton("Cancel", null).show()
        })
    }

    private fun chooseZone() {
        val context = requireContext()
        val zones = listOf("", "UTC") + ZoneId.getAvailableZoneIds()
            .filter { it.contains('/') && !it.startsWith("Etc/") }.sorted()
        val labels = zones.map { it.replace('_', ' ').replace("/", " / ").ifEmpty { "Off" } }
        val body = Ui.column(context)
        val pad = dp(context, 20)
        body.setPaddingRelative(pad, 0, pad, 0)
        val search = EditText(context).apply {
            hint = "Search by city or region"
            setSingleLine()
        }
        body.addView(search)
        val empty = text(context, "No matching time zones", 15, MUTED)
        body.addView(empty)
        val results = ListView(context).apply { emptyView = empty }
        body.addView(results, LinearLayout.LayoutParams(-1, dp(context, 340)))
        fun filter(query: String) {
            val matches = zones.indices.filter { labels[it].contains(query, ignoreCase = true) }
            results.adapter = ArrayAdapter(context, android.R.layout.simple_list_item_single_choice, matches.map { labels[it] })
            results.choiceMode = ListView.CHOICE_MODE_SINGLE
            val selected = matches.indexOf(zones.indexOf(style.zone()))
            results.clearChoices()
            if (selected >= 0) {
                results.setItemChecked(selected, true)
            }
            results.setOnItemClickListener { _, _, position, _ ->
                picker?.dismiss()
                style = AmbientStyle(style.layout(), style.font(), style.ink(), style.dateLine(), zones[matches[position]])
                refresh()
            }
        }
        filter("")
        search.doAfterTextChanged { filter(it.toString().trim()) }
        picker = AlertDialog.Builder(context).setTitle("Second time zone").setView(body)
            .setNegativeButton("Cancel", null).show()
    }
}
