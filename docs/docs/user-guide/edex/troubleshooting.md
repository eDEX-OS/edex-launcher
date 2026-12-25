# eDEX troubleshooting

## The phone uses Tailscale or the relay at home

When the phone and the laptop are on the same Wi-Fi, eDEX Link should say "connected via Wi-Fi". If it
stays on Tailscale or the relay at home:

1. **On Android 17 and newer, allow Local network.** Without it, the phone can't see the laptop on
   your home network. Open Settings > Integrations > eDEX Link. If **Connection** says **Needs: Local
   network**, tap **Grant for Connection** and allow it. You can also allow it in Android's app
   settings for eDEX Launcher, under Permissions.
2. Check that both are on the same Wi-Fi network. Some routers keep guest networks apart.
3. Check that **Local Wi-Fi** is on under **Advanced: transports**.

A VPN on the phone is fine. eDEX Link still finds the laptop on your Wi-Fi.

## No notifications on the laptop

1. Open Settings > Integrations > eDEX Link and check that **Notifications on the laptop** is on.
2. If it says **Needs: Notification access**, tap **Grant for Notifications on the laptop**. Android
   opens its notification access list. Switch on eDEX Launcher and come back.
3. Tap **Choose apps** and check that the app you expect isn't switched off.
4. Check that eDEX Link is connected. The top of the settings page should say "connected via …".

On Android 13 and newer, Android may block notification access for apps not installed from a store.
See [restricted settings](/docs/user-guide/troubleshooting/restricted-settings) for how to allow it.

## Bluetooth pairing prompts

There are two separate Bluetooth steps, and each shows its own Android dialog:

- **Associate laptop (Bluetooth)** shows a dialog where you pick your laptop. This lets Android wake
  eDEX Link when the laptop comes near.
- **Pair over Bluetooth** shows a 6-digit code. This lets eDEX Link connect over Bluetooth.

For the 6-digit code:

- Only confirm if the code on the phone matches the one on the laptop. If they differ, cancel.
- Keep the eDEX Link settings screen open until you have confirmed on both sides. If you wait too
  long, the request runs out. Just tap **Pair over Bluetooth** again.
- If it says the laptop hasn't sent its Bluetooth address yet, connect once over Wi-Fi, Tailscale or
  the relay first.
- If pairing doesn't start, make sure Bluetooth is on and the laptop is close by.

If you get Bluetooth prompts you didn't ask for, cancel them. eDEX Link only starts a Bluetooth
pairing when you tap one of the entries above.

## The connection keeps dropping

Android can stop apps that run in the background to save battery. eDEX Link needs to stay running to
keep the connection.

1. Open Settings > Integrations > eDEX Link. If **Connection** says **Needs: Unrestricted battery
   use**, tap **Grant for Connection**.
2. In the list Android opens, find eDEX Launcher and set it to not be optimised (or "Unrestricted").
3. Some phone makers add their own battery savers on top. If the connection still drops, look in your
   phone's battery settings for eDEX Launcher and allow it to run in the background.

Also check **Connection service**. It should say **Running**. If it says **Couldn't start**, grant
the missing permissions for **Connection** and tap it to start again.

## Dictation and the "Aetheris" wake word

The hands-free "Aetheris" wake word is part of the Aetheris app, not the launcher. Android only lets
one app use the microphone at a time. While another app is recording, such as Wispr Flow or another
dictation keyboard, a voice recorder or a call, the Aetheris app pauses listening. It starts again
when the other app is done.

So if the wake word doesn't answer, check that nothing else is using the microphone. The launcher's
**Ask Aetheris** in search always works, because you type your question there.

## Aetheris shows "offline"

The status widget says "offline" when the launcher can't reach your Aetheris. Check your internet
connection. If it stays offline, open Settings > Integrations > Aetheris and check that it is still
paired. If the launcher was removed under **Settings** > **Devices** on the Aetheris website, pair it
again.

## An update won't install

See [if an update fails](/docs/user-guide/edex/updates#if-an-update-fails).
