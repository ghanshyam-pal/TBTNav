# TBTNav — Rizta DeepView BLE Companion

## Features Included
1. **Live Google Maps Turn-by-Turn (`NavMediaListenerService` + `GoogleMapsParser`):**
   - Automatically parses ongoing Google Maps notifications (`com.google.android.apps.maps`) into your verified Rizta `0..25` maneuver icon enum (`i`), turn distance (`d`), and trip ETA (`eta_t`, `eta_d`).
   - Properly separates session lifecycle (`{"i":0,"state":1}`) from maneuver frames (omits `"state"` so arrows & distance render reliably).
2. **Roundabout Exit & Extra Nav Info in Music Banner (Toggleable):**
   - Controlled via the **"Extra Nav Info in Music Section"** switch in the Cockpit tab.
   - Displays `"EXIT 2 (120m) - Ring Road"` (and close-range street hints) inside the `t=2` Music text banner on the cluster whenever approaching a roundabout, then automatically restores the playing song title once past the turn.
3. **Live Media Player Sync (`MediaSessionManager`) + Future Remote Hooks (`DeviceController`):**
   - Streams current playing track & playback state from Spotify, YouTube Music, etc.
   - Includes `DeviceController` hooks for Next/Prev song, Play/Pause, Volume Up/Down, and Call Answer/End (`TelecomManager`), plus a live **"Last Scooter Button RX"** monitor on the Cockpit screen so you can inspect exact handlebar button payloads.
4. **Two-Tab Dark Automotive UI (`Cockpit` + `BLE Lab`):**
   - **Cockpit Tab:** Connection badge, 1-tap Notification Listener setup, feature switches, live Google Maps telemetry preview, and media/cluster banner preview.
   - **BLE Lab Tab:** Preserves your full custom JSON injector (with automatic `currentTime`), `i` icon stepper (with `"state":1` bug fixed!), 1-tap Roundabout + Music Banner simulator, and copy-paste presets.
