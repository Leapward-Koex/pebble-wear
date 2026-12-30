package org.pebbleos.phone

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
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

/** Shared editor layout. Keep the preview in sight unless it would crowd out the settings. */
internal class WatchStyleDialog(
    context: Context,
    heading: String,
    sample: View,
    sampleLimit: Int = Int.MAX_VALUE,
    private val dirty: () -> Boolean,
    save: () -> Unit
) : ComponentDialog(context) {
    private val screen = context.resources.configuration
    private val widthDp = minOf(screen.screenWidthDp - 20, 468)
    private val heightDp = minOf(screen.screenHeightDp - 44, 840)
    private val compact = widthDp < 320 || screen.fontScale > 1.25f
    val diameter = minOf(sampleLimit, dp(context, minOf(176, (widthDp - 56) / 2)))
    val controls = Ui.column(context)
    val caption = title(context, "Preview", 16, LIME)
    val note = text(context, "", 13, HERO_DETAIL).apply {
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
    }
    private val tools = Ui.column(context)
    private var confirmation: AlertDialog? = null

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setCanceledOnTouchOutside(false)
        onBackPressedDispatcher.addCallback { exit() }
        val root = panel(context, PAPER, 26, 14)
        val scrollBody = Ui.column(context)
        val header = if (heightDp < 590 || compact) scrollBody else root
        add(header, title(context, heading, 22, INK), 12)
        val stage = panel(context, HERO, 20, 12).apply {
            orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val ring = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
                setStroke(dp(context, 2), 0x40ffffff)
            }
        }
        sample.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.BLACK)
        }
        sample.clipToOutline = true
        ring.addView(sample, FrameLayout.LayoutParams(diameter, diameter, Gravity.CENTER))
        val size = diameter + dp(context, 6)
        stage.addView(ring, LinearLayout.LayoutParams(size, size))
        add(tools, caption, 2)
        add(tools, note, 6)
        stage.addView(tools, if (compact) {
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 10) }
        } else {
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(context, 12) }
        })
        add(header, stage, 12)
        scrollBody.addView(controls)
        root.addView(ScrollView(context).apply { addView(scrollBody) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val actions = LinearLayout(context).apply { setPadding(0, dp(context, 8), 0, 0) }
        actions.addView(button(context, "Cancel", PAPER, FOREST, 0, ::exit), LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(button(context, "Apply", FOREST, ON_PRIMARY, 0) { save() }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(actions)
        setContentView(root)
    }

    fun previewAction(label: String, action: () -> Unit) =
        button(context, label, HERO, HERO_INK, HERO_DETAIL) { action() }.apply {
            minimumHeight = dp(context, 48)
            setPadding(dp(context, 6), dp(context, 4), dp(context, 6), dp(context, 4))
            add(tools, this, 4)
        }

    private fun exit() {
        if (!dirty()) {
            cancel()
            return
        }
        confirmation = AlertDialog.Builder(context).setTitle("Discard changes?")
            .setMessage("These edits haven’t been applied to your watch.")
            .setNegativeButton("Keep editing", null)
            .setPositiveButton("Discard") { _, _ -> cancel() }.show()
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(dp(context, widthDp), dp(context, heightDp))
    }

    override fun onStop() {
        confirmation?.dismiss()
        confirmation = null
        super.onStop()
    }
}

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
    private val spacingLimit by lazy { DisplayStyle.spacingLimit(options) }
    private val supportsGrid by lazy { DisplayStyle.supportsGrid(options) }
    private var face = ""
    private var draft = DisplayStyle()
    private var zoomed = false
    private val preview = MutableStateFlow<DisplayStyle?>(draft)
    private var rendering: Job? = null
    private var picker: AlertDialog? = null
    private lateinit var sheet: WatchStyleDialog
    private val controls get() = sheet.controls

    private fun current() = profiles?.getDataMap(face)?.let { DisplayStyle.read(it) } ?: defaults

    override fun onSaveInstanceState(state: Bundle) {
        state.putString("face", face)
        state.putString("draft", draft.encode())
        state.putBoolean("zoomed", zoomed)
        super.onSaveInstanceState(state)
    }

    override fun onCreateDialog(state: Bundle?): Dialog {
        face = state?.getString("face").orEmpty()
        draft = DisplayStyle.decode(state?.getString("draft")) ?: current()
        zoomed = state?.getBoolean("zoomed") == true
        val context = requireContext()
        val image = ImageView(context).apply { isFocusable = true }
        sheet = WatchStyleDialog(context, "Display appearance", image, panelSize, { draft != current() }) {
            if (preview.value == null && draft != current()) {
                preview.value = draft
                picker = AlertDialog.Builder(context).setTitle("Apply your edits?")
                    .setMessage("You were looking at the saved style. Your edited preview is now visible.")
                    .setNegativeButton("Keep editing", null)
                    .setPositiveButton("Apply") { _, _ -> save(draft) }.show()
            } else {
                save(draft)
            }
        }
        val diameter = sheet.diameter
        fun compare() {
            preview.value = if (preview.value == null) draft else null
        }
        val compareButton = sheet.previewAction("Show saved", ::compare)
        image.setOnClickListener { compare() }
        lateinit var zoomButton: Button
        fun updateZoom() {
            zoomButton.text = if (zoomed) { "Full face" } else { "4× zoom" }
            (image.drawable as? BitmapDrawable)?.setFilterBitmap(!zoomed)
            if (zoomed) {
                val offset = ((diameter - panelSize * 4) / 2).toFloat()
                image.scaleType = ImageView.ScaleType.MATRIX
                image.imageMatrix = Matrix().apply {
                    setScale(4f, 4f)
                    postTranslate(offset, offset)
                }
            } else {
                image.scaleType = ImageView.ScaleType.FIT_CENTER
            }
        }
        zoomButton = sheet.previewAction("4× zoom") {
            zoomed = !zoomed
            updateZoom()
        }
        updateZoom()
        preview.value = draft
        val resolution = panelSize
        val hideButtons = touchOnly
        rendering = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                preview.collect { selection ->
                    val style = selection ?: current()
                    val saved = selection == null
                    sheet.caption.text = if (saved) "Saved style" else "Preview"
                    compareButton.text = if (saved) "Show preview" else "Show saved"
                    image.contentDescription = compareButton.text
                    val bitmap = withContext(Dispatchers.Default) {
                        val pixels = DisplaySample.render(resolution, style.scaling, style.colour, style.spacing,
                            hideButtons, style.gridColour, style.gridOpacity)
                        Bitmap.createBitmap(pixels, resolution, resolution, Bitmap.Config.ARGB_8888).apply {
                            density = Bitmap.DENSITY_NONE
                        }
                    }
                    if (selection == preview.value) {
                        image.setImageDrawable(BitmapDrawable(resources, bitmap).apply { setFilterBitmap(!zoomed) })
                    }
                }
            }
        }
        refresh(draft)
        return sheet
    }

    override fun onDestroyView() {
        picker?.dismiss()
        picker = null
        rendering?.cancel()
        super.onDestroyView()
    }

    private fun supported(style: DisplayStyle): Boolean {
        val message = when {
            style.spacing > spacingLimit -> "Update the watch for grid lines thicker than $spacingLimit%."
            style.customGrid && !supportsGrid -> "Update the watch to use grid colour and opacity."
            else -> return true
        }
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
        return false
    }

    private fun save(style: DisplayStyle?) {
        if (style != null && !supported(style)) {
            return
        }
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
        val target = face.ifBlank { "Watch default" }
        sheet.note.text = "$target\n180 px sample → $panelSize px"
        if (profiles != null) {
            val detail = when {
                face.isNotEmpty() && profiles?.containsKey(face) == true -> "Only this face uses this profile."
                face.isNotEmpty() -> "Apply to create a profile for this face."
                activeFace.isNotBlank() && profiles?.containsKey(activeFace) == true ->
                    "$activeFace has its own profile. Select it to edit that face."
                else -> "Used by all faces without a profile."
            }
            add(controls, item(context, R.drawable.ic_watch, "Apply to · $target", detail, ::chooseTarget), 12)
        }
        val appearance = group(context)
        val note = when (draft.scaling) {
            "inset" -> if (touchOnly) "Touch only expands the inset to fill the screen." else "Leaves room for buttons around the face."
            "double", "triple" -> "Only 180 px faces use fixed scaling. Native apps still fill the screen."
            "nearest" -> "Sharp edges can give lines uneven widths."
            "full" -> "Smooths the face across the full screen."
            else -> "Blends pixel edges to keep lines even."
        }
        join(appearance, row(context, "Scaling", scaleNames.getValue(draft.scaling) + "\n" + note) {
            choose("Scaling", scaleNames, draft.scaling) { refresh(draft.copy(scaling = it)) }
        })
        join(appearance, row(context, "Colour filter", colourNames.getValue(draft.colour)) {
            choose("Colour filter", colourNames, draft.colour) { refresh(draft.copy(colour = it)) }
        })
        add(controls, appearance, 16)
        add(controls, title(context, "Pixel grid", 18, INK), 8)
        val grid = panel(context, SURFACE, 18, 16)
        val gapLabel = text(context, "", 14, MUTED)
        fun showGap() {
            val pitch = DisplaySample.pixelPitch(panelSize, draft.scaling, draft.spacing, touchOnly)
            val gap = pitch * draft.spacing / 100
            gapLabel.text = when {
                draft.spacing == 0 -> "Grid off. Increase thickness to show lines."
                draft.gridOpacity == 0 -> "Grid hidden. Increase opacity to show lines."
                else -> "Line width on watch · %.2f px".format(gap)
            }
        }
        showGap()
        percentSlider(grid, "Line thickness", draft.spacing, spacingLimit, gapLabel) {
            draft = draft.copy(spacing = it)
            showGap()
        }
        if (supportsGrid) {
            percentSlider(grid, "Opacity", draft.gridOpacity, 100) {
                draft = draft.copy(gridOpacity = it)
                showGap()
            }
            val colour = row(context, "Grid colour", draft.gridName, ::chooseGridColour)
            colour.addView(swatch(draft.gridColour), 1)
            add(grid, colour, 0)
        } else {
            add(grid, text(context, "Update the watch to adjust grid colour and opacity.", 14, MUTED), 4)
        }
        if (spacingLimit < WatchOptions.MAX_SPACING) {
            add(grid, text(context, "This watch supports lines up to $spacingLimit% thick.", 14, MUTED), 0)
        }
        add(controls, grid, 12)
        add(controls, row(context, "Phone presets", "Save, load or manage styles on this phone") {
            preview.value = draft
            DisplayPresets(context).show(draft) { preset ->
                if (supported(preset)) {
                    refresh(preset)
                }
            }
        }, 8)
        add(controls, button(context, "Restore display defaults", SURFACE, FOREST, LINE) {
            refresh(DisplayStyle())
        }, 8)
        if (face.isNotEmpty() && profiles?.containsKey(face) == true) {
            add(controls, button(context, "Remove face profile", SURFACE, FOREST, LINE) {
                picker = AlertDialog.Builder(context).setTitle("Remove profile for $face?")
                    .setMessage("This face will use the watch default.").setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove") { _, _ -> save(null) }.show()
            }, 8)
        }
    }

    private fun percentSlider(parent: LinearLayout, name: String, value: Int, limit: Int, detail: View? = null, change: (Int) -> Unit) {
        val context = requireContext()
        val heading = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(title(context, name, 16, INK), LinearLayout.LayoutParams(0, -2, 1f))
        val label = title(context, "$value%", 16, FOREST)
        heading.addView(label)
        val slider = SeekBar(context).apply {
            max = limit
            progress = value
            keyProgressIncrement = 1
            minimumHeight = dp(context, 48)
            contentDescription = name
            if (Build.VERSION.SDK_INT >= 30) stateDescription = "$value%"
        }
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(slider: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                change(progress)
                preview.value = draft
                label.text = "$progress%"
                if (Build.VERSION.SDK_INT >= 30) slider.stateDescription = "$progress%"
            }
            override fun onStartTrackingTouch(slider: SeekBar) {}
            override fun onStopTrackingTouch(slider: SeekBar) {}
        })
        add(parent, heading, 2)
        if (detail != null) add(parent, detail, 0)
        add(parent, slider, 4)
    }

    private fun swatch(colour: Int) = View(requireContext()).apply {
        layoutParams = LinearLayout.LayoutParams(dp(context, 28), dp(context, 28))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(colour)
            setStroke(dp(context, 1), context.getColor(LINE))
        }
    }

    private fun chooseGridColour() {
        val context = requireContext()
        val content = Ui.column(context)
        val inset = dp(context, 20)
        content.setPadding(inset, 0, inset, 0)
        val sample = swatch(draft.gridColour)
        val field = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            hint = "#RRGGBB"
            contentDescription = "Hex colour"
            setSingleLine()
            setText(gridHex(draft.gridColour))
            selectAll()
            doAfterTextChanged { value ->
                val colour = parseGridHex(value.toString())
                sample.visibility = if (colour == null) View.INVISIBLE else View.VISIBLE
                if (colour != null) (sample.background as GradientDrawable).setColor(colour)
            }
        }
        val custom = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(field, LinearLayout.LayoutParams(0, -2, 1f))
            addView(sample)
        }
        add(content, custom, 8)
        val columns = if (resources.configuration.fontScale > 1.2f || resources.configuration.screenWidthDp < 360) 1 else 2
        for (pair in gridColours.entries.chunked(columns)) {
            val choices = LinearLayout(context)
            for ((colour, name) in pair) {
                val chip = LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(context, 48)
                    background = tap(context, SURFACE, 14, LINE)
                    isFocusable = true
                    val pad = dp(context, 8)
                    setPadding(pad, pad, pad, pad)
                    addView(swatch(colour))
                    addView(text(context, name, 14, INK).apply { setPaddingRelative(pad, 0, 0, 0) })
                    setOnClickListener {
                        field.setText(gridHex(colour))
                        field.selectAll()
                    }
                }
                choices.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (choices.childCount > 0) marginStart = dp(context, 8)
                })
            }
            add(content, choices, 8)
        }
        val dialog = AlertDialog.Builder(context).setTitle("Grid colour")
            .setView(ScrollView(context).apply { addView(content) })
            .setPositiveButton("Preview", null).setNegativeButton("Cancel", null).show()
        picker = dialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val colour = parseGridHex(field.text.toString())
            if (colour == null) {
                field.error = "Enter six hex digits, e.g. #1E2121."
            } else {
                dialog.dismiss()
                refresh(draft.copy(gridColour = colour))
            }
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
            picker = AlertDialog.Builder(requireContext()).setTitle("Watch face profiles")
                .setMessage("Open a Pebble face on the watch, then refresh watch settings to create a profile for it.")
                .setPositiveButton("OK", null).show()
            return
        }
        choose("Apply to", targets, face) { target ->
            fun switchTarget(keepChanges: Boolean) {
                face = target
                refresh(if (keepChanges) draft else current())
            }
            if (face == target) return@choose
            if (draft == current()) {
                switchTarget(false)
            } else {
                picker = AlertDialog.Builder(requireContext())
                    .setTitle("Move edits to ${targets.getValue(target)}?")
                    .setMessage("Move your changes to the new preview, or discard them and load its saved style. Nothing changes on the watch until you tap Apply.")
                    .setPositiveButton("Move edits") { _, _ -> switchTarget(true) }
                    .setNegativeButton("Cancel", null)
                    .setNeutralButton("Discard edits") { _, _ -> switchTarget(false) }
                    .show()
            }
        }
    }

    private fun choose(title: String, choices: Map<String, String>, selected: String, picked: (String) -> Unit) {
        val keys = choices.keys.toList()
        picker = AlertDialog.Builder(requireContext()).setTitle(title)
            .setSingleChoiceItems(choices.values.toTypedArray(), keys.indexOf(selected)) { dialog, index ->
                dialog.dismiss()
                picked(keys[index])
            }.setNegativeButton("Cancel", null).show()
    }
}
