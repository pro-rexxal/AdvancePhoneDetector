# Advance Phone Detector

Find a hidden phone through the camera view: a 3D pin floats over the exact spot (cabinet / drawer).
No UWB or ARCore needed. It uses **near-silent sound (17–20 kHz)**.

## How it works
1. **Pairing:** both phones enter the same secret code. It's hashed into a Google Nearby Connections service ID (Bluetooth/Wi-Fi, no server).
2. **Distance (BeepBeep two-way ranging):** the finder chirps up, the hidden phone chirps down. Each phone records both chirps, including its own, so latency and clock differences cancel out. distance = c/2 · (ΔA − ΔB).
3. **Direction:** the finder's top and bottom mics hear the hidden phone's chirp at slightly different times. That puts the target on a cone around the phone's axis. Scans from different poses (portrait, landscape, turned) intersect into one 3D direction.
4. **AR pin:** the rotation sensor projects that direction onto the camera preview.

## Use
1. Install the APK on both phones (download it from **Actions → latest run → Artifacts**).
2. Hidden phone: enter the code → **HIDDEN**. Leave the app open and the volume up.
3. Finder phone: same code → **FINDER**. Stand still:
   - Scan 1: phone upright (portrait)
   - Scan 2: phone sideways (landscape)
   - Scan 3: sideways, turned about 45°
4. Follow the pin. If it's mirrored, tick **Swap mics** and reset.

## Limits
- Best within about 5 m in a quiet room. Metal or thick wood weakens the signal.
- Rescan after you walk (there's no ARCore position tracking).
- Mic spacing is set for the Realme P4x (`MIC_SPACING_M` in `FinderActivity.kt`).
