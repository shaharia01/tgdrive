# TgDrive

A personal cloud-storage app for Android that uses **your own Telegram account** as the storage backend.

* **One private forum group, topics as folders.** The app creates a single private supergroup called
  *TgDrive Storage* with Topics turned on. Every folder is a topic (`Photos/2026/Trip` is one topic whose
  title contains the path). No extra channels, and the group is archived and muted so your main chat list
  stays clean. You can still open it in Telegram and browse the topics there.
* **Always uncompressed.** Every file is sent as a *document* (`force_file`), never as a compressed photo
  or video, so what you download is byte-for-byte what you uploaded.
* **Fast browsing.** Folders and files are cached in a local database (Room); the list opens instantly and
  refreshes in the background.
* **Google Photos-style backup.** TgDrive asks for access to your gallery, then backs up the folders you choose
  (Camera is on by default) as full-quality originals, newest first. New photos are picked up a few seconds after
  you take them. A **Wi-Fi only** switch keeps it off mobile data.
* **Photos tab.** A thumbnail grid grouped by day. A ✓ marks photos that are safely backed up; a ☁ marks photos that
  exist only in Telegram (e.g. deleted from the phone).
* **Opens from the phone first.** Tapping a photo or file opens the copy already on your phone. If there isn't one,
  you can **Download & open** or **Open in Telegram**.
* **Login** with your `api_id`, `api_hash`, phone number, login code and (if enabled) 2FA password. The
  session is stored on the phone, encrypted with a key held in the Android Keystore.

Tech: Kotlin, Jetpack Compose, Room, WorkManager, and [Telethon](https://github.com/LonamiWebs/Telethon)
(Python) running inside the app through [Chaquopy](https://chaquo.com/chaquopy/). A small Java class provides
hardware-accelerated AES for Telethon, because its pure-Python fallback would be very slow on a phone.

---

## 1. Get your Telegram API credentials

1. Go to <https://my.telegram.org> and sign in with your phone number.
2. Open **API development tools** and create an application (any name).
3. Copy the **api_id** (a number) and **api_hash** (32 characters). You will type them into the app.

Keep them private; they identify your app to Telegram.

## 2. Upload the project to GitHub

You need a free GitHub account.

### Option A: command line (recommended)

1. Create a new **empty** repository on GitHub (**New repository**, no README, no .gitignore). Private is fine.
2. In a terminal, from this project folder (the one containing `gradlew` and `.github`):

   ```bash
   git init
   git add .
   git commit -m "TgDrive"
   git branch -M main
   git remote add origin https://github.com/YOUR-USERNAME/YOUR-REPO.git
   git push -u origin main
   ```

   (GitHub asks you to sign in; use a personal access token as the password if prompted.)

### Option B: website only

1. Create the repository as above, then click **uploading an existing file**.
2. Drag in **everything inside** the project folder. Some browsers skip hidden folders, so afterwards check
   that `.github/workflows/android.yml` exists in the repo. If it is missing, click **Add file → Create new
   file**, type `.github/workflows/android.yml` as the name, paste the file's contents, and commit.
3. Make sure `gradle/wrapper/gradle-wrapper.jar` and `app/signing/tgdrive.jks` were uploaded too.

## 3. Build the APK on GitHub

1. Open your repository → **Actions** tab. The *Build Android APK* workflow starts by itself after the push.
   (If you do not see it, open the workflow and press **Run workflow**. If GitHub shows a prompt to enable
   workflows, enable them.)
2. Wait about 5–10 minutes for the first build. Later builds are faster thanks to caching.
3. Open the finished run and download **TgDrive-apk** from **Artifacts** at the bottom. Unzip it; inside is
   `app-release.apk`.

## 4. Install it on your phone

1. Copy `app-release.apk` to your phone and open it.
2. Allow **Install unknown apps** for your file manager or browser when Android asks.
3. Open **TgDrive**. Android 10 or newer and a 64-bit phone (practically every phone made since ~2017) are required.

Every build is signed with the same key, so a new APK installs over the previous one and keeps your login.

## 5. First run

1. Enter `api_id`, `api_hash` and your phone number (with country code, e.g. `+8801XXXXXXXXX`).
2. Enter the code Telegram sends to your Telegram app (or by SMS), then your 2FA password if you use one.
3. The app creates the private *TgDrive Storage* group (archived and muted).
4. On the **Photos** tab tap **Allow access to photos**, pick the folders to back up (Camera is pre-selected, or
   **Select all**), and tap **Start backup**. Allow notifications too, so Android lets uploads keep running.
5. On the **Files** tab you can also upload files by hand (**Upload**) and make folders (**New folder**).

### Photo backup

Photos and videos land in `Photos/<gallery folder>` (one Telegram topic per gallery folder). Change the folders or
the **Wi-Fi only** switch in **Settings → Photo & video backup**; **Back up now** starts a pass immediately.
The first backup of a big library takes a while and continues across Wi-Fi sessions. To also back up documents or
downloads, use **Other folders to back up** in Settings. Allow **all** photos when Android asks, not just selected
ones, and allow the location permission so originals keep their GPS data.

### Downloading

Tap a file's **⋮** → **Download to phone**. Files are saved to `Downloads/TgDrive`. **Open in Telegram** jumps to
the message in the real Telegram app.

---

## Good to know

* **Size limits:** Telegram allows files up to 2 GB (4 GB with Telegram Premium). Empty files can't be stored.
* **Don't rename or delete the *TgDrive Storage* group** in Telegram. The app finds it by name.
* **Topic names are folder paths.** Renaming a topic in Telegram renames the folder; use **Settings → Rebuild
  index** after changing things directly in Telegram.
* **Mobile data:** manual uploads and downloads run on any connection; only automatic backup obeys *Wi-Fi only*.
* **Updating from an earlier build:** the local index is rebuilt from Telegram automatically on the first start. Photos
  that earlier builds uploaded from watched folders are not re-uploaded unless you add that folder again.
* **Battery savers:** some phone makers aggressively stop background work. If auto-upload doesn't run, exclude
  TgDrive from battery optimisation.
* **Privacy:** Telegram cloud chats are encrypted between you and Telegram's servers, not end-to-end. Anyone
  with your Telegram session could read the files. Don't share your session or `api_hash`.
* Heavy automated use can trigger Telegram flood limits; the app waits and retries automatically.

## Build problems

* The pinned versions are Android Gradle Plugin 8.13.0, Gradle 8.13, Kotlin 2.2.20 and Chaquopy 17.2.0 (whose docs list AGP
  7.3 to 9.5 as supported). If a future Chaquopy or AGP release changes requirements, the error in the
  Actions log names the version it wants; change it in `build.gradle.kts` / `app/build.gradle.kts`.
* The signing password (`tgdrive123`) and key are in the repo so builds are reproducible. That's fine for a
  private repo and a personal app (the APK contains no secrets, since your credentials are typed at run time).
  For a public repo, generate your own key with `keytool` and update `signingConfigs` in `app/build.gradle.kts`.

## Project layout

```
.github/workflows/android.yml        CI: builds the APK
app/build.gradle.kts                 Android + Chaquopy (Python 3.12, telethon 1.42.0) config
app/src/main/python/tgbackend.py     Telegram logic: login, forum group, topics, uploads, downloads
app/src/main/python/cryptg.py        Lets Telethon use the Java AES below
app/src/main/python/pyaes/           Bundled pure-Python AES library (MIT); PyPI only ships it as source, which Chaquopy can't pip-install
app/src/main/java/.../IgeCipher.java Fast AES-IGE using Android's native crypto
app/src/main/java/.../tg/            Kotlin bridge to Python + repository (login, index, folders)
app/src/main/java/.../data/          Room database + encrypted settings
app/src/main/java/.../work/          Transfer engine, WorkManager workers (auto-sync, Wi-Fi only)
app/src/main/java/.../ui/            Compose screens: login, photos grid, files, transfers, settings
app/src/main/java/.../util/Media.kt  Gallery (MediaStore) scanning, permissions, opening files
```
