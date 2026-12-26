# eDEX Link

eDEX Link connects your phone to a laptop running eDEX, so the two work together. You find it at
Settings > Integrations > eDEX Link.

Once paired, you can:

- see your phone's notifications on the laptop, and reply to or dismiss them from either side
- see incoming calls on the laptop
- ring your phone from the laptop, or ring the laptop from your phone
- send files both ways
- share the clipboard
- see the phone's battery, network, signal and Do Not Disturb in eDEX, and the laptop's battery on
  the phone
- control the phone's music from the laptop, and the laptop's music from the phone
- read and send texts from the laptop (GitHub build only, see [below](#github-build-and-google-play-build))

Nothing is sent until you pair, and only the features you switch on are used.

## Pair your phone with the laptop

Keep the laptop and the phone close by. Being on the same Wi-Fi helps, but you don't need it.

1. On the laptop, open eDEX and go to **PHONE** > **Pair**. eDEX shows a QR code.
2. On the phone, open Settings > Integrations > eDEX Link.
3. Tap **Scan pairing code** and point the camera at the QR code. The camera is only used for this
   scan, and nothing is uploaded.
4. The phone shows **Connecting to the laptop…**. This can take up to a minute.
5. The phone now shows **Pair with** and the laptop's name, with a 6-digit number. The laptop shows a
   number too.
6. Check that the two numbers match. If they do, tap **Continue** on the phone and confirm on the
   laptop. If they don't, tap **Cancel**.
7. The phone says **Paired with** and the laptop's name. eDEX Link now starts on its own and stays
   connected.

Nothing is shared with the laptop until you tap **Continue**. You can tap **Cancel** at any step.

If the camera can't read the code, copy the `edexlink://` pairing link from eDEX instead. On the
phone, tap **Enter pairing link**, paste it and tap **Pair**.

A pairing code works once and runs out after 10 minutes. If it has run out, start again on the
laptop to get a new one.

### After pairing

Right after pairing, the phone offers one more step: **Set up**. It lets eDEX Link reconnect on its
own when the laptop is nearby, and use Bluetooth when there is no Wi-Fi. You can also do it later
with the **Bluetooth** entry. See [Bluetooth](#bluetooth).

## Permissions

eDEX Link only asks for a permission when you turn on the feature that needs it. Before each
Android prompt, it tells you why. Tap **Continue** (or **Open settings**) to go on, or **Not now**
to skip.

If a feature is on but something is missing, it says **Needs** and what it lacks. Tap **Allow
access** under it to come back to it later.

| Feature | What it asks for | Why |
|---|---|---|
| Connection | Nearby devices (Bluetooth) | To find and connect to the laptop over Bluetooth. It is never used to work out where you are. |
| Connection | Nearby Wi-Fi devices (Android 13 and newer) | To set up a direct Wi-Fi link with the laptop for big files. It is never used to work out where you are. |
| Connection | Notifications (Android 13 and newer) | For the small, silent notification that shows the connection is on. |
| Connection | Local network (Android 17 and newer) | To reach the laptop on your home Wi-Fi. Without it, the phone can't see the laptop at home and uses Tailscale or the relay instead. |
| Connection | Unrestricted battery use | So Android doesn't stop the connection when the phone is idle. |
| Notifications on the laptop | Notification access | To read your notifications and send them to the laptop, and to reply or dismiss. |
| Call alerts | Phone (call state) | To know when the phone is ringing. The caller's name comes from the phone app's notification. |
| Call alerts (GitHub build only) | Call log (caller's number), optional | To also send the caller's number. Call alerts work without it. |
| Find my phone | Notifications (Android 13 and newer) | For the **Stop** notification while the phone rings. |
| Find my phone | Do Not Disturb access (Android 14 and older) | So the phone can ring even when Do Not Disturb is set to total silence. |
| Media control | Notification access | To see what is playing and control it. |
| Texts (SMS) (GitHub build only) | SMS | To read and send texts from the phone's own message store. |
| Pairing | Camera | To scan the QR code once. |

Files, Clipboard, and Battery and status don't need any extra permission. Received files are saved
without storage access.

## The features

You switch each feature on or off under **Features** in eDEX Link settings.

- **Connection**: keeps the phone and laptop connected. It shows a small silent notification while
  paired.
- **Notifications on the laptop**: sends your notifications to eDEX, with reply and dismiss both
  ways.
- **Call alerts**: shows incoming calls on the laptop.
- **Find my phone**: lets the laptop ring your phone.
- **Files**: send files both ways.
- **Clipboard**: text you copy on the laptop lands on the phone.
- **Battery and status**: shares the phone's battery, network, signal, carrier, Do Not Disturb and
  ringer mode with eDEX. It also shows the laptop's battery on the phone.
- **Media control**: control the phone's music from eDEX, and the laptop's music from the phone.
- **Texts (SMS)**: read and send texts on the laptop (GitHub build only).

The laptop can only use a feature that is switched on here. For example, with **Find my phone** off,
the laptop can't ring the phone.

## GitHub build and Google Play build

eDEX Launcher comes in two builds. eDEX Link works in both, with two differences:

| | GitHub build | Google Play build |
|---|---|---|
| Notifications, calls, find my phone, files, clipboard, battery and status, media, widget | Yes | Yes |
| The caller's number in call alerts | Yes | No |
| Texts from the phone's SMS store | Yes, if you turn it on | No |

Google Play doesn't allow this kind of app to read SMS or the call log, so the Play build leaves
these out. On the laptop, eDEX can still show your texts through its own Google Messages pairing,
which works with either build.

In the GitHub build, texts are off until you turn on **Texts (SMS)**. It is only needed if you don't
use Google Messages on the laptop.

Texts sent from the laptop are limited:

- Each text goes to one person. Group texts and texts with attachments aren't sent.
- Texts to short codes (the short numbers used by services) aren't sent.
- At most 5 texts a minute and 30 an hour can be sent.
- Each text sent from the laptop shows a notification on the phone: **Sent from laptop to** and the
  person.

## How the phone reaches the laptop

eDEX Link can connect in several ways and picks the best one by itself. You don't have to choose.

- **Wi-Fi**: when both are on the same network. This is the fastest.
- **Bluetooth**: when the laptop is nearby but there is no shared Wi-Fi.
- **Wi-Fi Direct / hotspot**: only for big files. It is set up when needed and closed again
  afterwards. If a Wi-Fi Direct link won't form, the phone opens a short-lived hotspot for the
  laptop instead. This needs Android 13 on the phone and eDEX-DE 4.16 or later on the laptop.
- **Tailscale**: when you are away from home and use Tailscale on both devices.
- **Relay**: when nothing else works, for example on mobile data. It goes through an internet
  server that only passes the encrypted data along.

When you move around, for example leaving home, eDEX Link switches to the next working link without
losing messages. The settings page and the notification show which link is in use, for example
"connected via Wi-Fi".

### Connection types

Under **Advanced: connection types** you can switch a connection type off. All of them are on by
default. Turning one off closes that link straight away.

You can't switch off the last one. eDEX Link needs at least one way to connect. Wi-Fi Direct /
hotspot doesn't count, because it only carries big files next to another link.

## Bluetooth

The **Bluetooth** entry sets up two things in one go:

- Android can wake eDEX Link when the laptop comes near.
- eDEX Link can use Bluetooth when the phone and laptop aren't on the same Wi-Fi.

1. Connect once over Wi-Fi, Tailscale or the relay, so the laptop can send its Bluetooth address.
2. Make sure Bluetooth is on and the laptop is nearby.
3. In eDEX Link settings, tap **Bluetooth**.
4. Android shows a dialog where you pick your laptop.
5. Android then shows a 6-digit code. The laptop shows a code too, in an eDEX notification or in its
   Bluetooth settings.
6. Check that the codes match, then confirm on both.

Keep the eDEX Link settings screen open until both sides are done. When it has worked, the entry
says **Set up. eDEX Link reconnects on its own when the laptop is nearby**.

Some phones can't do the first part. Then the entry says so. eDEX Link still works, you just start it
yourself.

## Share files and the clipboard

**Send a file to the laptop**. Any of these work:

- In any app, tap Share and pick **Send to laptop**.
- Add the **Send to laptop** tile to Quick Settings, tap it and pick files.
- Tap **Send files to the laptop** in eDEX Link settings.
- Type "send file" in the launcher's search and tap **Send file to laptop**.

When you share from another app, the phone first asks **Send to** and the laptop's name, and shows
what will be sent. Nothing goes to the laptop until you tap **Send**. Other apps can't send files or
text to the laptop without this step.

A notification shows the progress. Tap **Cancel** on it to stop the transfer.

**Receive a file**: files from the laptop are saved to **Download/eDEX Link**. A notification tells
you when a file has arrived. You can cancel it from the notification too. If a transfer is
interrupted, it picks up where it stopped, even when the connection type changes.

**Clipboard from the laptop**: text you copy on the laptop lands on the phone's clipboard by itself.
It is marked as private, so Android 13 and newer don't show it in the clipboard preview.

**Clipboard to the laptop**: Android only lets the app in front read the clipboard, so you send it
with a tap. Any of these work:

- **Send clipboard** on the eDEX Link notification
- the **Clipboard → laptop** Quick Settings tile
- **CLIP** on the eDEX Link widget
- **Send clipboard to the laptop** in eDEX Link settings
- **Send clipboard to laptop** in the launcher's search
- sharing text to **Send to laptop**

Very long text (more than about 256 KB) isn't sent.

## Find your phone, or your laptop

From eDEX on the laptop you can ring the phone. It rings at full volume as an alarm, so it is heard
when Do Not Disturb lets alarms through. On Android 14 and older, with Do Not Disturb access, it
rings through total silence too. The torch flashes while it rings.

To stop it, tap the notification. It stops on its own after a minute. If the phone can't show the
notification, unlocking the phone stops it, and it stops on its own after 30 seconds.

To find the laptop, tap **Ring the laptop** in eDEX Link settings, **RING** on the widget, or **Ring
laptop** in the launcher's search. Tap again to make it stop. The laptop also stops on its own after
about 30 seconds.

## Link actions in search

While paired, the launcher's search offers three actions when you type words like these:

| Type | Action |
|---|---|
| "ring laptop" | **Ring laptop** |
| "send clipboard" | **Send clipboard to laptop** |
| "send file" | **Send file to laptop** |

They only show up for words about the laptop, the clipboard or files, so everyday searches aren't
affected.

## Notifications on the laptop

Every app's notifications go to the laptop unless you switch that app off. To choose, open eDEX Link
settings and tap **Choose apps** under **Notifications on the laptop**. At the top you pick one of:

- **Mirror all apps except the ones switched off**
- **Only the apps switched on**

Then switch apps on or off in the list and tap **Done**.

Some notifications always stay on the phone:

- notifications an app marks as secret
- notifications from your work profile

## The laptop's music on the phone

With **Media control** on, music or video playing on the laptop shows as a media notification on the
phone, marked "on the laptop". You can play, pause and skip from there, and seek when the laptop's
player allows it.

## The widget

The **eDEX Link** home screen widget shows the laptop's name, how it is connected and the laptop's
battery. It has two buttons:

- **CLIP** sends the phone's clipboard to the laptop.
- **RING** rings the laptop. It changes to **STOP** while the laptop is ringing.

Until you pair, the widget says **Not paired. Tap to set up** and hides its buttons. Tap the rest of
the widget to open eDEX Link settings.

## The connection service

While paired, eDEX Link keeps the connection open in the background and shows a small, silent
notification. Under **Connection service** you can see whether it is **Running** or **Stopped**, and
tap to start or stop it. It starts again by itself when the launcher starts.

## Unpair

1. Open Settings > Integrations > eDEX Link.
2. Tap **Unpair laptop**, then **Unpair**.

The phone says **Unpairing… telling the laptop first.** This can take a few seconds when the laptop
is out of reach. eDEX Link then stops and removes the keys and the Bluetooth setup. To connect again,
pair with a new code from the laptop.

## Backups

eDEX Link isn't part of Android's backup. After you restore a backup or move to a new phone, pair
again and set your Link switches again. If an old pairing comes back anyway, eDEX Link resets it and
tells you once. See
[eDEX Link was reset](/docs/user-guide/edex/troubleshooting#edex-link-was-reset).

## Privacy

- eDEX Link only sends what you switch on: notifications (app, title and text) and replies,
  clipboard text, files you share, call state, media status, battery, network type, signal, carrier
  name, Do Not Disturb and ringer mode, and in the GitHub build your texts. When you pair, it also
  sends the phone's model and Android version.
- It sends this straight to your own laptop, encrypted end to end. Each device makes its own key,
  and the keys are checked when you pair and on every connection.
- If the two can't reach each other directly, the encrypted data passes through a relay at
  link-relay.aricummings.com. The relay can't read it and stores none of it.
- To connect the pair, the relay keeps a random pair ID and the two devices' key fingerprints until
  you unpair. It sees connection details such as IP addresses, timing and how much data passes. The
  web server in front of it keeps standard access logs (IP address and time) for up to five weeks.
- Secret notifications and work profile notifications are never sent.
- Bluetooth and Wi-Fi permissions are never used to work out where you are.
- Unpairing or switching a feature off stops it.

Having trouble? See [eDEX troubleshooting](/docs/user-guide/edex/troubleshooting).
