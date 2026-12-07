## v2.1-ZC33S (`versionCode = 14`)
* **Car Setup Management & JSON Backup:**
  * Removed `(XX km)` suffix from the Car Setup selector dropdown so only clean setup names are displayed.
  * Added **Delete** button with confirmation dialog to remove unwanted Car Setup presets.
  * Added **Backup** button in Car Setup to export/import profiles via JSON (`Download/DriversBusyBox_CarSetup_Backup.json` or external USB drive) with Replace or Merge restore modes.
* **Larger Engine Runtime & Clock Typography:**
  * Increased Engine Runtime digits in the sidebar card from `18sp` to **`22sp`** and the live digital clock (`hh:mm a`) from `13sp` to **`16sp`**, with `maxLines="1"` auto-size protection so neither value ever wraps.
* **Speedometer Default on Cold Start / Reboot:**
  * App now opens directly on the **Speedometer** tab on fresh launch, after a device reboot, or after process kill, while remembering the last opened tab in RAM during normal session use / ACC sleep.
* **Any-Tab Steering Wheel Rally Trigger (`SWC PREV/NEXT`):**
  * Steering wheel **Next Track** and **Previous Track** now trigger the Rally Timer from **any tab** whenever the app is open in the foreground—automatically switching to **Rally Timer** and starting the clock (and immediately dropping Marker #1 if **Previous Track** is pressed while idle at `00:00.0`).
* **Rally Timer Voice Announcements (`VOICE: ON / OFF`):**
  * Added an offline Android `TextToSpeech` voice announcer using navigation-guidance audio routing (`USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`) so cues speak cleanly over head unit audio.
  * Announces **"Timer start"**, **"Timer pause"**, **"Marked"**, and whole-minute milestones (**"1 minute"**, **"2 minutes"**, **"3 minutes"**, etc.) as the stage clock runs.
  * Added a **`VOICE: ON / OFF`** toggle pill right next to the live GPS speed badge in the **Rally Timer** header (saved in `SharedPreferences`).

# Changelog — Driver's BusyBox (ZC33S / Eonon QCM6125 HCTGQ_HCT)

## v2.0-ZC33S (`versionCode = 13`)
* **Full Database JSON Backup & Restore:**
  * Added an amber **Backup** button in the **Service History** top bar.
  * **Export to Downloads:** Saves all Service Records (Active + Service Log) and 4-Corner Car Setups directly to `Download/DriversBusyBox_Backup.json` via Android 13 `MediaStore.Downloads`.
  * **Export to USB / Folder:** Opens Android's folder picker (`CreateDocument`) to save `DriversBusyBox_Backup.json` directly to an external USB flash drive or custom folder.
  * **Import / Restore JSON:** Restores from any `.json` backup file with **Replace Existing** or **Merge (Keep Current)** options.
* **Rally Timer Marker Export (CSV & JSON):**
  * Added **Export to Downloads** (`RallyMarkers_<timestamp>.csv` and `.json`) and **Save As (USB / Folder)** inside the **Markers (N)** dialog, exporting marker number, elapsed count-up time, remaining/overtime count-down time, GPS coordinates, and GPS speed (`km/h`).

## v1.9-ZC33S (`versionCode = 12`) *(Included in v2.0)*
* **SWC Label Updated to `SWC PREV/NEXT: ON`:**
  * Renamed the Rally Timer top-right toggle pill and binding dialog copy from `SWC VOL+/−` to **`SWC PREV/NEXT: ON`** to accurately match the working steering wheel **Track Next** (Start / Pause) and **Track Previous** (Marker) buttons on Eonon `HCTGQ_HCT` units.
* **Enlarged Clock in Engine Runtime Card:**
  * Increased the live clock (`hh:mm a`) font size in the **Engine Runtime** sidebar card from `9.5sp` to `13sp` (highlighted in amber) with extra padding and `18sp` runtime digits.
* **Volt Meter Card Commented Out:**
  * Commented out the `cardVoltMeter` UI layout and polling/broadcast calls in `activity_main.xml` and `MainActivity.kt` while keeping `HctHardwareProbe.kt` and voltage parsing logic preserved in comments for future OBD2 / telemetry integration.

## v1.8-ZC33S (`versionCode = 11`)
* Added multi-layer Steering Wheel Control capture (`MediaSessionCompat`, `SwcAccessibilityService`, and `com.microntek.irkeyDown` receiver) plus long-press SWC auto-learn.
* Added `HctHardwareProbe` reflection & system scanner.

## v1.7-ZC33S (`versionCode = 10`)
* Added **Engine Runtime** (`SystemClock.elapsedRealtime()`) + live clock sidebar card.
* Added live GPS speed pill (`km/h`) in the **Rally Timer** header and updated default stage countdown target to **`10:00`**.
* Cleaned up the `240` mark on the **Speedometer** scale by removing `" km/h"` clipping.
