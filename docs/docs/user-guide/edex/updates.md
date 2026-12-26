# Updates

How eDEX Launcher updates depends on where you got it.

- **GitHub build**: the launcher updates itself from the project's GitHub releases.
- **Google Play build**: Google Play updates it, like any other app. There is no update section in
  the launcher's settings.

To see which one you have, go to Settings > About. If you see an **Updates** section there, you have
the GitHub build.

Settings > About also has an **eDEX Launcher** section. **Source code** opens the launcher's source
on GitHub. **Based on Kvaesitso by MM20** opens the project eDEX Launcher is built on. The licence is
the GNU Affero General Public License 3.0 or later.

## GitHub build

### Automatic checks

With **Check for updates automatically** on, the launcher looks for a new version at most once a day,
in the background. When there is one, you get a single quiet notification. It never interrupts you
and never installs anything on its own. This is on by default. You can turn it off at Settings >
About > Updates.

### Install an update

1. Go to Settings > About > Updates and tap **Check for updates**, or tap the update notification.
2. If there is a new version, tap **Update to …** to see what's new.
3. Tap **Install**.
4. The first time, Android asks you to allow eDEX Launcher to install apps. Tap **Allow installs**,
   switch it on, come back and tap **Install** again.
5. The launcher downloads the update. Android may ask you to confirm the install.

### How updates are kept safe

- Before installing, the launcher checks the download against the checksum published with the
  release. If they don't match, it doesn't install.
- Android only accepts an update signed with the same key as the version you have. An update from
  anyone else is refused.

### If an update fails

The message under **Check for updates** says why. Common ones:

- **This copy is signed differently**: you have the Google Play build, or another build, installed.
  See [switch between builds](#switch-between-builds).
- **Not enough storage for the update**: free some space and try again.
- **Couldn't check for updates**: check your internet connection and try again later.

## Google Play build

Google Play installs updates for you. To check by hand, open the launcher's page in Google Play and
tap **Update** if it shows.

## Switch between builds

The GitHub build and the Google Play build are signed with different keys, so one can't update the
other. To switch:

1. Back up your settings at Settings > Backup and restore. Your eDEX look, icon and status widget settings are included.
2. Uninstall the launcher.
3. Install the other build.
4. Restore your backup.

eDEX Link and Aetheris aren't part of the backup, so pair them again after switching and set your
eDEX Link switches again. Note that texts from the phone's SMS store and the caller's number in
[eDEX Link](/docs/user-guide/edex/link#github-build-and-google-play-build) are only in the GitHub
build.
