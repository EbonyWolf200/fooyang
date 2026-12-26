# Android device smoke test (v0.1.14)
- Update v0.1.13 in place; playback, settings, and existing sample scan results remain.
- In ReplayGain choose Track, confirm Allow volume boost is on, and leave clipping protection enabled.
  Play a quiet test track with tagged positive gain and known headroom. Compare the Now Playing
  gain indicator and the output level with Allow volume boost switched off and back on.
  If the output cannot load the Android boost effect, expect unity and “boost unavailable”.
- Queue quiet/strong tracks with different gain in both orders. Confirm the preloaded track does not
  change the currently playing song's level, and verify the transition, EQ, and forward/reverse seek.
- Turn Scan true peaks on, start a fresh library scan and hide it. Verify notification/Stop behavior.
  Existing embedded gain should be retained, and previously scanned sample-peak tracks should be
  rescanned for true peaks. Switch back and verify sample measurements were not cleared.
