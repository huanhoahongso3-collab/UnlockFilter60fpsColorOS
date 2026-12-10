# UnlockFilter60fpsColorOS

Lightweight LSPosed module to unlock video filters at **1080p 60fps** and **4K 60fps** in ColorOS / Oplus Camera (`com.oplus.camera`).

## How It Works
Hooks `com.oplus.ocs.camera.configure.ProtobufFeatureConfig$FeatureTable.parseFrom` and patches `video_mode`:
- Clears `conflictMap` and sets `groupConflict = false` on `com.oplus.camera.feature.filter` (`feature_filter_index`) with range `[0~100]` and default `0`.
- Strips reverse `feature_filter_index` conflict entries from `pref_video_fps_key` and `pref_video_size_key` so switching to 60fps/4K does not reset the active filter.

## Usage
1. Install the APK and enable **UnlockFilter60fpsColorOS** in LSPosed.
2. Ensure scope includes **Camera (`com.oplus.camera`)**.
3. Force-stop and reopen the Camera app.

### Notes
- When switching filters at 1080p 60fps / 4K 60fps, tap another focal length once to trigger a zoom operation if the filter preview does not refresh immediately.
- Filters are not supported when **Super Steady** or **Dolby/HDR** video is enabled.
