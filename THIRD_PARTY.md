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
