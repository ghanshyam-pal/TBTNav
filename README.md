# TBTNav — Turn-by-Turn Navigation & Media BLE Bridge for Ather Rizta

**TBTNav** is a lightweight, open-source Android companion app that streams real-time **Google Maps turn-by-turn directions**, **ETA & trip distance**, **roundabout exit hints**, and **active music titles** directly to the **Ather Rizta DeepView cluster** over Bluetooth Low Energy (BLE)—with zero cloud subscriptions or paid Maps API keys required.

---

## Features

* **Live Google Maps Turn-by-Turn Sync:** Intercepts ongoing Google Maps notifications (`com.google.android.apps.maps`) when your phone screen is locked or Maps is in the background, translating instructions into the Rizta's native 0–25 maneuver icon set.
* **Arrival-Based ETA & Flexible Distance Modes:**
  * **ETA Time (`eta_t`):** Computed directly from `Arrival Clock Time − Current Device Time` (supporting 12h/24h formats and midnight rollover).
  * **Distance (`eta_d`):** Switch between **Smart Remaining Distance** (extracted from Google Maps or dynamically estimated using live GPS riding speed) and **Live GPS Traveled Distance** (trip odometer).
* **Roundabout Exit & Street Banner Fallback:** Because the segmented LCD's `EXIT` digit isn't driven via standard TBT packets, enabling **Extra Nav Info in Music Section** displays roundabout exits (e.g., `EXIT 2 (120m) - Ring Rd`) and upcoming street names in the cluster's `t=2` Music banner, then automatically restores your playing song title.
* **Live Media Session Sync:** Reads active track titles and playback state from Spotify, YouTube Music, and other media players via `MediaSessionManager`.
* **Built-in BLE Lab & Handlebar RX Monitor:** Includes a dedicated testing tab with a raw JSON injector (auto-injecting `currentTime`), 1-tap `t=6` / `t=2` / `t=5` presets, a `0..25` maneuver icon stepper, and a live incoming scooter button payload monitor.
* **GitHub Releases Update Checker:** Automatically checks `releases/latest` on startup and notifies riders when a newer APK is published.

---

## Prerequisites & Setup

### 1. Find Your Scooter's 11-Character BLE Pairing Token
Each scooter advertises/accepts a unique 11-character pairing token under BLE Service Data UUID `0xFFA0`. Before using TBTNav, extract your own token once:
1. Enable **Bluetooth HCI snoop log** in Android **Developer options** and connect once with the official Ather app.
2. Pull the snoop log (`adb bugreport`) and open `btsnoop_hci.log` in **Wireshark**.
3. Filter by `btle.advertising_data` or `btatt` and copy the 11-character ASCII token associated with service `0xFFA0` (e.g., `AbC123xYz90`).

### 2. Install & Configure TBTNav
1. Download the latest APK from **Releases** (or build from source in Android Studio with **JDK 17**).
2. Open **TBTNav** → **Cockpit** tab:
   * Paste your **11-character Scooter BLE Token** and tap **Save** (saved permanently across restarts).
   * Tap **Grant Access** and enable **TBTNav Maps & Media Bridge** under Android *Notification access* settings *(on Android 13+, if sideloaded, open App Info → `⋮` → **Allow restricted settings** first)*.
   * Tap **Start GATT Server** and grant Bluetooth, Notification, Location, and Phone permissions.
3. Start navigation in **Google Maps** and **lock your phone screen** (or switch back to TBTNav)—Google Maps publishes its live TBT notification as soon as it leaves full-screen foreground.

### 3. How to find your Ather QR Token

   1. Make sure you have the official Ather app installed and your scooter is paired.

   2. Download a free BLE scanner app like nRF Connect for Mobile (available on Android and iOS).

   3. Open the official Ather app and make sure it connects to your scooter. (You may need to start navigation briefly to force the app to start broadcasting).

   4. Switch to the nRF Connect app and tap SCAN.

   5. Look for a device named "Ather..." or a device advertising the service UUID 0000ffa0-0000-1000-8000-00805f9b34fb.

   6. Expand the device details and look for "Service Data".

   7. You will see an 11-character string (like XXXXXXXXXX). Copy this string.

   8. Open our custom TBTNav app, paste this string into the "Pairing Token" box, and hit Save!


---

## Rizta DeepView Maneuver Icon (`i`) Reference

Verified against the Rizta DeepView segmented LCD (`t=6` payload on service `bd617e62-44ca-11ef-9454-0242ac120002`):

| `i` Value | Cluster Segment | Meaning |
| :--- | :--- | :--- |
| `0`, `1` | *(Blank)* | Session Init (`{"i":0,"state":1}`) / Stop (`{"i":0,"state":0}`) |
| `2` | `DESTINATION REACHED` | Arrived at destination |
| `3` | `REROUTE` | Recalculating route |
| `9` | `↑` | Continue straight |
| `10` | `←` | Turn left |
| `11` | `→` | Turn right |
| `12` | Roundabout Straight | Straight through roundabout |
| `13` | Roundabout Left | Left at roundabout |
| `14` | Roundabout Right | Right at roundabout |
| `15` / `16` | `↶` / `↷` | U-Turn left / U-Turn right (India LHT default) |
| `17` / `18` | `↖` / `↗` | Slight left / Slight right |
| `19` / `20` | `↙` / `↘` | Sharp left / Sharp right |
| `21` / `22` | `⑂↖` / `⑂↗` | Fork left / Fork right |
| `23` / `24` | `⑂↖` / `⑂↗` | Ramp / highway exit left or right |
| `25` | `⑃↑` | Merge |

> **Protocol Note:** Only send `"state": 1` in the initial `{"i":0,"state":1}` handshake packet. Omit `"state"` from subsequent maneuver packets (`{"i":10,"d":150,"eta_t":10,"eta_d":4800,"e":0}`) so the cluster renders directional arrows and turn distance instead of resetting to standby.

---

## Building from Source & Forking Notes

* **Requirements:** Android Studio Koala / Ladybug or newer, **JDK 17**, Android SDK 34 (`minSdk = 28`, `targetSdk = 34`).
* **Update Checker (`UpdateChecker.kt`):** Replace `YOUR_GITHUB_USERNAME` in `RELEASES_API` with your GitHub username so forks check their own releases.
* **Privacy & Telemetry (`TBTNavApp.kt`):** Uses privacy-first, cookieless event counts (`app_opened`, `app_session_ended`, `scooter_connected`, `scooter_disconnected`) via Aptabase (`eu.aptabase.com`) to measure active installs and session duration without collecting personal data, locations, or tokens. If forking, replace `APP_KEY` in `AptabaseTracker` with your own key or remove the `AptabaseTracker.track(...)` calls.

---

## Roadmap

* [ ] Map handlebar joystick RX events (`SVC_2` / `SVC_3`) to `DeviceController` for next/previous track, volume control, and call answer/reject.
* [ ] Native roundabout exit digit mapping once cluster firmware trigger is identified.
* [ ] Quick-scan QR code reader for importing the scooter BLE pairing token.

---

## Disclaimer

This is an independent, community-built open-source project and is not affiliated with, endorsed by, or supported by Ather Energy. Use responsibly and keep your eyes on the road.
