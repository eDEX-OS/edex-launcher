# Aetheris

Aetheris is your personal assistant. When you pair the launcher with your Aetheris, you can ask it
questions from the search bar, see what it is working on from the home screen, and get its
notifications. You find it at Settings > Integrations > Aetheris.

The launcher pairs as its own device, separate from the Aetheris app. You can use it with or without
the Aetheris app installed.

## Pair the launcher

1. On the Aetheris website, open **Settings** > **Devices** and add a phone. It shows a QR code, an
   address and a pairing code.
2. Scan the QR code with your phone's camera and choose **eDEX Launcher**. The launcher pairs by
   itself.

Or enter it by hand:

1. On the phone, open Settings > Integrations > Aetheris.
2. Type your Aetheris address (for example `aetheris.example.com`) and the pairing code.
3. Tap **PAIR**.

When it has worked, the screen shows your Aetheris name and "Paired as eDEX Launcher".

## Ask from search

Pairing adds an **Ask Aetheris** action to the search bar.

1. Type a question in the launcher's search bar.
2. Tap **Ask Aetheris**.
3. A short answer appears right at the top of the search results while Aetheris writes it.

Under the answer:

- **Open in app** continues the conversation in the Aetheris app. If the app isn't installed, it
  opens the launcher's chat instead.
- **Full chat** opens the launcher's own chat.

Tap the cross to close the answer.

## Chat

Conversations open in the Aetheris app when it is installed. If it isn't, the launcher has a small
chat of its own. Open it from Settings > Integrations > Aetheris (**OPEN CHAT**), or with **Full
chat** under an answer. Type in the box at the bottom and send.

## Status widget

A small card on the home screen shows how many agents are working, how many questions are waiting
for you (shown as `?`), and how much of the weekly usage is used. The colour of the line goes from
green to red as the week's usage fills up. Tap the card to open Aetheris.

- Turn it on or off at Settings > Home screen > **Aetheris status widget**. It is on by default and
  only shows while the launcher is paired.
- Choose where it sits with **Aetheris status widget position**, from just under the clock to just
  above the dock. It never covers the clock or the dock. If there isn't enough room, it hides.
- It updates every minute while the home screen is showing, and not at all in the background.

There is also an **Aetheris status** widget in the Android widget list, if you would rather place it
yourself. It shows the same line, updates every 15 minutes, and opens Aetheris when tapped.

## Notifications

Aetheris can tell you when it has a question, when a task reaches a milestone, or when it has a
message for you. Turn this on at Settings > Integrations > Aetheris > **NOTIFICATIONS**. It is off by
default.

If the Aetheris app is installed, it sends these notifications itself, so the launcher stays quiet to
avoid showing everything twice. Messages that Aetheris sends to the launcher directly always show.

Tapping a notification opens the conversation it belongs to.

## Your device token

The launcher signs in to Aetheris with a token that it renews by itself before it runs out. You can
renew it straight away with **ROTATE TOKEN**.

## Unpair

1. Open Settings > Integrations > Aetheris and tap **UNPAIR**.
2. On the Aetheris website, also remove **eDEX Launcher** under **Settings** > **Devices**.

Unpairing removes the **Ask Aetheris** action from search.

## The "Aetheris" wake word

The launcher doesn't listen to the microphone. The hands-free "Aetheris" wake word is part of the
Aetheris app. See [dictation and the wake word](/docs/user-guide/edex/troubleshooting#dictation-and-the-aetheris-wake-word)
if it seems to stop working.
