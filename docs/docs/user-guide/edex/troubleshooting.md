# eDEX troubleshooting

## The phone uses Tailscale or the relay at home

When the phone and the laptop are on the same Wi-Fi, eDEX Link should say "connected via Wi-Fi". If it
stays on Tailscale or the relay at home:

1. **On Android 17 and newer, allow Local network.** Without it, the phone can't see the laptop on
   your home network. Open Settings > Integrations > eDEX Link. If **Connection** says it needs
   Local network, tap **Allow access** and allow it. You can also allow it in Android's app settings
   for eDEX Launcher, under Permissions.
2. Check that both are on the same Wi-Fi network. Some routers keep guest networks apart.
3. Check that **Wi-Fi** is on under **Advanced: connection types**.

A VPN on the phone is fine. eDEX Link still finds the laptop on your Wi-Fi.

## No notifications on the laptop

1. Open Settings > Integrations > eDEX Link and check that **Notifications on the laptop** is on.
2. If it says it needs Notification access, tap **Allow access**. Android opens its notification
   access list. Switch on eDEX Launcher and come back.
3. Tap **Choose apps** and check that the app you expect is switched on.
4. Check that eDEX Link is connected. The top of the settings page should say "connected via …".

Secret notifications and work profile notifications never go to the laptop. This is on purpose.

On Android 13 and newer, Android may block notification access for apps not installed from a store.
See [restricted settings](/docs/user-guide/troubleshooting/restricted-settings) for how to allow it.

## Messages in eDEX Link settings

### Pairing

**That isn't an eDEX Link pairing code.** or **That isn't an eDEX Link pairing link.**

The QR code or link isn't from eDEX Link. Scan the code eDEX shows under **PHONE** > **Pair** on
the laptop, or copy the `edexlink://` link from there.

**Couldn't reach the laptop. Make sure eDEX is open on it and both are online, then scan a new code.**

The phone couldn't find the laptop. Open eDEX on the laptop, check that both have internet or the
same Wi-Fi, and start again with a new code.

**This code doesn't match the laptop that answered. Scan the code shown on your own laptop.**

Another device answered instead of your laptop. Make sure you scan the code on your own laptop.

**The pairing code was wrong or expired. Show a new code on the laptop.**

A code works once and runs out after 10 minutes. Get a new code on the laptop and scan it.

**Pairing was declined on the laptop.**

Someone said no on the laptop. Start again and confirm on the laptop.

**The laptop didn't confirm in time. Show a new code on the laptop and try again.**

You have a few minutes to confirm on both. Get a new code and confirm on the phone and the laptop.

**The connection dropped. Try pairing again.**

The connection broke during pairing. Start again with a new code.

**Pairing didn't work. Show a new code on the laptop and try again.**

Something else went wrong. Get a new code on the laptop and try again.

### eDEX Link was reset

**eDEX Link was reset: this phone's link key is missing (restored from a backup or moved to a new
phone). Remove the old pairing on the laptop and pair again with a new code.**

The phone's key can't move with a backup. On the laptop, remove the old pairing with this phone.
Then pair again with a new code.

### Features

**Needs Local network. Use Allow below.** (or another permission)

The feature is on, but Android hasn't given it what it needs. Tap **Allow access** under it and
allow what it asks for. If you skip this right after turning a feature on, the feature is switched
off again.

### Connection service

**Couldn't start. Turn on Connection under Features and allow what it asks for, then tap here to try
again.**

Turn on **Connection** under **Features**, tap **Allow access** if it shows, then tap the
connection service to start it.

**Connection service stopped**

The connection service isn't running. Tap it under **Connection service** to start it.

### Connection types

**eDEX Link needs at least one way to connect.**

You tried to switch off the last connection type. Leave at least one of Wi-Fi, Bluetooth,
Tailscale or Relay on. Wi-Fi Direct / hotspot doesn't count.

**Needs Android 13**

Wi-Fi Direct / hotspot only works on Android 13 and newer. Everything else still works.

### Bluetooth

**Allow Nearby devices first.**

Tap **Allow** and allow Nearby devices. Then tap **Bluetooth** again.

**The laptop hasn't sent its Bluetooth address yet. Connect once over Wi-Fi, Tailscale or the relay,
then try again.**

Wait until the top of the settings page says "connected via …", then tap **Bluetooth** again.

**Couldn't set up Bluetooth. Make sure Bluetooth is on and the laptop is nearby, then try again.**

Turn Bluetooth on, bring the phone close to the laptop and tap **Bluetooth** again.

**Bluetooth pairing couldn't start. Make sure Bluetooth is on and the laptop is nearby, then tap
Bluetooth again.**

Turn Bluetooth on on both, keep them close and tap **Bluetooth** again.

**Not set up. You can do it later with Bluetooth below.**

You closed the Android dialog without picking the laptop. Tap **Bluetooth** when you want to try
again.

**This phone can't do this. eDEX Link still works, you just start it yourself.**

Your phone can't let Android wake eDEX Link when the laptop comes near. Bluetooth still works once
eDEX Link is running.

### Sending to the laptop

**eDEX Link isn't connected. Open eDEX Link in Settings to start it.**

Open Settings > Integrations > eDEX Link and start the connection service.

**The laptop isn't connected right now. Try again when it is.**

The phone couldn't reach the laptop within a few seconds. Check that the laptop is on and eDEX is
open, then try again.

**Pair eDEX Link with your laptop first**

Pair the phone first. See [pair your phone with the laptop](/docs/user-guide/edex/link#pair-your-phone-with-the-laptop).

**Files is turned off in eDEX Link settings** or **Clipboard is off in eDEX Link settings**

Turn the feature on under **Features** in eDEX Link settings.

**That text is too long to send**

The text is over about 256 KB. Send a shorter piece, or save it in a file and send the file.

**That file can't be sent**

Some apps share files in a way eDEX Link can't read. Save the file first, then send it with the
**Send to laptop** tile.

**The clipboard is empty**

Copy something first, then send it.

**The laptop already has this text**

You sent the same text before. Nothing more to do.

## Bluetooth pairing prompts

When you tap **Bluetooth** in eDEX Link settings, Android shows up to two dialogs:

- a dialog where you pick your laptop. This lets Android wake eDEX Link when the laptop comes near.
- a 6-digit code. This lets eDEX Link connect over Bluetooth.

For the 6-digit code:

- Only confirm if the code on the phone matches the one on the laptop. If they differ, cancel.
- Keep the eDEX Link settings screen open until you have confirmed on both sides. If you wait too
  long, the request runs out. Just tap **Bluetooth** again.

If you get Bluetooth prompts you didn't ask for, cancel them. eDEX Link only starts a Bluetooth
pairing when you tap **Bluetooth** or **Set up**.

## The connection keeps dropping

Android can stop apps that run in the background to save battery. eDEX Link needs to stay running to
keep the connection.

1. Open Settings > Integrations > eDEX Link. If **Connection** says it needs Unrestricted battery
   use, tap **Allow access**.
2. In the screen Android opens, allow eDEX Launcher to run without battery limits (it may be called
   "not optimised" or "Unrestricted").
3. Some phone makers add their own battery savers on top. If the connection still drops, look in your
   phone's battery settings for eDEX Launcher and allow it to run in the background.

Also check **Connection service**. It should say **Running**.

## Find my phone keeps ringing

It doesn't. Ringing always stops on its own after a minute. Tap the notification to stop it sooner.
If you turned notifications off for eDEX Launcher, unlock the phone to stop it.

## A text was sent from the laptop

Each text sent from the laptop shows **Sent from laptop to** and the person on the phone. If you
didn't send it, unpair the laptop and turn off **Texts (SMS)**. The laptop can send at most 5 texts a
minute and 30 an hour, and never to short codes.

## Dictation and the "Aetheris" wake word

The hands-free "Aetheris" wake word is part of the Aetheris app, not the launcher. Android only lets
one app use the microphone at a time. While another app is recording, such as Wispr Flow or another
dictation keyboard, a voice recorder or a call, the Aetheris app pauses listening. It starts again
when the other app is done.

So if the wake word doesn't answer, check that nothing else is using the microphone. The launcher's
**Ask Aetheris** in search always works, because you type your question there.

## Aetheris shows "offline"

The status widget says "offline" when the launcher can't reach your Aetheris. Check your internet
connection. A short break doesn't sign the launcher out.

If the pairing screen says **Aetheris signed this launcher out. Pair again with a new code.**, the
launcher was removed under **Settings** > **Devices** on the Aetheris website. Get a new code there
and pair again.

## Aetheris pairing messages

**No Aetheris found at that address. Check it and try again.**

The address doesn't point to an Aetheris. Check the spelling.

**Couldn't reach that address. Check it and your connection.**

The phone couldn't connect. Check the address and your internet connection.

**Pairing didn't work. Get a new code on the Aetheris website and try again.**

The code was wrong or has run out. Get a new one under **Settings** > **Devices**.

## An update won't install

See [if an update fails](/docs/user-guide/edex/updates#if-an-update-fails).
