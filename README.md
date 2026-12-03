# Advance Phone Detector

Find a hidden phone through the camera view: a 3D pin floats over the exact spot (cabinet / drawer).
No UWB or ARCore needed. It uses **near-silent sound (17–20 kHz)**.

## How it works (v3)
1. **Pairing:** both phones enter the same secret code. It's hashed into a Google Nearby Connections service ID (Bluetooth/Wi-Fi, no server).
2. **Distance (two-way acoustic ranging):** the finder plays a train of chirps at 15.5–17.5 kHz, and the hidden phone plays chirps at 18–20 kHz with a different rhythm. Both phones record everything, including their own chirps, so delays and clock offsets cancel out: d = c/2 · (ΔA − ΔB). This is about **1 cm** accurate.
3. **Spin scan:** you hold the finder with both hands and turn one full circle. The phone moves on a circle of about 0.5 m, and the rotation sensor knows which way it points for each beep. A robust fit of the distances gives the hidden phone's 3D position, shown as an AR pin.
4. **LIVE + touch test:** touch the finder to each drawer. The smallest distance is the drawer the phone is in.

`sim/` holds the Python simulation used to validate the method (with echoes, noise, network delay, clock drift and body posture).

## Use
1. Install the APK on both phones (from **Actions → latest run → Artifacts**).
2. Hidden phone: enter the code → **HIDDEN**. Leave the app open and the volume up.
3. Finder phone: same code → **FINDER** → **SPIN SCAN**. Hold it with both hands in front of your chest and turn slowly one full circle (~15 s).
4. Walk toward the pin. From about 1 m away, spin again.
5. Tap **LIVE** and touch the phone to each drawer. The smallest number wins.

## Expected accuracy (simulation)
- Distance: about 1 cm
- Pin: about 30 cm from 3 m away, about 13 cm from 1 m away (depends on holding the phone centred)
- Drawer pick with LIVE touch test: a few cm
- A closed drawer weakens the sound. If beeps aren't heard, move closer or open the drawer slightly.
