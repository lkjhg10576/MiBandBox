<div align="center">
  <img src="src/common/icon.png" width="112" alt="BandBox app icon" />

  <h1>BandBox · The Xiaomi Band Toolbox</h1>

  <p><b>52 local tools, packed into the 212 × 520 strip screen on your wrist.</b></p>
  <p>Fully offline · No fees · No accounts · No closed-source dependencies · MIT licensed</p>

  <p>
    <a href="README.md"><b>简体中文</b></a> ·
    <a href="#feature-preview">Preview</a> ·
    <a href="#real-screenshots">Screenshots</a> ·
    <a href="#feature-list">Features</a> ·
    <a href="#install">Install</a> ·
    <a href="#build--package">Build</a> ·
    <a href="https://atomgit.com/gcw_MchqrexB/MiBandBox">AtomGit</a> ·
    <a href="https://github.com/lkjhg10576/MiBandBox">GitHub</a>
  </p>

  <p>Package <code>com.lkjhg.bandbox</code> · Version <code>0.2.4</code> (versionCode 441) · Built with Vela JS Quick Apps</p>
</div>

<img src="assets/promo/BandBox 头图 1200x800.png" alt="BandBox: 52 local tools for Xiaomi Band" />

---

## What is this?

BandBox is a **fully local** toolbox built for the **Xiaomi Band 10 / 10 NFC / 11 / 11 NFC** (212 × 520 narrow strip display), the **Xiaomi Band 9 Pro / 10 Pro** (336 × 480 rectangular display), the **Xiaomi Band 9** (192 × 490 capsule display), and the **REDMI Watch 5 / 5 eSIM / 6** (432 × 514 square display), plus the round-display **Xiaomi Watch S3 / S4 / S4 Sport** (466 × 466), **S4 41mm / S5 41mm** (466 × 466 at 352 ppi, its own package) and **S5 46mm** (480 × 480). Each form factor ships as its own package (same app package name, pick the one for your device). Band 11 uses the same package as Band 10 (identical 212 × 520 geometry) and is supported since `0.1.2-271`; REDMI Watch 5 / 5 eSIM / 6 (`rw432`) has completed full simulator UI and sensor E2E verification and ships with upcoming Beta builds. The three round-display packages (`watch466`, `watch466_41`, `watch480`) join the Beta from this round on: safe areas are tightened box by box with the circle equation, while emulator runs and 41 mm physical legibility still await real-device checks.

A band screen is narrow and tiny — usually it only shows the time and your steps. BandBox squeezes 52 small tools into that space: a calculator, a notebook, countdowns, a lunar calendar, QR codes, Morse code, a wooden fish, a marquee, local lyrics, TOTP codes…

The band runs offline with **no fees or sign-up**. The optional Android companion can search for lyrics online. For the **Info feed** category, the companion fetches stock quotes, reference FX rates, hot search boards, and RSS articles and pushes them to the band; the band itself does not go online, FX conversion works offline from cache, and RSS keeps recent 3 articles × 3 pages offline.

| Highlights | Details |
| --- | --- |
| Tools | **52**, covering everyday, notes, fun and system-information use cases |
| Network requests on the band | **0** (no third-party APIs, no telemetry, no ads) |
| Accounts / payments | **0** (no login, no subscription, no activation) |
| Closed-source dependencies | **0** (nothing but the optional official AstroBox plugin) |
| Bundled fonts | **0** (uses the Band 10/11 system fonts, MiSans / MiLan Pro) |
| License | **MIT** |

> The optional [Android companion](android-companion/README.md) and AstroBox plugin *BandBox辅助* ("BandBox Helper") can both send lyrics, sync TOTP accounts, import QR codes and send quick notes to the band.

---

## Feature preview

The eight store previews are raw device screenshots — no layout mock-ups.

**Oval display · Xiaomi Smart Band 10 / 10 NFC (212 × 520)**

| Home | Calculator | Daily quote | Calendar |
| :---: | :---: | :---: | :---: |
| <img src="assets/promo/preview-1.png" width="150" alt="Home" /> | <img src="assets/promo/preview-2.png" width="150" alt="Calculator" /> | <img src="assets/promo/preview-3.png" width="150" alt="Daily quote" /> | <img src="assets/promo/preview-4.png" width="150" alt="Calendar" /> |

**Rectangular display · Xiaomi Smart Band 9 Pro / 10 Pro (336 × 480)**

| Home | Motion games | Dice | Flashlight |
| :---: | :---: | :---: | :---: |
| <img src="assets/promo/preview-5.png" width="220" alt="Home" /> | <img src="assets/promo/preview-6.png" width="220" alt="Motion games" /> | <img src="assets/promo/preview-7.png" width="220" alt="Dice" /> | <img src="assets/promo/preview-8.png" width="220" alt="Flashlight" /> |

---

## Real screenshots

Every image below is the **actual running app inside the Vela simulator** (Xiaomi Band 10 skin, 212 × 520) — not a design mock-up.

|  |  |  |
| :---: | :---: | :---: |
| <img src="assets/screenshots/page_home_grid.png" width="180" alt="Home screen grid" /> | <img src="assets/screenshots/page_00_calculator.png" width="180" alt="Calculator" /> | <img src="assets/screenshots/page_04_calendar.png" width="180" alt="Calendar" /> |
| **Home** (two-column grid) | **Calculator** | **Calendar** (lunar date / ISO week) |
| <img src="assets/screenshots/page_05_sentence.png" width="180" alt="Daily quote" /> | <img src="assets/screenshots/page_06_password.png" width="180" alt="Password generator" /> | <img src="assets/screenshots/page_09_time.png" width="180" alt="Time left" /> |
| **Daily quote** (1,000 lines) | **Password generator** | **Time left** (minute / hour / day) |
| <img src="assets/screenshots/page_10_storage.png" width="180" alt="Storage" /> | <img src="assets/screenshots/page_11_fish.png" width="180" alt="Wooden fish" /> | <img src="assets/screenshots/page_23_morse.png" width="180" alt="Morse code" /> |
| **Storage** | **Wooden fish** (daily / total merit) | **Morse code** (auto playback / manual taps) |
| <img src="assets/screenshots/page_24_waste.png" width="180" alt="Waste sorting" /> | <img src="assets/screenshots/page_26_marquee.png" width="180" alt="Marquee" /> | <img src="assets/screenshots/page_27_lyrics.png" width="180" alt="Lyrics" /> |
| **Waste sorting** (200+ items) | **Marquee** (portrait & landscape) | **Lyrics** (local / pushed from phone) |
| <img src="assets/screenshots/page_29_otp.png" width="180" alt="TOTP" /> | <img src="assets/screenshots/page_14_cps.png" width="180" alt="CPS test" /> | <img src="assets/screenshots/page_28_level.png" width="180" alt="Level" /> |
| **TOTP** (generated on the band) | **CPS test** (5-second taps) | **Level** (dual-axis tilt) |
| <img src="assets/screenshots/page_31_about.png" width="180" alt="About page" /> | <img src="assets/screenshots/page_30_settings.png" width="180" alt="Settings" /> | <img src="assets/screenshots/page_18_system.png" width="180" alt="System info" /> |
| **About** (icon / version) | **Settings** (home layout / categories / date card) | **System info** (model / screen / storage) |

The home screen supports switching between **two-column grid / single-column list / category list** styles (*Settings → Home layout / Tool categories*) and shows the countdown of your nearest saved date on top by default (*Settings → Non-persistent date card* hides the card and gives the freed space to the tool list when no date is saved). In single-column and two-column layouts, **swipe left/right to turn pages** (swipe left for the next page, swipe right for the previous page; right swipes below the pager row are handled by the app to go back a page and capture the system back gesture, while right swipes above the pager row still trigger the system back gesture so you can exit the app). Three-column and category layouts do not enable swipe paging. **Tool management via long press**: long press any tool on the home screen, category view, or favourites page to **pin** (up to 4 tools to the top), **favourite** (adds a quick access tile), or **hide** (hidden from home and categories, manageable under *Settings → Hidden tools*).

---

## Feature list

### 🧰 Everyday tools

| Tool | Description |
| --- | --- |
| Calculator | Four operations, parentheses, percent, square root, powers |
| Unit converter | 12 categories, 98 units, instant fully-local conversion (length / mass / temperature…) |
| Calendar | Month view; tap a date for lunar date, weekday and ISO week number; swipe between months |
| Daily quote | 1,000 uplifting one-liners (original + curated open-source corpus), favourites, no repeats in a row |
| Daily tidbit | One fixed tech fact per day, refreshed automatically at midnight; a "shuffle" button for one-off rerolls |
| On this day | 366 days of historical events, scrollable; only falls back to a tidbit when the day has no record |
| Time left | Countdown for this minute / hour / day / week / year, with a progress bar |
| Password generator | Length 8–32, pick your character sets, favourites |
| Morse code | Text to dots-and-dashes, auto playback, manual tapping |
| Quick QR code | Text / URL / Wi-Fi QR codes, favourite aliases, landscape Code128 barcode (≤20B ASCII), phone push |
| Waste sorting | 200+ item lookup, five categories |
| Kinship calculator | Chinese kinship chain calculator (within 6 hops), forward & reverse titles, gender toggle; same-sex and overlong chains show easter eggs |
| Date calculator | Days between two dates; age from a birthday as years + days and a 4-decimal approximation |
| Timezone converter | 230+ global cities (capitals & multi-timezone regions), 24h input, Chinese/pinyin/UTC search, automatic DST |
| Counter | Big number in the center, "+" above and "−" below; each tap fires one long vibration and steps ±1, negatives allowed |

### 📝 Notes & connectivity

| Tool | Description |
| --- | --- |
| Notebook | Create / edit / rename / share as QR code / delete, plus "Receive from phone" direct note push |
| Ledger | Log income and expenses, preview the daily balance, set a monthly budget and review spending by category |
| Habit tracker | Custom habits & daily targets, tap card +1, long press to edit, automatic daily rollover & streaks (up to 12 items) |
| Countdown | Countdown and anniversary dates, two-step date picker, stored locally |
| Scoreboard | Red-vs-blue scoreboard with a timer |
| TOTP | On-device TOTP codes with a countdown ring; batch import / edit / delete and sync from the phone plugin (details below) |

### 🎲 Fun stuff

| Tool | Description |
| --- | --- |
| Fluorescent stick | Full-screen single-colour loop, pausable, stays at max brightness |
| Red light | Red / warm orange / white / cool light at full brightness, lights up on entry |
| Color card | Enter a colour as HEX or RGB with a live preview in both formats; tap "View" for a full-screen look, tap the screen or swipe back to exit; max brightness and keep-screen-on can be enabled while viewing (remembered) |
| Desktop companion | A landscape desk clock with ten brightness levels, system brightness and a keep-awake option. Normal mode offers seconds or a watchface with the date, event countdown and battery level. Pomodoro mode defaults to four rounds of 25 minutes of focus and 5 minutes of rest. Each setting accepts 1–99. The countdown above the clock is orange during focus and blue during rest. The right column shows the phase and the current/total round (e.g. 专注中 1/4轮). The clock keeps running after the last rest. Hold for 1 second to exit (a short vibration confirms; system back gesture and back key are disabled, only hold-to-exit works). Starting again resets the timer to round one. On round-screen watches the exquisite layout and Pomodoro use a vertical stack and keep double-tap 90° rotation. The screen stays bright while it runs |
| Marquee | Text, size, speed and colour; scrolls horizontally in portrait, rotates 90° in landscape. Round-screen watches get a single "Play" entry (portrait playback); rotate the display by double-tapping once on the playback page |
| Lyrics | Local lyrics with auto-scroll in portrait and landscape, plus "transfer from phone" via Settings → Transfer from phone |
| Level | Dual-axis tilt dot with a crosshair, calibratable; four tiers (green / blue / orange / red) follow the tilt |
| Motion games | Accelerometer mini-games: Motion pistol (hold the screen sideways and steady to aim, flick to fire, 5-round magazine with optional reload) and Air basketball (flip your wrist palm-up and steady to prepare, throw up, automatic scoring); vibration feedback for ready and score, screen stays on while playing. Sensitivity has three levels (low/mid/high), set at the bottom of the game picker and remembered; it sets how strict the ready pose must be and how big a motion is needed to trigger |
| Cube timer | Motion-triggered timer: tap Ready with your hand flat, flip your wrist to start, lay it flat again to stop; millisecond precision, short vibration on Ready and long vibrations on start/stop; swipe up for the last 5 times and the average of the last 30 |
| Book of answers | A random answer, revealed with a fade |
| Wooden fish | Hand-drawn wooden fish with daily and total counters, auto-strike |
| Vibrator | Short / long / rhythmic patterns, adjustable interval |
| Metronome | Set BPM and time signature (none / 2/4 / 3/4 / 4/4 / 6/8); strong orange downbeat + weak blue offbeats, screen stays on |
| Display test | 12 solid colours for dead pixels and colour cast |
| CPS test | A dedicated "start" button, 5-second countdown and taps-per-second, no accidental restart after the result |
| Reaction test | 5-round random-delay reaction timer with Visual & Haptic blind-test modes and per-mode best averages |
| Tap tempo | Untimed: tap the screen along with the beat, live BPM from the last 8 intervals, freezes when you hit "stop"; tap feedback always uses weak strength (short vibration), not adjustable |
| What to eat | Random "eat" and "drink" suggestions |
| Random number | Adjustable range with a rolling draw |
| Light random | Dice (one or two), coin flip or random letter, revealed with a rolling animation |
| Number roll | Auto-incrementing counter, adjustable interval |

### 🖥 System information

| Tool | Description |
| --- | --- |
| System info | Model, OS, screen, device identifier, storage |
| Performance test | Object / array / math / sorting benchmark scores |
| Storage | Used / free / total as a ring chart |

---

## Highlights

### Ledger

| Budget & shortcuts | Amount preview | Transactions | Monthly breakdown |
| :---: | :---: | :---: | :---: |
| <img src="assets/screenshots/ledger-band10.png" width="150" alt="Budget & shortcuts" /> | <img src="assets/screenshots/ledger-band10-entry.png" width="150" alt="Amount preview" /> | <img src="assets/screenshots/ledger-band10-list.png" width="150" alt="Transactions" /> | <img src="assets/screenshots/ledger-band10-stats.png" width="150" alt="Monthly breakdown" /> |

Open 记账 under 记录查询. Tap a category, enter an amount in yuan and confirm. Tap 全部 for all 19 expense and 5 income categories. Long press a shortcut to replace or swap it. In 明细, tap an entry to edit the amount, category, date or note. Deletion takes two taps. 统计 shows monthly income, expenses, daily average spending, last month's spending and a breakdown by category.

Tap the top card to set a recurring monthly spending budget. Enter zero to turn it off. Each morning the remaining budget is divided across the days left in the month, including today. Today's purchases reduce that allowance. Income is tracked separately. Without a budget, the card shows today's spending. After 14 days it compares that figure with the previous 14 calendar days and offers a monthly estimate in the budget editor.

The ledger holds up to 1,000 entries locally. At capacity, it keeps existing entries and prompts you to free space. A manual full backup transfers the ledger, including notes, to your phone.

### 📌 Long Press Tool Management (Pin / Favourite / Hide)

Long press any tool in any layout to open the management menu:
- **Pin**: Pin up to 4 high-frequency tools to the top of the home screen (in category view, pinned tools are shown at the top while also retained in their categories);
- **Favourite**: Save favourite tools with no count limit; creates a quick "Favourites" tile on the home screen;
- **Hide**: Hide unused tools from the home screen and category lists; restore them at any time in *Settings → Hidden tools* (automatically unpins and unfavourites when hidden).

### 📱 Transfer from your phone

All phone-to-band receiving is unified in the band's **Settings → Transfer from phone** page: the phone decides which feature the incoming data belongs to, and the band stores it under the matching feature (lyrics, TOTP, QR favourites, notes, clipboard). The companion can wake the band and open this page automatically when launched.

In the **Android companion**, open Transfer → Lyrics. Pick NetEase Cloud Music or QQ Music, search by song or artist and tap a result to preview it. You can also choose a local `.lrc` or `.txt` file. When word timestamps are available, choose line, word or enhanced word timing. Open Settings → Transfer from phone on the band, then tap Import to band on your phone.

To set a background for a song already on the band, open **Album art** (专辑图片) at the top of the Lyrics screen. Search NetEase Cloud Music or QQ Music and tap a cover. Keep the band on Settings → Transfer from phone. On your phone, preview the gradient, pick a saved lyric and tap Apply gradient. Only the lyric name and three color stops are sent. Portrait, landscape and word mode share the same color.

On the band, choose More → Display mode → Word. A soft highlight sweeps from left to right across timed words, turning the strokes from gray to white. Lines with only a start time light up all at once, and plain text advances one line at a time at the default pace. Pause to scroll freely. Resume returns to the paused position.

The **AstroBox plugin** supports local LRC files.

1. Install the AstroBox plugin **BandBox辅助** on the phone (source lives in `plugin/bandbox-helper/`)
2. Leave the band on the receiving page (screen stays awake)
3. In the plugin, tap "Select LRC file" and pick a `.lrc`
4. The plugin auto-detects line-based LRC, regular per-word LRC and enhanced per-word LRC (ESLyric), strips timeline and metadata tags, restores plain text and sends it to the band when you tap "Send to band"
5. The band shows "Received: <song>" and the entry appears in the lyrics list

The connection state no longer relies on Vela's `getReadyState` (AstroBox is not an official companion app, so that status is unreliable): the phone plugin sends a `hello` heartbeat every 5 seconds and the band shows "Phone connected" as soon as it receives one. The band also sends `ping` probes answered with `pong` (on some firmwares the band→phone direction does not work, hence the phone heartbeat is authoritative). The plugin registers its message listener during `onUiRender` / `device-action`, so the `ready` message sent when the band enters the page is received and answered too.

The protocol is a custom `bandbox-lyrics` JSON string with three common fields (`app` / `v` / `type`). The band side lives in `src/utils/lyricsTransfer.js`, the plugin side in `plugin/bandbox-helper/src/protocol.js`, and each side has its own unit tests. The phone host wraps `interconnect-message` in an `{addr, pkgName, payloadText, payloadHex}` envelope, which the plugin unwraps before parsing. There is exactly one transport — BLE `interconnect` (`system.interconnect`) — with no LAN HTTP fallback. Long lyrics are chunked by UTF-8 byte count (3 bytes per Chinese character); the per-chunk body budget is 12 KB − 256 B envelope reserve − title bytes, and files containing extremely long single lines are rejected at import time.

### 🔐 TOTP codes

"TOTP" is the 30th built-in tool: the band generates TOTP codes on-device (M1 supports TOTP / SHA1 / 6 digits / 30 seconds, and the field model already reserves room for HOTP, SHA256/512, 8 digits and custom periods). It shares the same `bandbox-lyrics` BLE channel with the lyrics transfer (protocol `bandbox-otp`, demultiplexed by the `app` field, no interference).

**On the band**: live code plus remaining seconds in the list, a large code with a countdown ring on the detail page, Base32 entry through the built-in keyboard, and a settings page with a manual time offset (±300 s) and a warning about plaintext storage. otpauth URIs can be exported as QR codes readable by any standard authenticator app. Secrets are stored in the band's local KV and flushed immediately after every write.

**On the phone**: the plugin gains a "TOTP" tab (same plugin and same connection as lyrics sync, so there is no double-registration conflict):

1. "Pull" reads all accounts from the band
2. "Bulk paste" imports multiple `otpauth://` lines at once (handling `\/` and `&amp;` escapes and issuer prefixes), or you add/edit them one by one
3. Edits and deletions are staged locally in three states (baseline / local / deletedIds); tapping "Save changes" asks for confirmation and then pushes only the delta
4. The delta is chunked per account entry (≤ 12 KB each), the band confirms chunk by chunk, and local changes are kept for retry if an acknowledgement is lost
5. If the band clock is off by ≥ 5 seconds, the plugin suggests a one-tap correction (`set_offset`, which does not change the system time)

Protocol messages: `hello / ready / pong / list_accounts / accounts / sync_delta / set_offset / chunk / ack / err / progress`, implemented in `src/utils/otpProtocol.js` and `plugin/bandbox-helper/src/otpProtocol.js` (identical constants and behaviour). The algorithm core `otp.js` is byte-identical on both sides (SHA-256 checked) and passes the full RFC 4226/6238 vector set.

**Security note**: secrets are stored in plaintext in a local file on the band (Vela exposes no encrypted storage API). Do not treat the band as your only 2FA device — keep an offline backup of the otpauth text via "Export all" in the plugin. Time calibration is manual-offset plus phone-assisted hints only; there is no network time sync. It does not interoperate with the official WhistleO plugin/app (different package name and protocol envelope; only the data format is compatible).

---

## Install

### Option 1: AstroBox (recommended)

Search for **BandBox** in the **AstroBox** app and install it there; updates work the same way. The phone-side "BandBox Helper" plugin is **optional** — install it only if you want lyrics transfer or TOTP sync.

### Option 2: Install the `.rpk` manually

Grab a `.rpk` from the `release/` or `beta/` directory and install it over the top:

```bash
adb push BandBox.rpk /data/app/com.lkjhg.bandbox.rpk
adb shell pm install /data/app/com.lkjhg.bandbox.rpk
adb shell am start com.lkjhg.bandbox
```

> Never install with `rm -rf /data/app/<pkg>` plus `unzip`: AMS keeps a broken "file deleted, state still there" app around and `am start` then only shows a black screen. Use `pm install` to overwrite.

### Option 3: Build from source

```bash
npm install
npm run gate           # release gate: read-only static checks, blocks on failure
npm run build          # dev build: dist/*.debug.*.rpk
npm run build:jsc      # jsc bytecode, closer to a release build
```

`aiot-toolkit` is already in `devDependencies`. If you use the AIoT-IDE toolchain you can build from the IDE as well. The `pre*` hooks of `build` / `build:jsc` run the gate first; the rules are documented at the top of `tools/release-gate.mjs`. Release packages need your own signing certificate (`aiot release`); for development and simulator testing `npm run build` is enough.

---

## Build & packaging

The project has two packaging channels. They differ in versioning strategy, output directory **and packaging mode**:

| Channel | When to use | Packaging mode | `versionName` | `versionCode` | Output directory |
| --- | --- | --- | --- | --- | --- |
| **Beta** | Default when no special requirement | development (`aiot build`) | **unchanged by default** (bumped only on explicit request) | **+1** | `beta/BandBox-<version>-<versionCode>/` |
| **Release** | When you explicitly ask for a new release | production (`aiot release`) | **bumped** | **strictly increasing** | `release/BandBox-<version>/` |

- **A Beta is "the test build of the next version"**: a Beta is not a re-issue of the released version but a test package carrying the **next** version number — so a Beta's `versionName` may be higher than the current release (release 0.1.1, Beta 0.1.2, …). That is normal, not a versioning mistake.
- **But the version number is not bumped on every Beta**: by default only `versionCode` moves (+1) and `versionName` stays; `versionName` changes **only when a bump is explicitly requested** (`--ver <version>`). When it is bumped, `versionCode` still moves +1.

- Both modes produce the same contents: `.rpk` (jsc bytecode) + `BandBox辅助.abp` (plugin built from source) + `SHA256SUMS.txt` + `说明.md`.
- The release channel uses production mode: JS is minified/mangled, `.map` files are dropped, and the package is signed with the release certificate. Beta builds are not minified.
- **The `.debug.` / `.release.` segment in the rpk file name only marks the packaging mode — it is not the package name.** The package name is always `com.lkjhg.bandbox`.
- **No zip archive is produced anymore** — install the `.rpk` from the directory directly.
- **Branch × device group**: the `main` branch only builds non-round packages (band10 / pro336 / band9 / rw432), while `circle` only builds round-display packages (watch466 / watch466_41 / watch480). `--all-profiles` is filtered by the current branch, `circle` defaults to all three round packages when no profile is given, and selecting a profile from the other group fails immediately.
- **`versionCode` must strictly increase**: a release takes "highest code used by any built artifact + 1" (the script scans every git worktree); `--code <n>` overrides it. When assembling one release from both branches, pass `--code` to align the number. Distribution platforms order versions by (package name, versionCode) and reject a reused code as an older build; overwriting an installed app on the band has the same constraint.
- **Publishing to a distribution platform**: the platform only reads the version inside `manifest.json` and refuses to edit a signed package (any changed byte breaks the on-device signature check). Check the in-package version and the signature with `node tools/verify-rpk.mjs <rpk>` before uploading; the packaging script verifies every rpk it produces and aborts on mismatch.
- Commands:

  ```bash
  # Beta (default: main builds band10; circle builds all three round packages)
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --beta
  # Beta for every profile owned by the current branch (--all-profiles filters by main / circle)
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --beta --all-profiles
  # Beta with an explicit version bump (--ver bumps the version; versionCode still +1)
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --beta --ver 0.1.3
  # Release (release notes go in notes/<version>.md and are injected into 说明.md)
  NODE_OPTIONS="--require $PWD/tools/copyfile-shim.cjs" bash tools/make-release.sh --release <version> --notes notes/<version>.md --all-profiles
  ```

  The local `copyfile-shim.cjs` shim is required, otherwise `build:jsc` fails with `EPERM` from the sandbox's `copy_file_range`.
- The release certificate lives in `sign/release/` (preferred) or `sign/`; that directory is git-ignored. A release build **requires a self-signed release certificate whose CN equals the package name and whose subject carries all 7 fields required by the official cert generator** (`C` country / `ST` province / `L` locality / `O` organization / `OU` organizational unit / `CN` common name / `emailAddress`) — the build aborts if the certificate is missing, is the toolkit's built-in `CN=localhost` debug certificate, or is missing any of those fields (generate one with `bash tools/gen-release-cert.sh`; re-sign with the same key and an updated subject via `bash tools/gen-release-cert.sh --force`, which keeps the signing identity so existing installs can still be upgraded).
- The version number is synced in four places (`src/manifest.json`, `package.json`, the about page, the settings page) by the script, and gate rule R6 re-checks it.
- `npm run gate` (`tools/release-gate.mjs`) must pass before shipping.

The full conventions live in `AGENTS.md` and `beta/README.md` at the repository root.

---

## Repository layout

```
src/
├── manifest.json          57 routes, permissions and features
├── app.ux                 global KV / interconnect bootstrap
├── common/                hand-drawn icons and shared assets
├── components/
│   ├── BackBtn.ux         unified back button
│   └── Ring.ux            arc progress ring (native progress arc)
├── data/                  self-hosted datasets (apps/quotes/answers/food/history/waste/morse/colors/perf)
├── utils/                 kv / fs / docs / time / haptic / router / calc / inputResult / textInput / keyboardText / homeLayout
│                          interconnect (phone channel) / lyricsTransfer (lyrics protocol)
│                          otp / otpAccounts / otpProtocol (TOTP core and protocol, identical copies)
│                          otpStore (secret storage) / otpBridge (always-on receiver)
│                          marqueeState (cross-page marquee config)
└── pages/                 unified receiver lives at set/transfer (Settings → Transfer from phone), plus the input page and otp/ pages

plugin/
└── bandbox-helper/        AstroBox plugin (API level 4): pick & push LRC / sync TOTP accounts

assets/                    README artwork, screenshots and donation codes
```

---

## Performance

The toolchain bundles every page separately, which used to duplicate shared modules in every bundle. Shared modules now live on a global singleton (`src/global.js` + `src/utils/g.js`) and pages only import shims; the per-page 20-second timers were merged into one global clock (`src/utils/clock.js`).

| Metric | Before | After |
| --- | --- | --- |
| rpk size | 966,411 B | **648,685 B** (−32.9%) |
| Total raw bundle size | 8,712,032 B | 4,618,834 B (−47%) |
| router / file / kv copies | 59 / 37 / 23 | **1 / 1 / 1** |
| 20 s clock timers | 49 | **1** (stops itself when unsubscribed) |
| PNG assets | 102 files / 156,869 B | 52 files / 68,573 B (RGBA, anti-aliased edges preserved) |

You can reproduce the package size yourself: run `npm run build:jsc` and check `dist/*.rpk`. The other numbers in the table were measured with an internal toolchain that is not part of this repository.

---

## Known limitations

- Text input uses the bundled `Vela_input_method` component (MIT), supporting Chinese pinyin, English and digits. Short fields are typed inline; long text (notebook bodies, lyrics) is typed in a dedicated editor page.
- Lyrics play offline on the band. Online search runs in the Android companion. Lyrics and timing availability vary by platform and recording.
- "Transfer from phone" requires the Android companion or the AstroBox plugin *BandBox辅助*. Keep the Settings → Transfer from phone page open on the band during transfer.
- TOTP secrets are stored in plaintext (Vela has no encrypted storage API); use it for low-sensitivity accounts or as a backup second factor only. Time calibration relies on manual offset / phone hints, with no network time sync.
- Performance scores are relative reference values and depend on temperature, background tasks and the emulator.
- The fluorescent stick and marquee are driven by native `@keyframes` (full-frame software repaints); long-running bright pages warm the device. The animations live in `play.ux` / `textShow.ux` and can be moved back to a JS timer if a real device cannot hit the frame rate.
- In the simulator the quick app draws into 212×466 (the bottom 54 px are the system gesture bar). On a real Band, drawing can continue to about 500, but the bottom is the pill-shaped notch area and only suits narrow centred content.
- Cold start in the simulator takes about 10 seconds due to a Vela runtime debugger discovery timeout; real devices usually start faster.
- Simulator mouse/touch coordinates are offset from the picture by roughly 40 px, so automated screenshots need calibration; real touch is fine.
- The Vela simulator image renders text unreliably: after reinstalling, Chinese text may occasionally turn into tofu blocks or misalign. Restarting the simulator (clearing the font cache) fixes it. This is a simulator-side issue; real watches are unaffected.
- Only Xiaomi bands and REDMI Watch models are supported: one package for the 212 × 520 strip display (Band 10 / 10 NFC / 11 / 11 NFC), one for the 336 × 480 rectangular display (9 Pro / 10 Pro), one narrow package for the 192 × 490 capsule display (Band 9), and one square package for the 432 × 514 display (REDMI Watch 5 / 5 eSIM / 6, `rw432`), and three round ones: 466 × 466 @326 ppi (Watch S3 / S4 / S4 Sport, `watch466`), 466 × 466 @352 ppi (S4 41mm / S5 41mm, `watch466_41`, with a tighter safe area and larger targets because the panel is physically smaller) and 480 × 480 (S5 46mm, `watch480`). Not for phones or tablets. Band 9 ships with Beta since 0.1.2-269 (Vela 4; designWidth and bottom safe area still awaiting on-device calibration, see the release notes). Band 11 is supported since 0.1.2-271 and shares the standard package with Band 10. Band 9 Pro and REDMI Watch 5/6 are verified on the emulator so far; device-only items are flagged in the release notes.

---

## Contributing and credits

Issues, pull requests and plain patches are all welcome. Please run `npm run gate` first; changes that fail the gate will not be merged.

Thanks to the Xiaomi Vela platform, the AstroBox platform, the MiTtan community, and everyone in the open-source community who shared documentation and examples. None of this would exist without them.

---

## Sponsor

This project is free and open source. If you bought it anywhere, please request a refund and download it from the official channels. If you would like to buy the author a small coffee, it would be greatly appreciated — your name will be added to the sponsor list!

| WeChat | Alipay |
| :---: | :---: |
| <img src="assets/sponsor/wechat.png" width="220" alt="WeChat donation code" /> | <img src="assets/sponsor/alipay.png" width="220" alt="Alipay donation code" /> |

---

## License

- The source code of this project is released under the **MIT** license.
- Fonts come from the device system fonts (MiSans / MiLan Pro on Band 10/11); no font subset is bundled.
- The bundled input method component comes from [NEORUAA/Vela_input_method](https://github.com/NEORUAA/Vela_input_method) (MIT); see `src/components/InputMethod/LICENSE`. Thanks to that author for supporting Vela with an input method.
- Calculator scientific functions and key semantics referenced from [Open_Modular_Boardgame_Companion](https://github.com/MinimumBubble11/Open_Modular_Boardgame_Companion) (MIT, Copyright (c) 2025 MinimumBubble11); evaluation engine is developed independently for this project. Many thanks.
