# A1 Print

Android app that slices a raw STL on the phone and sends it straight to a
Bambu Lab A1 over your local Wi-Fi, no cloud and no PC.

Fixed profile: A1, 0.4 mm nozzle, textured PEI plate, generic PLA
(0.2 mm layers, 2 walls, 15% gyroid, 220 °C nozzle, 65 °C bed).
Options in the app: automatic supports, brim, AMS lite slot 1.

Slicing engine: Kiri:Moto by Stewart Allen (MIT licence), built from
github.com/GridSpace/grid-apps by `kiri/prepare-kiri.sh` during the build.

## Printer setup (once)

On the A1 screen: Settings → turn on **LAN Only** mode and **Developer mode**.
Note the **access code**, the **IP address** and the **serial number** and
type them into the app (they're saved).

## Building

Push this folder to a GitHub repo. The "Build A1 Print APK" action builds the
slicer, slices a test cube in headless Chrome, then builds the APK. Download
`A1Print-apk` from the finished run's Artifacts.

## Using

Open the app, tap **Choose STL file** (or Share / Open with an STL from
another app), then **Slice & Print**. Keep the app open while it slices.
**Slice only & save .3mf** saves the print file instead of sending it.
