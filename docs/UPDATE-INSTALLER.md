# Android update installation

The downloaded archive must pass `UpdateApkVerifier` before it can become an
update candidate. The install path is independent of the release server. The
app owns the staged file in its private no-backup directory (never in Downloads)
and uses no file provider or external-storage/URI grants.

A user explicitly presses **Install** in a resumed Activity. If the OS's
"Allow from this source" setting is off, the app can open Android Settings;
changing that setting does not launch or schedule the update. The user must
press Install again. We refuse privileged installers and device/profile owners
rather than using an exception to Android's interactive install behavior.

A single PackageInstaller session is staged off the UI thread, with exact
size and SHA-256 checked while copying and again when reading back the
platform's staged APK. The app-private candidate is removed once it has been
copied (including on failure, subject to normal filesystem errors). The
installed version and eligibility are checked again before committing. Android
must confirm the package according to the platform's own signature and install
rules; API 31+ explicitly requires user action.

Callbacks use an explicit, non-exported receiver and a mutable PendingIntent
(required by Android for PackageInstaller status extras) bound to one session
and random request URI. No APK URI is passed through it. A pending callback
can open only a targeted **system** confirmation Activity for the same session
while the original Activity is resumed. The installer rebuilds the intent with
only the known session argument; any implicit confirmation, non-system target,
unexpected action, URI data or grants aborts the request. Unfamiliar OEM or
additional Android verifier-specific confirmation routes fail closed, so
manual update installation may be needed on affected devices.

Confirmation is not installation success. Android reports the eventual result,
and a successful self-update usually restarts the app. Rejected/stale sessions
are abandoned; a pending session without confirmation/execution result times
out locally after 15 minutes. If Android kills the process, the app does not
reopen a pending confirmation, and stale own sessions are discarded on a later
explicit attempt. Use manual APK installation instead if the operating system
blocks self-update. Neither an automatic download nor a successful validation
silently installs anything.

Device tests check receiver exposure, privileged permissions and rejection of
untrusted callback intents without initiating installation. Installation,
cancellation, unknown-source permission toggles and update process restarts
still need to be tested on a physical Android 10+ device (and OEM variants).
