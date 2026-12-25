# eDEX Link

eDEX Link connects your phone to a laptop running eDEX, so the two work together. You find it at
Settings > Integrations > eDEX Link.

Once paired, you can:

- see your phone's notifications on the laptop, and reply to or dismiss them from either side
- see incoming calls on the laptop
- ring your phone from the laptop, or ring the laptop from your phone
- send files both ways
- share the clipboard
- see the phone's battery and network in eDEX
- control the phone's music from the laptop, and the laptop's music from the phone
- read and send texts from the laptop (GitHub build only, see [below](#github-build-and-google-play-build))

Nothing is sent until you pair, and only the features you switch on are used.

## Pair your phone with the laptop

You need the laptop and the phone close by. Being on the same Wi-Fi helps, but it isn't required.

1. On the laptop, open eDEX and go to **PHONE** > **Pair**. eDEX shows a QR code.
2. On the phone, open Settings > Integrations > eDEX Link.
3. Tap **Scan pairing code** and point the camera at the QR code. The camera is only used for this
   scan, and nothing is uploaded.
4. The phone looks for the laptop on Wi-Fi, then Tailscale, then the relay. This takes a few seconds.
5. Both screens now show the same 6-digit number. Check that they match, then confirm on the laptop.
6. The phone says it is paired. eDEX Link now starts on its own and stays connected.

If the camera can't read the code, copy the `edexlink://` pairing link from eDEX instead. On the
phone, tap **Enter pairing link** and paste it.

A pairing code works once and runs out after 10 minutes. If it has run out, start again on the
laptop to get a new one.

### After pairing

Two optional steps make the connection work better:

- **Associate laptop (Bluetooth)**: lets Android wake eDEX Link when the laptop comes into range.
  Android shows its own dialog where you pick the laptop.
- **Pair over Bluetooth**: lets eDEX Link use Bluetooth when there is no Wi-Fi. See
  [Pair over Bluetooth](#pair-over-bluetooth).

## Permissions

eDEX Link only asks for a permission when you turn on the feature that needs it. Before each
Android prompt, it tells you why. If you skip one, the feature shows **Needs: …** and a
**Grant for …** button so you can come back to it later.

| Feature | What it asks for | Why |
|---|---|---|
| Connection | Nearby devices (Bluetooth) | To find and connect to the laptop over Bluetooth. It is never used to work out where you are. |
| Connection | Nearby Wi-Fi devices (Android 13 and newer) | To set up a direct Wi-Fi link with the laptop for big files. It is never used to work out where you are. |
| Connection | Notifications (Android 13 and newer) | For the small, silent notification that shows the connection is on. |
| Connection | Local network (Android 17 and newer) | To reach the laptop on your home Wi-Fi. Without it, the phone can't see the laptop at home and uses Tailscale or the relay instead. |
| Connection | Unrestricted battery use | So Android doesn't stop the connection when the phone is idle. |
| Notifications on the laptop | Notification access | To read your notifications and send them to the laptop, and to reply or dismiss. |
| Call alerts | Phone (call state) | To know when the phone is ringing. The caller's name comes from the phone app's notification. |
| Find my phone | Do Not Disturb access | So the phone can ring at full volume even when Do Not Disturb is on. |
| Media control | Notification access | To see what is playing and control it. |
| Texts (GitHub build only) | SMS | To read and send texts from the phone's own message store. |
| Pairing | Camera | To scan the QR code once. |

Files, clipboard, and battery and status don't need any extra permission. Received files are saved
without storage access.

## GitHub build and Google Play build

eDEX Launcher comes in two builds. eDEX Link works in both, with one difference:

| | GitHub build | Google Play build |
|---|---|---|
| Notifications, calls, find my phone, files, clipboard, battery, media, widget | Yes | Yes |
| Texts from the phone's SMS store | Yes, if you turn it on | No |

Google Play doesn't allow this kind of app to read SMS, so the Play build leaves that feature out.
On the laptop, eDEX can still show your texts through its own Google Messages pairing, which works
with either build.

In the GitHub build, the texts feature is off until you turn on **Texts from the phone's SMS
database**. It is meant as a fallback for when you don't use Google Messages pairing on the laptop.

## How the phone reaches the laptop

eDEX Link can connect in several ways and picks the best one by itself. You don't have to choose.

- **Local Wi-Fi**: when both are on the same network. This is the fastest. Bluetooth stays ready in
  the background as a backup.
- **Bluetooth**: when the laptop is nearby but there is no shared Wi-Fi.
- **Wi-Fi Direct or hotspot**: only for big files, set up when needed and closed again afterwards.
- **Tailscale**: when you are away from home and use Tailscale on both devices.
- **Relay**: when nothing else works, for example on mobile data. It goes through an internet
  server that only passes the encrypted data along.

When you move around, for example leaving home, eDEX Link switches to the next working link without
losing messages. The settings page and the notification show which link is in use, such as
"connected via Wi-Fi".

Under **Advanced: transports** you can switch a link type off. All of them are on by default. Turning
one off closes that link straight away.

## Pair over Bluetooth

Bluetooth lets eDEX Link keep working when the phone and laptop aren't on the same Wi-Fi. This needs
a normal Android Bluetooth pairing as well.

1. Connect once over Wi-Fi, Tailscale or the relay, so the laptop can send its Bluetooth address.
2. Make sure Bluetooth is on and the laptop is nearby.
3. In eDEX Link settings, tap **Pair over Bluetooth**.
4. Android shows a 6-digit code. The laptop shows a code too, in an eDEX notification or in its
   Bluetooth settings.
5. Check that the codes match, then confirm on both.

Keep the eDEX Link settings screen open until both sides are done. When it has worked, the entry
says **Paired over Bluetooth**.

If it says **Allow Nearby devices first**, tap **Grant for Connection** and allow it.

## Share files and the clipboard

**Send a file to the laptop**: in any app, use Share and pick **eDEX Link → laptop**. You can share
several files at once. A notification shows the progress.

**Receive a file**: files from the laptop are saved to **Download/eDEX Link**. A notification tells
you when a file has arrived. If a transfer is interrupted, it picks up where it stopped.

**Clipboard from the laptop**: text you copy on the laptop lands on the phone's clipboard by itself.

**Clipboard to the laptop**: Android only lets the app in front read the clipboard, so you send it
with a tap. Any of these work:

- **Send clipboard** on the eDEX Link notification
- the **Clipboard → laptop** Quick Settings tile (add it from the Quick Settings edit screen)
- **CLIP** on the eDEX Link widget
- **Send clipboard to the laptop** in eDEX Link settings
- sharing text to **eDEX Link → laptop**

Very long text (more than about 256 KB) isn't sent.

## Find your phone, or your laptop

From eDEX on the laptop you can ring the phone. It rings at full volume, even in Do Not Disturb. To
stop it, tap the notification or **Stop**.

To find the laptop, tap **Ring the laptop** in eDEX Link settings, or **RING** on the widget. Tap
again (**STOP**) to make it stop.

## Notifications on the laptop

Every app's notifications go to the laptop unless you switch that app off. To choose, open eDEX Link
settings and tap **Choose apps** under **Notifications on the laptop**.

## The widget

The **eDEX Link** home screen widget shows the laptop's name and how it is connected. It has two
buttons:

- **CLIP** sends the phone's clipboard to the laptop.
- **RING** rings the laptop. It changes to **STOP** while the laptop is ringing.

Tap the rest of the widget to open eDEX Link settings.

## The connection service

While paired, eDEX Link keeps the connection open in the background and shows a small, silent
notification. Under **Connection service** you can see whether it is running and tap to start or stop
it. It starts again by itself when the launcher starts.

## Unpair

1. Open Settings > Integrations > eDEX Link.
2. Tap **Unpair laptop**, then **Unpair**.

eDEX Link stops, tells the laptop, and removes the keys and the Bluetooth association. To connect
again, pair with a new code from the laptop.

## Privacy

- Everything between the phone and the laptop is encrypted end to end. Each device makes its own
  key, and the keys stay on the devices.
- The phone only talks to the laptop it was paired with. It checks this on every connection.
- The relay only passes encrypted data along. It can't read your messages, files or notifications,
  it doesn't store them, and it keeps no logs of content.
- Bluetooth and Wi-Fi permissions are never used to work out where you are.
- Nothing is sent until you pair, and only the features you turn on are used.

Having trouble? See [eDEX troubleshooting](/docs/user-guide/edex/troubleshooting).
