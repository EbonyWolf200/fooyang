# Folder storage dropdown device smoke test
- Open Folders; Both should show indexed folders from internal and SD/USB
  storage, plus an Imported files group when file-picker imports exist.
- Choose Internal or External. Verify only the corresponding folders appear
  and folder titles omit the storage prefix. In Both, find any duplicate
  folder paths and verify the separate rows have the correct storage subtitle.
- Open a folder, search, and start playback. The list and resulting queue should
  contain only songs from the chosen source. Other library tabs are unaffected.
- Change the source while inside a folder, then relaunch. The filter should
  persist, with no stale folder selection. With the SD card unmounted,
  External should show a normal empty state rather than internal folders.
