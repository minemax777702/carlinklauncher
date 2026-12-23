# CarbitLink transport source

The launcher uses the GPL-3.0 transport and video protocol implementation from
[minemax777702/AA-Bridge](https://github.com/minemax777702/AA-Bridge/tree/b997c59387114176b77b2ddad307a105b62be69a)
(commit b997c59387114176b77b2ddad307a105b62be69a), including upstream work from
[alimorgaan/AA-Bridge](https://github.com/alimorgaan/AA-Bridge) and
[JObersi10/CarAALink](https://github.com/JObersi10/CarAALink).

Adapted components: ADB over USB accessory, PXC, mirror control/data, AVC
encoder, and touch contact tracking. The transport is scoped to the launcher's
own private display. No Android Auto server, screen recording, or system input
injection is included. See LICENSE.

## Real head unit

Connect a Carbit/CarbitDriverOversea USB accessory using a data cable, choose
CarLink in Android's USB chooser, and grant USB access. Tap the CarLink title
on the phone dashboard to retry manually. A connected-device foreground
service manages the accessory, H.264 frames and reconnects. Disconnect via the
service notification or unplug the cable.

The Windows emulator remains independent. QDriveLink (Neusoft) is a separate
protocol and is not advertised by this application. Audio is handled by the
phone's normal Bluetooth audio routing, not USB PCM. Maps and dialer open on the
phone; the launcher does not stream other apps or the whole phone screen.

Diagnostics: `adb logcat -s CarLinkUSB AdbTransport CarLink`.

## Wi-Fi Direct
WirelessLink, NearbyDevices, CarHello and SocketTransport are adapted from the
same AA-Bridge revision. Select the car in CarLink's Wi-Fi screen. The selected
peer is remembered and reconnected by address. TCP listeners bind to the local
P2P address and accept connections only from the selected car's resolved IP.
The hello uses TCP 10930, mirror/control use 10920–10922. Bluetooth remains
the phone's normal media/call transport. No Android Auto or QDriveLink.

## Navigation and media

CarLink Navigator renders locally imported OpenStreetMap extracts using
[MapLibre Native](https://github.com/maplibre/maplibre-native) (BSD-2-Clause).
The map data is © OpenStreetMap contributors, licensed under the ODbL:
https://www.openstreetmap.org/copyright. The source extract is not included in
the APK. The internal routing engine uses Rust and the JNI crate
(MIT/Apache-2.0). 2GIS remains an optional external navigation provider.
Yandex Music is retained through existing media-session and media-browser APIs.

See navigator/README.md for building and importing an offline package.
