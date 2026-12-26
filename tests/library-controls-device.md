# Library controls device smoke test
- In Settings → Library, tap Audio permission if already granted: verify the
  dialog confirms access, then close. With permission revoked, verify the
  Android prompt appears and granted access permits scanning.
- Tap Rescan music library. On a large library or SD card, confirm the progress
  shows tracks checked on each storage location and the notification updates.
  Hide the dialog, switch apps, and use the notification to reopen progress.
- Stop mid-scan and verify the previous library remains. Rescan to completion
  and compare the count in the result dialog and library. Verify ReplayGain
  scanning is separate, and automatic refresh on opening the app stays quiet.
- Turn notifications off and verify the rescan dialog still shows progress.
- Under Category order, move Playlists before Tracks. Save, open the library,
  then relaunch the app. Ensure order persisted. Check Cancel and Reset, and
  that all seven tabs remain present and the tracks still sort independently.
