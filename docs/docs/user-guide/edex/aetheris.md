# Aetheris

Aetheris is your personal assistant. When you pair the launcher with your Aetheris, you can ask it
questions from the search bar, see what it is working on from the home screen, and get its
notifications. You find it at Settings > Integrations > Aetheris.

The launcher pairs as its own device, separate from the Aetheris app. You can use it with or without
the Aetheris app installed.

## Pair the launcher

1. On the Aetheris website, open **Settings** > **Devices** and add a phone. It shows a QR code, an
   address and a pairing code.
2. Scan the QR code with your phone's camera and choose **eDEX Launcher**.
3. The launcher opens its pairing screen with the address and code filled in. It asks **Pair with**
   and your Aetheris address. Check that it is your own Aetheris.
4. Tap **PAIR**.

A pairing link never pairs on its own. You always tap **PAIR** first.

Or enter it by hand:

1. On the phone, open Settings > Integrations > Aetheris.
2. Type your Aetheris address (for example `aetheris.example.com`) and the pairing code.
3. Tap **PAIR**.

When it has worked, the screen shows your Aetheris name and "Paired as eDEX Launcher (its own
device)".

If the launcher is already paired with an Aetheris, the pairing screen says **This replaces your
pairing with** and the current address. The button then says **REPLACE PAIRING**. Tap **CANCEL** to
keep your current pairing.

If pairing fails, see [Aetheris pairing messages](/docs/user-guide/edex/troubleshooting#aetheris-pairing-messages).

## Ask from search

Pairing adds an **Ask Aetheris** action to the search bar.

1. Type a question in the launcher's search bar.
2. Tap **Ask Aetheris**.
3. A short answer appears right at the top of the search results while Aetheris writes it.

Under the answer:

- **Open in app** continues the conversation in the Aetheris app. It only shows when the app is
  installed.
- **Full chat** opens the launcher's own chat.

Tap the cross to close the answer.

## Chat

Conversations open in the Aetheris app when it is installed. If it isn't, the launcher has a small
chat of its own. Open it from Settings > Integrations > Aetheris (**OPEN CHAT**), or with **Full
chat** under an answer. Type in the **Message Aetheris** box at the bottom and send. If a message
can't be sent, it says **Not sent. Tap send to try again.**

When the Aetheris app is installed, Settings > Integrations > Aetheris shows **OPEN AETHERIS APP**
instead.

Only you can send messages to Aetheris from the launcher. Other apps can't.

## Status widget

A small card on the home screen shows a line like "2 working · 1 waiting · week 40% (on track)":

- how many agents are working
- how many questions are waiting for you
- how much of the week's usage is used, with a word for how it is going: on track, a bit high, high
  or very high

The colour of the line also goes from green to red as the week's usage fills up. Tap the card to open
Aetheris.

- Turn it on or off at Settings > Home screen > **Aetheris status widget**. It is on by default and
  only shows while the launcher is paired.
- Choose where it sits with **Aetheris status widget position**, from just under the clock to just
  above the dock. It never covers the clock or the dock. If there isn't enough room, it hides.
- It updates every minute while the home screen is showing, and not at all in the background.

There is also an **Aetheris status** widget in the Android widget list, if you would rather place it
yourself. It shows the same line, updates about every 15 minutes, and opens Aetheris when tapped.

## Notifications

Aetheris can tell you when it has a question, when a task reaches a milestone, or when it has a
message for you. Turn this on with the switch under **NOTIFICATIONS** at Settings > Integrations >
Aetheris. It is off by default. If Android doesn't allow notifications, it says **Allow notifications
in system settings.**

If the Aetheris app is installed, it sends these notifications itself, so the launcher stays quiet to
avoid showing everything twice. Messages that Aetheris sends to the launcher directly always show.

Tapping a notification opens the conversation it belongs to.

On the lock screen, notifications only say "Aetheris: new message". Unlock the phone to read them.

## Your access key

The launcher signs in to Aetheris with an access key that it renews by itself before it runs out.
You can renew it straight away with **RENEW ACCESS KEY**.

A short server or network problem doesn't sign the launcher out. It only signs out when Aetheris
really removed it. Then the pairing screen says **Aetheris signed this launcher out. Pair again with a
new code.**

## Unpair

1. Open Settings > Integrations > Aetheris and tap **UNPAIR**.
2. The launcher asks **Unpair from Aetheris?**. Tap **UNPAIR** again.
3. On the Aetheris website, also remove **eDEX Launcher** under **Settings** > **Devices**.

Unpairing removes the **Ask Aetheris** action from search.

## Backups

The Aetheris pairing isn't part of Android's backup. After you restore a backup or move to a new
phone, pair the launcher again.

## The "Aetheris" wake word

The launcher doesn't listen to the microphone. The hands-free "Aetheris" wake word is part of the
Aetheris app. See [dictation and the wake word](/docs/user-guide/edex/troubleshooting#dictation-and-the-aetheris-wake-word)
if it seems to stop working.
