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
import android.view.Window
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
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
    private lateinit var controls: LinearLayout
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
        val root = Ui.column(context)
        val inset = dp(context, 14)
        root.setPadding(inset, inset, inset, inset)
        root.setBackgroundColor(context.getColor(PAPER))
        val scrollBody = Ui.column(context)
        val screen = resources.configuration
        val header = if (screen.screenHeightDp < 560 || screen.fontScale > 1.4f) { scrollBody } else { root }
        add(header, title(context, "Minimal clock", 21, INK), 10)
        preview = object : View(context) {
            override fun onDraw(canvas: Canvas) {
                clock.draw(canvas, width, height, lowBit, true, showDate, showBattery)
            }
        }.apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
            }
            clipToOutline = true
            isFocusable = true
        }
        val diameter = dp(context, minOf((screen.screenHeightDp / 4).coerceIn(130, 215), screen.screenWidthDp - 72))
        header.addView(preview, LinearLayout.LayoutParams(diameter, diameter).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val caption = text(context, "", 13, MUTED).apply { gravity = Gravity.CENTER }
        fun updateCaption() {
            caption.text = if (lowBit) { "Low-bit preview · Tap to show colour" } else { "Tap for low-bit preview" }
            preview.contentDescription = caption.text
        }
        updateCaption()
        preview.setOnClickListener {
            lowBit = !lowBit
            updateCaption()
            preview.invalidate()
        }
        add(header, caption, 8)
        controls = Ui.column(context)
        scrollBody.addView(controls)
        root.addView(ScrollView(context).apply { addView(scrollBody) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val actions = LinearLayout(context)
        actions.addView(button(context, "Cancel", PAPER, FOREST, 0) { dismiss() }, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(button(context, "Apply", FOREST, ON_PRIMARY, 0) {
            parentFragmentManager.setFragmentResult(RESULT, Bundle().also(::saveDraft))
            dismiss()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(actions)
        refresh()
        return Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(root)
        }
    }

    override fun onStart() {
        super.onStart()
        val screen = resources.configuration
        dialog?.window?.setLayout(dp(requireContext(), minOf(screen.screenWidthDp - 12, 460)),
            dp(requireContext(), minOf(screen.screenHeightDp - 44, 820)))
    }

    override fun onDestroyView() {
        picker?.dismiss()
        picker = null
        super.onDestroyView()
    }

    private fun refresh() {
        clock.configure(style)
        preview.invalidate()
        val context = requireContext()
        controls.removeAllViews()
        choice("Layout", Layout.values().toList(), style.layout()) {
            style = AmbientStyle(it, style.font(), style.ink(), style.dateLine(), style.zone())
        }
        choice("Font", Font.values().toList(), style.font()) {
            style = AmbientStyle(style.layout(), it, style.ink(), style.dateLine(), style.zone())
        }
        choice("Colour", Ink.values().toList(), style.ink()) {
            style = AmbientStyle(style.layout(), style.font(), it, style.dateLine(), style.zone())
        }
        val date = style.dateLine().takeIf { showDate }
        choice("Date", listOf(null) + DateLine.values(), date) {
            showDate = it != null
            style = AmbientStyle(style.layout(), style.font(), style.ink(), it ?: style.dateLine(), style.zone())
        }
        add(controls, toggle(context, "Watch battery", "Preview uses a sample value of 78%", showBattery) {
            showBattery = !showBattery
            refresh()
        }, 8)
        add(controls, row(context, "Second time zone", style.city().ifBlank { "Off" }, ::chooseZone), 8)
        add(controls, text(context, "The preview uses phone time. Your watch uses its own clock and brightness settings.", 14, MUTED), 10)
        add(controls, button(context, "Restore defaults", SURFACE, FOREST, LINE) {
            style = AmbientStyle.decode(AmbientStyle.DEFAULT)
            showDate = DEFAULT_AOD_DATE
            showBattery = DEFAULT_AOD_BATTERY
            refresh()
        }, 8)
    }

    private fun <Choice : Enum<*>?> choice(name: String, choices: List<Choice>, current: Choice, apply: (Choice) -> Unit) {
        val labels = choices.map { it?.let(::label) ?: "Off" }
        val selected = choices.indexOf(current)
        val context = requireContext()
        add(controls, row(context, name, labels[selected]) {
            picker = AlertDialog.Builder(context).setTitle(name)
                .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                    dialog.dismiss()
                    apply(choices[index])
                    refresh()
                }.setNegativeButton("Cancel", null).show()
        }, 8)
    }

    private fun chooseZone() {
        val context = requireContext()
        val zones = listOf("", "UTC") + ZoneId.getAvailableZoneIds()
            .filter { it.contains('/') && !it.startsWith("Etc/") }.sorted()
        val labels = zones.map { it.replace('_', ' ').replace("/", " / ").ifEmpty { "Off" } }
        val body = Ui.column(context)
        val search = EditText(context).apply {
            hint = "Search by city or region"
            setSingleLine()
        }
        body.addView(search)
        val results = ListView(context)
        body.addView(results, LinearLayout.LayoutParams(-1, dp(context, 340)))
        fun filter(query: String) {
            val matches = zones.indices.filter { labels[it].contains(query, ignoreCase = true) }
            results.adapter = ArrayAdapter(context, android.R.layout.simple_list_item_single_choice, matches.map { labels[it] })
            results.choiceMode = ListView.CHOICE_MODE_SINGLE
            val selected = matches.indexOf(zones.indexOf(style.zone()))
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
