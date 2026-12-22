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

The dashboard can host real installed Yandex Android AppWidgets after Android
grants binding, and reads Yandex Music's media session after notification access
is granted. If no map widget exists, the Maps button opens the installed app on
the phone. Interactive embedded map rendering would require a MapKit API key
and appropriate SDK integration. No synthetic map or music metadata is shown.

## Widget display
The dashboard tabs expand the actual map or music panel within CarLink rather
than opening an external activity. On first launch with available, unbound
Yandex providers, Android is asked to bind the largest available widgets.
The user may choose other sizes in the widget screen. CarLink does not bypass
the required widget consent dialog. Provider-defined clicks may still perform
the provider's own actions. Interactive turn-by-turn map drawing is not
implemented without MapKit. A separate navigation summary uses only notifications
with the Android navigation category from Yandex Maps or Navigator, after
notification access is granted; no notification history is stored.

## Media and widget configuration
The media card is now rendered by CarLink using the actual Yandex MediaSession.
An optional Android MediaBrowser connection uses the application's exported
service without impersonating a trusted Android Auto host. If that service
rejects the caller, the user-granted notification listener can still supply an
active session. Home-screen music widgets are no longer used for the cockpit.
The map widget picker exposes available providers, separates bind denial from
configuration cancellation, and offers an explicit alternative configuration
launch for the same Android user. The host never silently accepts a canceled
configuration. Diagnostic tag: CarLinkWidget.
