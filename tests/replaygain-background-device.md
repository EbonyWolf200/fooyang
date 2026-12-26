# ReplayGain background scan Android smoke test
- Install v0.1.13-alpha over v0.1.12; verify existing library, playlists and gain remain.
- On a library with unmeasured local stereo tracks, start Settings → ReplayGain → Scan… → Music library. Hide the window. Start playback and verify navigation still works.
- Press Home, lock for a minute, unlock and verify progress moved; reopen Scan… and verify it reports the same job.
- Try Stop from the notification and in the app on separate runs. Progress stops and notification clears. Verify tapping Back or Hide alone does not stop it.
- Restart the scan and verify already completed songs are counted as existing. A completed scan offers Use Track gain. Playback should reflect completed measurements in Track mode.
- With notification permission off, confirm the scan still runs and can be stopped in the app. Test on Android 15 and Android 14 or lower to exercise both service types.
