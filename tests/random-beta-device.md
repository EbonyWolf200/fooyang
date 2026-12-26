# Random playback smoke test on Android
- Update v0.1.14-alpha in place. Check the package remains installed, ReplayGain settings stay put, and the default Shuffle control still works.
- Open Settings → Playback and enable Use Random instead of Shuffle. Check library, Queue, and Now Playing for Random labels.
- Start Random all with a queue of several tracks. Tap Next and tap Previous after more than 3 seconds. Each draws from the pool and may return to a track played earlier. A hold still seeks.
- While Random is enabled, check the queue displays a pool without a fabricated play order. Add and remove a track and wait for auto-advance. Try Repeat one and verify it only affects automatic playback.
- Turn Random off on Now Playing to play in order, or disable the settings switch to restore Shuffle. Verify relaunch preserves the preferences.
