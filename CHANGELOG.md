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
