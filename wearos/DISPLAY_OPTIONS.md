# Interactive display in Pebble Full

In the phone companion, choose a watch and open **Settings → Watch behavior → Display appearance**.
The watch saves each choice locally. The defaults are **Direct · Area**, **Paper** and **6%**.
Changing one setting leaves the other settings, frame rate and [always-on mode](ALWAYS_ON_OPTIONS.md) intact.

## Preview and presets

Open **Preview & presets** to try different styles on a sample 180 px watch face. Tap the sample to compare with the saved style. Dragging the slider only updates the phone preview. Choose **Apply** to send all three values together on build 27. The phone shows pending changes immediately and sends each setting in order, keeping your latest edit for a repeated setting. Tap the status at the top to retry or discard unsent changes after a connection failure.

Named presets are stored on the phone. To use one, select it, preview it and apply. Renaming or deleting a preset leaves the watch unchanged.

Under **Apply to**, choose **Watch default** or the last face seen on the watch. To add another face, open it on the watch and tap **Refresh** in Watch behavior. Existing profiles are also listed for editing or removal. The watch keeps up to 64 profiles. PebbleOS reports the face name in its existing launch check. Faces with the same name share a profile. Other apps, menus and unidentified faces use the default. Ambient display settings are independent.

## Scaling

| Mode | Behaviour |
| --- | --- |
| Direct · Area | Fills the panel and blends colours in proportion to the area each source cell covers. |
| Direct · Nearest | Fills the panel with sharp edges. At fractional scale some rows and columns are wider than others. |
| Fullscreen · Smooth | Scales the original 260 × 260 guest frame with bilinear filtering. |
| Original · 82% with controls | Leaves the four controls visible around a smaller, smoothed face. [Touch only](SETUP.md#touch-only) temporarily hides them and expands this mode to fill the panel. |
| 2× centred | Shows a detected 180 px face at 360 px. On a 480 px watch the black border is 60 px on each side. |
| 3× cropped | Shows a detected 180 px face at 540 px. On a 480 px watch the outer 30 px on each side are clipped. |

PebbleOS normally expands older 180 × 180 round apps to 260 × 260. Direct and integer modes check both axes for the repeated rows and columns that PebbleOS generates in **Scaled (Nearest)** mode. When the pattern matches, the renderer samples the original 180 × 180 cells and scales them once. The extreme rim can differ where the guest already clipped a cell.

Native apps, overlays, sparse scenes and other frames that fail the check keep all 260 × 260 samples. Integer modes fall back to full-panel area scaling for these frames. Changes to a face or an overlay can change the active scale. Use Direct · Area to keep the diameter constant. Tapping the bottom toggles the control layout temporarily. Wake restores the saved layout.

## Colour and spacing

Raw preserves the guest colours. Sunlight uses the [Pebble SDK palette](https://developer.rebble.io/guides/app-resources/images/). Paper softens its contrast with warm whites and dark grey blacks. Mono uses four levels and a 4 × 4 dither pattern. These simulate reflective displays on an OLED panel.

The pixel spacing slider reserves 0–20% of each source cell along its right and bottom edges for the grid. A gap narrower than a display pixel is drawn by blending the covered fraction. For the previous fullscreen appearance, select **Fullscreen · Smooth**, **Raw** and **0%**.

## Interactive performance

Build 23 targets up to **36 fps** in Smooth mode, matching the existing 28 ms PebbleOS animation interval. Balanced and Battery saver retain their 34 ms and 100 ms intervals. Power saving and moderate or higher thermal status limit delivery to 10 fps. The emulator waits for a guest draw and continues to sleep between updates. The selected rate is a ceiling, so fewer frames are expected on static screens and short animations.

On Android 13 and later, hardware canvases use a runtime shader for pixel scaling, colour and gaps. The same sampling tables drive the software fallback. The firmware service checks the shared pixel buffer directly for the legacy scaling pattern. It sends the result with the frame, avoiding a second full-frame bitmap read on the UI thread in the shader path. The display swaps two reusable bitmaps and presents the newest complete frame. The ambient clock and watch-face snapshots use their existing rendering paths.

## Checks on a watch

1. Compare small text and checkerboard details with Direct · Area and Fullscreen · Smooth on the same legacy face. Open the Pebble menu to check native graphics.
2. Test 0%, 6% and 20% spacing and change only the colour. Switch faces, put the watch to sleep and wake it again. Confirm the saved values in the companion.
3. Check the bottom tap, edge buttons, upward swipe and touch input with the centred and cropped modes.
4. Check Minimal, Pebble and Off while the screen is dim. Interactive filters leave all three ambient paths alone. The filter has no timer and reuses the rendered image until a frame, setting or layout changes.
5. Hold the face to open the Pebble menu. Try small vertical drags, fast flicks and a reversal. The shorter drag threshold applies to recognised built-in screens. Third-party apps receive their original coordinates.
