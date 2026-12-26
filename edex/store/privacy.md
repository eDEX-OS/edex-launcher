# eDEX Launcher privacy policy

eDEX Launcher does not collect, sell or share personal data with its developer. It has no ads and no
analytics.

Everything it shows (apps, contacts, calendar events, files) is read on your device to answer your
searches and is never uploaded by the launcher.

Optional features talk to services you choose: the weather provider you pick (MET Norway, Bright Sky or
OpenWeatherMap) and OpenStreetMap (place search and map tiles) receive your location, which can be precise,
when the weather widget or place search is on; Wikipedia and web searches receive what you search for; if
you add a Nextcloud or ownCloud account, file searches and your sign-in go to that server; exchange rates
are downloaded from the European Central Bank (no personal data); when you pair it with your own Aetheris
server, the messages you send, this phone's name and whether the launcher is in use go to that server.
All of this uses HTTPS and stops when you turn the feature off.

eDEX Link (optional). When you pair the launcher with your own computer running eDEX Link, it sends only
what you switch on (notifications with app, title and text, and replies; clipboard text; files you share;
call state and the caller's name or number; media status; battery level, network type, signal, carrier name, Do Not Disturb and ringer
mode; in the GitHub build text messages; and at pairing the phone's model and Android version) straight to that computer, encrypted end to end
with TLS 1.3 and keys pinned when you pair. If the two can't reach each other directly, the encrypted
stream passes through a relay at link-relay.aricummings.com that can't read it and stores none of it. To
connect the pair, the relay keeps a registration (a random pair ID and the two devices' public-key
fingerprints) until you unpair, and sees connection details such as IP addresses, timing and data volume.
It keeps no record of what passes through; the web server in front of it keeps standard access logs
(IP address and time) for up to five weeks.
Unpairing or switching a feature off stops it.

Uninstalling the app deletes all its data. Questions: contact@aricummings.com, or open an issue at
https://github.com/eDEX-OS/edex-launcher/issues.
