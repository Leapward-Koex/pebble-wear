# Interactive display in Pebble Full

In the phone companion, choose a watch and open **Settings → Watch behavior → Display appearance**.
The watch saves each choice locally. The defaults are **Direct · Area**, **Paper** and **94% pixel width** (6% gap).
Changing one setting leaves the other settings, frame rate and [always-on mode](ALWAYS_ON_OPTIONS.md) intact.

## Preview and presets

Open **Preview & presets** to try different styles on a sample 180 px watch face at your watch's resolution. Choose **4× zoom** to inspect individual watch pixels. Tap the sample to compare with the saved style. Dragging the slider only updates the phone preview. Choose **Apply** to send the style to the watch. The phone shows pending changes immediately and sends each setting in order, keeping your latest edit for a repeated setting. Tap the status at the top to retry or discard unsent changes after a connection failure.

Named presets are stored on the phone. To use one, select it, preview it and apply. Renaming or deleting a preset leaves the watch unchanged.

Under **Apply to**, choose **Watch default** or the last face seen on the watch. To add another face, open it on the watch and tap **Refresh** in Watch behavior. Existing profiles are also listed for editing or removal. The watch keeps up to 64 profiles. PebbleOS reports the face name in its existing launch check. Faces with the same name share a profile. Other apps, menus and unidentified faces use the default. Ambient display settings are independent.

## Scaling

| Mode | Behaviour |
| --- | --- |
| Direct · Area | Fills the panel and blends colours in proportion to the area each source cell covers. |
| Direct · Nearest | Fills the panel with sharp edges. At fractional scale some rows and columns are wider than others. |
| Fullscreen · Smooth | Uses bilinear filtering. With gaps enabled, it uses the original pixels of recognised legacy faces. |
| Original · 82% with controls | Leaves the four controls visible around a smaller, smoothed face. [Touch only](SETUP.md#touch-only) temporarily hides them and expands this mode to fill the panel. |
| 2× centred | Shows a detected 180 px face at 360 px. On a 480 px watch the black border is 60 px on each side. |
| 3× cropped | Shows a detected 180 px face at 540 px. On a 480 px watch the outer 30 px on each side are clipped. |

PebbleOS normally expands older 180 × 180 round apps to 260 × 260. The watch checks both axes for the repeated rows and columns that PebbleOS generates in **Scaled (Nearest)** mode. When the pattern matches, the renderer samples the original 180 × 180 cells and scales them once. Smooth and Inset keep the expanded frame at 100% pixel width. The extreme rim can differ where the guest already clipped a cell.

Native apps, overlays, sparse scenes and other frames that fail the check keep all 260 × 260 samples. Integer modes fall back to full-panel area scaling for these frames. Changes to a face or an overlay can change the active scale. Use Direct · Area to keep the diameter constant. Tapping the bottom toggles the control layout temporarily. Wake restores the saved layout.

## Colour and pixel width

Raw preserves the guest colours. Sunlight uses the [Pebble SDK palette](https://developer.rebble.io/guides/app-resources/images/). Paper softens its contrast with warm whites and dark grey blacks. Mono uses four levels and a 4 × 4 dither pattern. These simulate reflective displays on an OLED panel.

**Pixel width** sets how much of each Pebble pixel stays coloured along both axes. Move it left for more space and right for less. At 100% there is no grid. Build 31 supports 50–100% width. Existing presets, backups and face profiles retain their gap percentages. A saved 6% gap displays as 94% width. Older watches support 80–100% width and keep the original grid until updated.

The renderer divides the actual drawing diameter by the source resolution, then takes half the gap from each side of a pixel. A 180 px face filling a 480 px panel has 2.67 watch pixels per Pebble pixel. At 94% width, the coloured part spans about 2.51 watch pixels and the gap spans 0.16. On a 432 px panel the same setting gives a 0.14 px gap. Smaller gaps blend in proportion to how much of each display pixel they cover. The phone shows the dimensions for the sample face. Native 260 px screens have smaller gaps at the same percentage.

At exactly 2×, the renderer aligns the artwork and gaps to alternating display samples so adjacent gaps stay distinct. At fractional scales, the grid follows the source cells even where a boundary crosses a display pixel. For the previous unfiltered fullscreen appearance, select **Fullscreen · Smooth**, **Raw** and **100% width**.

## Interactive performance

Build 23 targets up to **36 fps** in Smooth mode, matching the existing 28 ms PebbleOS animation interval. Balanced and Battery saver retain their 34 ms and 100 ms intervals. Power saving and moderate or higher thermal status limit delivery to 10 fps. The emulator waits for a guest draw and continues to sleep between updates. The selected rate is a ceiling, so fewer frames are expected on static screens and short animations.

On Android 13 and later, hardware canvases use a runtime shader for pixel scaling, colour and gaps. The same sampling tables drive the software fallback. The firmware service checks the shared pixel buffer directly for the legacy scaling pattern. It sends the result with the frame, avoiding a second full-frame bitmap read on the UI thread in the shader path. The display swaps two reusable bitmaps and presents the newest complete frame. The ambient clock and watch-face snapshots use their existing rendering paths.

## Checks on a watch

1. Compare small text and checkerboard details with Direct · Area and Fullscreen · Smooth on the same legacy face. Open the Pebble menu to check native graphics.
2. Test 100%, 94%, 80% and 50% pixel width and change only the colour. Switch faces, put the watch to sleep and wake it again. Confirm the saved values in the companion.
3. Check the bottom tap, edge buttons, upward swipe and touch input with the centred and cropped modes.
4. Check Minimal, Pebble and Off while the screen is dim. Interactive filters leave all three ambient paths alone. The filter has no timer and reuses the rendered image until a frame, setting or layout changes.
5. Briefly hold the face to open the Pebble menu. With touch vibration enabled, check for one tick and confirm that lifting your finger leaves the menu open. Try small vertical drags, fast flicks and a reversal. The shorter drag threshold applies to recognised built-in screens. Third-party apps receive their original coordinates.
