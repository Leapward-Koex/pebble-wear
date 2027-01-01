# Interactive display in Pebble Full

In the phone companion, select your watch and open **Watch → Display → Preview & edit appearance**.
The watch saves each choice locally. The defaults are **Direct · Area**, **Paper** and **6% grid line thickness** with **Charcoal** at **100% opacity**.
Changing one setting leaves the other settings, frame rate and [always-on mode](ALWAYS_ON_OPTIONS.md) intact.

## Preview and presets

The editor shows a sample 180 px watch face at your watch’s resolution. Choose **4× zoom** to inspect individual watch pixels. Tap **Show saved** or the sample to compare with the saved style. Tap **Show preview** to return to your edits. Dragging a slider only updates the phone preview. Choose **Apply** to send the style to the watch. The phone shows pending changes immediately and sends each setting in order, keeping your latest edit for a repeated setting. Tap the status at the top to retry or discard unsent changes after a connection failure.

Open **Phone presets → Save preview as new preset** to save a style on the phone. To use a preset, select it, choose **Preview preset** and tap **Apply**. Renaming or deleting a preset leaves the watch unchanged.

Under **Apply to**, choose **Watch default** or the last face seen on the watch. If you change targets with unsaved edits, choose **Move edits** to carry the draft over or **Discard edits** to load the target’s saved style. To add another face, open it on the watch and tap the refresh icon on the phone’s **Display** page before opening the editor. Existing profiles are also listed for editing or removal. The watch keeps up to 64 profiles. PebbleOS reports the face name in its existing launch check. Faces with the same name share a profile. Other apps, menus and unidentified faces use the default. Ambient display settings are independent.

## Scaling

| Mode | Behaviour |
| --- | --- |
| Direct · Area | Fills the panel and blends colours in proportion to the area each source cell covers. |
| Direct · Nearest | Fills the panel with sharp edges. At fractional scale some rows and columns are wider than others. |
| Fullscreen · Smooth | Uses bilinear filtering. With gaps enabled, it uses the original pixels of recognised legacy faces. |
| Original · Inset | Leaves the four controls visible around a smaller, smoothed face at 82% size. [Touch only](SETUP.md#touch-only) temporarily hides them and expands this mode to fill the panel. |
| 2× centred | Shows a detected 180 px face at 360 px. On a 480 px watch the black border is 60 px on each side. |
| 3× cropped | Shows a detected 180 px face at 540 px. On a 480 px watch the outer 30 px on each side are clipped. |

PebbleOS normally expands older 180 × 180 round apps to 260 × 260. The watch checks both axes for the repeated rows and columns that PebbleOS generates in **Scaled (Nearest)** mode. When the pattern matches, the renderer samples the original 180 × 180 cells and scales them once. Smooth and Inset keep the expanded frame when the grid is off. The extreme rim can differ where the guest already clipped a cell.

Native apps, overlays, sparse scenes and other frames that fail the check keep all 260 × 260 samples. Integer modes fall back to full-panel area scaling for these frames. Changes to a face or an overlay can change the active scale. Use Direct · Area to keep the diameter constant. Tapping the bottom toggles the control layout temporarily. Wake restores the saved layout.

## Colour and grid lines

Raw preserves the guest colours. Sunlight uses the [Pebble SDK palette](https://developer.rebble.io/guides/app-resources/images/). Paper softens its contrast with warm whites and dark grey blacks. Mono uses four levels and a 4 × 4 dither pattern. These simulate reflective displays on an OLED panel.

In **Preview & edit appearance**, scroll to **Pixel grid** to change the lines between Pebble pixels. Update both the phone and watch for the full set of controls.

- **Line thickness** goes from 0% (off) to 50% of a Pebble pixel. Move the slider right for thicker lines. The editor also shows the thickness in watch pixels for the sample face.
- **Opacity** goes from 0% (transparent) to 100% (opaque). At 0%, the grid disappears but keeps its thickness and colour for later. Lines keep the same opacity where they cross.
- **Grid colour** lets you choose a swatch or type a six-digit hex colour such as `#1E2121`. Choose **Preview** to see it on the face. The colour filter changes the artwork independently of the grid.

Choose **Apply** to send the settings to the watch. Presets, face profiles and backups from previous versions keep their original appearance. For example, 94% pixel width becomes 6% grid line thickness with opaque Charcoal lines. **Restore display defaults** resets the draft, including scaling and colour.

The grid follows the original Pebble pixel boundaries, with half the line on each side. A 180 px face filling a 480 px panel has 2.67 watch pixels per Pebble pixel. At 6% thickness a line spans 0.16 watch pixels. On a native 260 px screen it spans 0.11 watch pixels. The renderer blends fractional lines according to how much of each display pixel they cover. For more visible lines, try 20% thickness with **4× zoom**.

At exactly 2×, the renderer aligns the artwork and grid to alternating display samples so adjacent lines stay distinct. For the original unfiltered fullscreen appearance, select **Fullscreen · Smooth**, **Raw** and **0% thickness**. Grid controls only affect the interactive display.

## Interactive performance

Open **Settings → Battery** on the phone. Under **Performance**, select **Battery saver**, **Balanced** or **Smooth**.

Smooth mode normally matches the 28 ms PebbleOS animation interval (about **36 fps**). During a vertical drag in a built-in app, it can show new menu frames every 16 ms until you lift your finger. Balanced and Battery saver retain their 34 ms and 100 ms intervals. Power saving and moderate or higher thermal status limit delivery to 10 fps. The emulator waits for a guest draw and continues to sleep between updates. The selected rate is a ceiling, so fewer frames are expected on static screens and short animations.

On Android 13 and later, hardware canvases use a runtime shader for pixel scaling, colour and grid lines. The same sampling tables drive the software fallback. The firmware service checks the shared pixel buffer directly for the legacy scaling pattern. It sends the result with the frame, avoiding a second full-frame bitmap read on the UI thread in the shader path. The display swaps two reusable bitmaps and presents the newest complete frame. The ambient clock and watch-face snapshots use their existing rendering paths.

## Checks on a watch

1. Compare small text and checkerboard details with Direct · Area and Fullscreen · Smooth on the same legacy face. Open the Pebble menu to check native graphics.
2. Try 0%, 6%, 20% and 50% thickness. Choose a custom colour and vary opacity from 0% to 100%. Save a profile, switch faces and wake the watch again. Confirm that the companion and watch show the saved style.
3. Check the bottom tap, edge buttons, upward swipe and touch input with the centred and cropped modes.
4. Check **Minimal clock**, **Dimmed face** and **Blank** while the screen is dim. Interactive filters leave all three ambient paths alone. The filter has no timer and reuses the rendered image until a frame, setting or layout changes.
5. Briefly hold the face to open the Pebble menu. With touch vibration enabled, check for one tick and confirm that lifting your finger leaves the menu open. Try small vertical drags, fast flicks and a reversal. The shorter drag threshold applies to recognised built-in screens. Third-party apps receive their original coordinates.
6. In the middle of the app list, flick up and start another drag while the list is still coasting. Check that the list follows the second drag before you lift your finger. Repeat in the opposite direction and in Pebble Settings. A tap during a glide should stop the list without opening a row.
