# Selected music folders: device smoke test
- Update in place and verify the library, existing queue, and ReplayGain settings
  remain unchanged by default. Settings → Library → Music folders should show
  All indexed music.
- Add a folder from internal storage, then a separate folder from the SD card.
  Verify exact folder matches and nested folders appear, but same-prefix siblings
  and unselected storage do not. Both storage filters should still work.
- Toggle Only use selected folders off and verify all indexed music and imported
  files return. Turn it on and verify the saved selections are restored.
- Remove the last selected folder while restricted. The library should be empty,
  not silently expand to all storage. No files, playlists, or gain data are removed.
- Start a manual rescan and verify it respects the selection. Changing the scope
  during that scan must not publish a stale library.
- Relaunch and check persistence. Canceling the system picker should leave
  existing folder selections and the library intact.
