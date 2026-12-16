<p align="center">
  <img src="design/logo/keeberry-mark.svg" width="106" height="120" alt="KeeBerry logo"/>
</p>

<h1 align="center">KeeBerry</h1>

[![CI](https://github.com/keeberry/keeberry/actions/workflows/ci.yml/badge.svg)](https://github.com/keeberry/keeberry/actions/workflows/ci.yml)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue.svg)](LICENSE)
![Android 9+](https://img.shields.io/badge/Android-9%2B-3ddc84.svg)

KeeBerry is a lightweight, offline password manager for Android that opens KeePass (KDBX) databases.
It stores your usernames, passwords, URLs, notes and custom fields in one encrypted file that you
keep wherever you like, on your phone, a USB drive or any cloud storage that Android's file picker
can reach. KeeBerry never talks to the internet: the app doesn't even request network access.

KeeBerry can unlock databases with a YubiKey over NFC or USB, using HMAC-SHA1 challenge-response,
so one database and one key work on your desktop and your phone.

## Quick start

KeeBerry is in early development and there are no prebuilt releases yet. To try it, build it from
source as described in [Building KeeBerry](#building-keeberry) and install the APK on a device
running Android 9 or later.

1. Tap **Open database** and choose a `.kdbx` file, or tap **Create database** to start a new one.
2. Unlock it with your master password, a key file, a YubiKey, or any combination of them.
3. Search, view and copy entries. Copied passwords are cleared from the clipboard after 30 seconds.

## Features

### Core features

- Opens and saves KeePass databases in KDBX 3 and KDBX 4 format, keeping each in the format it has,
  so the apps you already use with a database still open it
- Creates new KDBX 4 databases protected by a master password, a key file, a YubiKey, or any
  combination of them, and can generate a new key file for you
- Unlocks with a master password, a key file, a YubiKey, or any combination of them
- Changes the master key of an open database to a new combination of password, key file and YubiKey
- Biometric unlock: once you turn it on for a recent database, a fingerprint or other strong
  biometric stands in for its master password and key file. A YubiKey is still needed if the
  database uses one
- YubiKey HMAC-SHA1 challenge-response over NFC or USB, with the slot found on its own and remembered for each database
- Key files in XML (`.keyx` and `.key`), 64-character hex, or any other file
- Searches entries by title, group, username, URL and notes
- Adds, edits and deletes entries, including custom fields with hidden values, and moves them
  between groups
- Browses the database group by group, and creates, renames, moves and deletes groups. A deleted
  group goes to the recycle bin with everything in it, and can be restored from there
- Shows one-time passwords (TOTP, HOTP and Steam Guard codes) with the time left, and sets them
  up from a secret key, an otpauth:// link, or a QR code in a screenshot. Codes are stored the way
  KeePassXC and KeePassDX store them, and those in KeePass's own fields show too. Opening an
  otpauth:// link from a QR scanner lets you pick the entry it belongs to
- Generates passwords, with the length and kinds of character you choose, or passphrases from the
  EFF's large wordlist, and shows how strong each one is. It can fill an entry's password or a new
  master password
- Shows each entry's attachments, opens them in another app or saves them to a file, and adds or
  removes them, up to 32 MB each. Attachments are stored the way KeePass and KeePassXC store them,
  and an entry's history keeps the attachments its past versions had
- Keeps an entry's past versions, as KeePass and KeePassXC do, and shows them with when each was
  saved. You can look at a past version, open its attachments, restore it or delete it, or delete
  the whole history. Restoring keeps the version it replaces in the history
- Sets an expiry date and time on an entry, or turns it off, as KeePass and KeePassXC store it.
  Expired entries are struck through in the list and marked as expired, as a reminder to change
  their password
- Moves deleted entries and groups to the recycle bin, where you can restore them or delete them for good
- Remembers up to 10 recently opened databases for quick access; you choose how many in Settings
- Fills in usernames and passwords in other apps and websites as Android's autofill service, which
  you turn on in Settings. Choosing "Fill with KeeBerry" on a login form unlocks one of your recent
  databases and suggests the entries for that website or app, filling right away when there's only
  one. Websites are matched by the entry's URL and the extra URLs KeePassXC adds, and apps by the
  app links KeePassDX and Keepass2Android add. When you pick another entry, KeeBerry can add the
  website or app to it, in the same fields, so it's suggested next time. In Chrome, also choose
  "Autofill using another service" in Chrome's Settings > Autofill services
- Adaptive layout for phones, foldables and tablets, with light and dark themes that follow the system or your choice in Settings

### Security

- No internet permission: your database never leaves your device through KeeBerry
- Encryption: AES-256, ChaCha20 and Twofish
- Key derivation: Argon2id, Argon2d and AES-KDF, run in native code (AES-KDF uses the CPU's AES
  instructions)
- Copied passwords are marked as sensitive and cleared from the clipboard after 30 seconds
- Screenshots and the recent-apps preview are blocked while a database is open
- An open database locks when you leave the app, or after a delay you choose in Settings, and
  always when the screen turns off
- An attachment you open in another app is handed to that app alone, straight from memory, never
  written to storage, and wiped when the database locks. As with a file picker, the database stays open for 3 minutes
  after you open one, or for your lock delay if that's longer, so you can come back to it
- An entry's past versions are read from the file only when you open its history, and wiped from
  memory when you close it or the database locks
- Autofill opens the database only while you choose an entry, and locks it again as soon as the form
  is filled, or when you leave or the screen turns off
- Autofill believes the website a form names only in known browsers, and only for the login fields'
  own page or frame, so another app can't pass itself off as a website to be given its password. A
  browser is known by its package name together with its signing certificate, or as an app that
  came preinstalled with the system, so an app installed under a browser's name isn't believed.
  Browsers that Android fills through their accessibility tree, in its compatibility mode, don't
  say which frame a field is in or how the page was sent, so there the website is the one their
  address bar shows, taken as https
- Autofill names an app by its package, which Android vouches for, never by the name the app gives
  itself, so an app calling itself "PayPal" can't be mistaken for PayPal when you fill or remember
  an entry for it
- On a page sent unencrypted, over http, autofill suggests only entries whose address starts with
  http://, and shows http:// before the website, since anyone on the network could have written
  the page
- Autofill suggests an entry on a website's subdomains only within the name its owner registered,
  as Mozilla's Public Suffix List tells, so an entry for github.io or co.uk isn't offered on the
  sites anyone can make under them
- KeeBerry's own screens are kept out of autofill, so an autofill service, such as Google's, is never
  shown your master password or what an entry holds, and never offers to save them
- Biometric unlock keeps the master password encrypted with an Android Keystore key that only a
  strong biometric can use, and that's deleted when a new biometric is enrolled on the device
- Android backups are turned off, so app data isn't copied to the cloud
- Every save is read back to check it, and the original file is restored if anything went wrong.
  Until then KeeBerry keeps a copy of the file from before the save in its own storage, so if the
  app is stopped or the device loses power mid-save, the start screen offers to put it back

## Building KeeBerry

You need:

- JDK 25
- The Android SDK, with the NDK and CMake versions listed in
  [`gradle/libs.versions.toml`](gradle/libs.versions.toml)

Clone the repository and build a debug APK:

```bash
git clone https://github.com/keeberry/keeberry.git
cd keeberry
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`. Install it on a connected device with
`./gradlew installDebug`.

To run the same checks as CI:

```bash
./gradlew testDebugUnitTest lintDebug
```

Device tests, which cover the UI and the native Argon2 and AES-KDF code, need an emulator or a
connected device:

```bash
./gradlew connectedDebugAndroidTest
```

Release builds are unsigned unless `~/.gradle/gradle.properties` names a key to sign them with. Keep
the keystore and its password out of the repository:

```properties
keeberryStoreFile=/absolute/path/to/keeberry-release.jks
keeberryKeyAlias=keeberry
keeberryStorePassword=…
```

`./gradlew assembleRelease` then writes a signed APK to `app/build/outputs/apk/release/`.

KeeBerry builds for 64-bit devices only (`arm64-v8a` and `x86_64`). Lint treats every warning as an
error, so fix new warnings before opening a pull request.

## Contributing

Bug reports and feature ideas are welcome in the
[issue tracker](https://github.com/keeberry/keeberry/issues). If you'd like to send a pull
request, please open an issue first to discuss the change, and make sure the unit tests and lint
pass.

## Reporting security issues

Please don't report vulnerabilities in public issues. Use GitHub's
[private vulnerability reporting](https://github.com/keeberry/keeberry/security/advisories/new)
instead, and include the steps to reproduce the problem.

## License

KeeBerry is licensed under the [GNU General Public License v3.0](LICENSE).

It includes the [Argon2 reference implementation](app/src/main/cpp/argon2), used under CC0 1.0 or
Apache 2.0, and depends on [Bouncy Castle](https://www.bouncycastle.org/) (MIT license),
[Yubico YubiKit](https://github.com/Yubico/yubikit-android), [ZXing](https://github.com/zxing/zxing) and
Android Jetpack (Apache 2.0).
It bundles the Google Sans Flex, Inter and Roboto fonts, used under the SIL Open Font License 1.1,
the [EFF's large wordlist](https://www.eff.org/dice) for passphrases, used under CC BY 3.0 US, and
Mozilla's [Public Suffix List](https://publicsuffix.org/), used under the Mozilla Public License 2.0;
their licenses are in [`app/src/main/assets/licenses`](app/src/main/assets/licenses).

KeeBerry is an independent project and isn't affiliated with KeePass or Yubico.
YubiKey is a trademark of Yubico AB.
