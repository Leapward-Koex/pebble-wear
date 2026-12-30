package org.pebbleos.phone

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Toast
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.wearable.DataMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.pebbleos.bridge.WatchOptions
import org.pebbleos.bridge.ui.Ui
import org.pebbleos.phone.PhoneUi.*
import org.pebbleos.wear.DisplaySample

class DisplayEditor : DialogFragment() {
    companion object {
        private const val RESULT = "displayEditor"

        private fun watch(context: Context) =
            context.getSharedPreferences("bridge", Context.MODE_PRIVATE).getString("watch", null)

        internal fun listen(activity: FragmentActivity, onSave: (String, DisplayStyle?) -> Unit) {
            activity.supportFragmentManager.setFragmentResultListener(RESULT, activity) { _, result ->
                if (watch(activity) != result.getString("watch")) {
                    Toast.makeText(activity, "Watch selection changed. Reopen display settings.", Toast.LENGTH_LONG).show()
                } else {
                    onSave(result.getString("face").orEmpty(), DisplayStyle.decode(result.getString("style")))
                }
            }
        }

        internal fun show(activity: FragmentActivity, options: DataMap) {
            val manager = activity.supportFragmentManager
            if (manager.isStateSaved || manager.findFragmentByTag(RESULT) != null) {
                return
            }
            val editor = DisplayEditor()
            editor.arguments = Bundle().apply {
                putString("watch", watch(activity))
                putByteArray("options", options.toByteArray())
            }
            editor.show(manager, RESULT)
        }
    }

    private val options by lazy { DataMap.fromByteArray(requireArguments().getByteArray("options")!!) }
    private val defaults by lazy { DisplayStyle.read(options) }
    private val profiles by lazy { options.getDataMap(WatchOptions.PROFILES) }
    private val activeFace by lazy { options.getString(WatchOptions.ACTIVE_FACE).orEmpty() }
    private val panelSize by lazy { options.getInt(WatchOptions.PANEL_SIZE).takeIf { it in 260..800 } ?: 480 }
    private val touchOnly by lazy { options.getBoolean(WatchOptions.TOUCH_ONLY) }
    private var face = ""
    private var draft = DisplayStyle()
    private val preview = MutableStateFlow<DisplayStyle?>(draft)
    private var rendering: Job? = null
    private lateinit var controls: LinearLayout

    private fun current() = profiles?.getDataMap(face)?.let { DisplayStyle.read(it) } ?: defaults

    override fun onSaveInstanceState(state: Bundle) {
        state.putString("face", face)
        state.putString("draft", draft.encode())
        super.onSaveInstanceState(state)
    }

    override fun onCreateDialog(state: Bundle?): Dialog {
        face = state?.getString("face").orEmpty()
        draft = DisplayStyle.decode(state?.getString("draft")) ?: current()
        val context = requireContext()
        val root = Ui.column(context)
        val inset = dp(context, 14)
        root.setPadding(inset, inset, inset, inset)
        root.setBackgroundColor(context.getColor(PAPER))
        val scrollBody = Ui.column(context)
        val height = resources.configuration.screenHeightDp
        val header = if (height < 560 || resources.configuration.fontScale > 1.4f) { scrollBody } else { root }
        add(header, title(context, "Display appearance", 21, INK), 10)
        val image = ImageView(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
            }
            clipToOutline = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            isFocusable = true
        }
        val space = minOf((height / 4).coerceIn(130, 215), resources.configuration.screenWidthDp - 72)
        val diameter = minOf(panelSize, dp(context, space))
        header.addView(image, LinearLayout.LayoutParams(diameter, diameter).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val caption = text(context, "", 13, MUTED).apply { gravity = Gravity.CENTER }
        add(header, caption, 8)
        image.setOnClickListener { preview.value = if (preview.value == null) { draft } else { null } }
        preview.value = draft
        val resolution = panelSize
        val hideButtons = touchOnly
        rendering = lifecycleScope.launch {
            preview.collect { selection ->
                val style = selection ?: current()
                image.contentDescription = if (selection == null) { "Show preview" } else { "Compare with saved style" }
                caption.text = if (selection == null) {
                    "Saved style · Tap to return"
                } else {
                    "180 px sample on $panelSize px · Tap to compare"
                }
                val bitmap = withContext(Dispatchers.Default) {
                    val pixels = DisplaySample.render(resolution, style.scaling, style.colour, style.spacing, hideButtons)
                    Bitmap.createBitmap(pixels, resolution, resolution, Bitmap.Config.ARGB_8888)
                }
                if (selection == preview.value) {
                    image.setImageBitmap(bitmap)
                }
            }
        }
        controls = Ui.column(context)
        scrollBody.addView(controls)
        root.addView(ScrollView(context).apply { addView(scrollBody) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val actions = LinearLayout(context)
        actions.addView(button(context, "Cancel", PAPER, FOREST, 0) { dismiss() },
            LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(button(context, "Apply", FOREST, ON_PRIMARY, 0) { save(draft) },
            LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(actions)
        refresh(draft)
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
        rendering?.cancel()
        super.onDestroyView()
    }

    private fun save(style: DisplayStyle?) {
        val saved = profiles
        if (face.isNotEmpty() && style != null && saved != null && !saved.containsKey(face)
            && saved.size() >= WatchOptions.MAX_PROFILES) {
            Toast.makeText(requireContext(), "Remove a profile before saving another.", Toast.LENGTH_LONG).show()
            return
        }
        val result = Bundle().apply {
            putString("watch", requireArguments().getString("watch"))
            putString("face", face)
            putString("style", style?.encode())
        }
        parentFragmentManager.setFragmentResult(RESULT, result)
        dismiss()
    }

    private fun refresh(style: DisplayStyle) {
        draft = style
        preview.value = draft
        val context = requireContext()
        controls.removeAllViews()
        if (profiles != null) {
            val target = face.ifBlank { "Watch default" }
            val detail = when {
                face.isNotEmpty() -> "Only when this face is active"
                activeFace.isNotBlank() && profiles?.containsKey(activeFace) == true ->
                    "$activeFace has its own profile. Select it here to edit it."
                activeFace.isNotBlank() -> "All faces without a profile · Last seen $activeFace"
                else -> "All faces without a profile"
            }
            add(controls, row(context, "Apply to · $target", detail, ::chooseTarget), 8)
        }
        val spacing = title(context, "", 16, INK)
        val slider = SeekBar(context).apply {
            max = WatchOptions.MAX_SPACING
            progress = draft.spacing
            keyProgressIncrement = 1
            minimumHeight = dp(context, 44)
            contentDescription = "Pixel spacing"
        }
        fun showSpacing(value: Int) {
            spacing.text = "Pixel spacing · $value%"
            if (Build.VERSION.SDK_INT >= 30) {
                slider.stateDescription = "$value%"
            }
        }
        showSpacing(draft.spacing)
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(slider: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    draft = draft.copy(spacing = progress)
                    preview.value = draft
                    showSpacing(progress)
                }
            }
            override fun onStartTrackingTouch(slider: SeekBar) {}
            override fun onStopTrackingTouch(slider: SeekBar) {}
        })
        add(controls, spacing, 0)
        add(controls, slider, 4)
        add(controls, row(context, "Colour filter", colourNames.getValue(draft.colour)) {
            choose("Colour filter", colourNames, draft.colour) { refresh(draft.copy(colour = it)) }
        }, 8)
        add(controls, row(context, "Scaling", scaleNames.getValue(draft.scaling)) {
            choose("Scaling", scaleNames, draft.scaling) { refresh(draft.copy(scaling = it)) }
        }, 8)
        add(controls, row(context, "Presets", "Save, load or manage styles on this phone") {
            DisplayPresets(context).show(draft, ::refresh)
        }, 8)
        val note = when (draft.scaling) {
            "inset" -> if (touchOnly) { "Touch only expands the inset to fill the screen." } else { "Leaves room for buttons around the face." }
            "double", "triple" -> "Only 180 px faces support fixed scaling. Native apps still fill the screen."
            "nearest" -> "Sharp edges can give lines uneven widths."
            "full" -> "Smooths the full PebbleOS frame."
            else -> "Blends the edges of pixels to keep lines even."
        }
        add(controls, text(context, note, 14, MUTED), 10)
        add(controls, button(context, "Restore Area · Paper · 6%", SURFACE, FOREST, LINE) {
            refresh(DisplayStyle())
        }, 8)
        if (face.isNotEmpty() && profiles?.containsKey(face) == true) {
            add(controls, button(context, "Remove face profile", SURFACE, FOREST, LINE) {
                AlertDialog.Builder(context).setTitle("Remove profile for $face?")
                    .setMessage("This face will use the watch default.").setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove") { _, _ -> save(null) }.show()
            }, 8)
        }
    }

    private fun chooseTarget() {
        val saved = profiles?.keySet().orEmpty().filter { it.isNotBlank() }.sorted()
        val targets = linkedMapOf("" to "Watch default")
        if (activeFace.isNotBlank()) {
            targets[activeFace] = "$activeFace · Last seen"
        }
        for (name in saved) {
            if (name != activeFace) {
                targets[name] = name
            }
        }
        if (targets.size == 1) {
            AlertDialog.Builder(requireContext()).setTitle("Watch face profiles")
                .setMessage("Open a Pebble face on the watch, then refresh watch settings to create a profile for it.")
                .setPositiveButton("OK", null).show()
            return
        }
        choose("Apply to", targets, face) { target ->
            val editing = draft != current()
            face = target
            refresh(if (editing) { draft } else { current() })
        }
    }

    private fun choose(title: String, choices: Map<String, String>, selected: String, picked: (String) -> Unit) {
        val keys = choices.keys.toList()
        AlertDialog.Builder(requireContext()).setTitle(title)
            .setSingleChoiceItems(choices.values.toTypedArray(), keys.indexOf(selected)) { dialog, index ->
                dialog.dismiss()
                picked(keys[index])
            }.setNegativeButton("Cancel", null).show()
    }
}
