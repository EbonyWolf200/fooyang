# Queue artwork device smoke test
- Open a Random queue containing tracks with embedded art, custom art, album-only art,
  and no artwork. Verify art or a fallback glyph appears, and only the current row
  gets a play marker when Random is on. Start playback from a row and verify it moves.
- Scroll up and down quickly and switch out of the queue. Images must follow the
  correct rows, not show artwork left over from a recycled row.
- Disable Random, turn on Shuffle and open Queue again. Verify cover art and order
  badges appear together without changing the queue order. No-art tracks still have
  their fallback marker, and an empty queue has no art.

- In the library, verify the mini-player uses the track's cover in place of the
  music note. Skip rapidly between tracks with and without art; no old cover
  should show on a new track. Tap the tile to open full Now Playing.

- On Android 12 or newer, choose Material You in Theme. Verify wallpaper colors in
  both Android light/dark modes, artwork, dialogs, and readable status/navigation
  icons. Reopen after a wallpaper palette change, then switch back to AMOLED.
  Android 10 and 11 should still offer the three original themes.
