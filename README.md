# 🛡️ KidGuard — Personal Android Parental Control System (`v1.4.0`)

A 100% free, self-hosted parental control system designed for **both your kids' Android phones and your own Android phone** (when they borrow yours) — with shared parent access for both mom and dad via Google Sign-In.

## What's Inside

| Folder / File | Purpose |
|---|---|
| `web/` | **Parent Web Dashboard** (`Web v1.4.0`) — control all family phones from any browser |
| `android/` | **KidGuard Android Agent** (`APK v1.4.0`) — background service, lock screen, app blocker, stopwatch & scheduler |
| `firebase/database.rules.json` | Firebase Realtime Database security rules (shared `family/` email whitelist) |
| `.github/workflows/build-apk.yml` | Builds `kidguard-agent.apk` automatically in the cloud via GitHub Actions |

---

## Features (`v1.4.0`)
- **Shared Family Dashboard & Google Sign-In:** Both parents can sign in on the web with their own personal Google accounts and manage all phones together in real time. Includes a 1-click **🔗 Copy Spouse Web Link** so your spouse never has to paste JSON config.
- **No Kid Email Needed:** Pair as many kids' phones and parent phones as you want using one shared Agent Email/Password + the same Pairing Code.
- **Two Device Modes:**
  - **🧒 Kid's Phone (Always Managed):** Schedules, app blocks, daily limits, and Settings protection stay active all day.
  - **👤 My Phone (Borrow / Kid Session Mode):** Rules stay **OFF** while you use your phone. Tap **Start 15m / 30m / 1h / Until Locked** (from your phone or remotely from any browser) when handing it to your kid, and unlock instantly with your **Parent PIN** when you take it back.
- **Phone Calls & WhatsApp While Locked:** Lock screen includes **`📞 Phone / Call`** and **`💬 WhatsApp`** buttons (toggleable per device in the dashboard). Tapping either hides the lock overlay so kids can call/message you, lets incoming calls through, ignores keyboard popups while typing, and **snaps the lock screen right back** the instant they leave Phone/WhatsApp for any other app.
- **Real-Time Screen Time Stopwatch & App Blocker:**
  - Syncs each phone's installed app list automatically to the dashboard.
  - Combines Android `UsageStats` with a **live foreground stopwatch** so per-app minute limits and total daily limits trigger on the exact minute (even on OEMs like Xiaomi/HyperOS that delay `UsageStats`).
  - Block specific apps completely (red toggle) or set per-app / total daily limits with explicit **Save** buttons.
- **Schedules & Pop-Up Warnings:** Supports weekday/weekend and overnight schedules (e.g., Bedtime `21:00 – 07:00`, cached locally to work offline) plus instant parent pop-up messages.
- **24/7 Background Reliability & Diagnostics:** Firebase `.info/connected` live auto-reconnect, Wi-Fi/4G network watcher, 15-minute Watchdog, swipe-away auto-restart, and live **Web/APK version badges + permission status warnings** on the dashboard.

---

## Step 1 — Push to Your Personal GitHub Account (Isolated from Company Git)

1. Create a new **Private** repository on your **personal GitHub** (e.g., `kidguard`).
2. Open PowerShell in this project folder and run:

```powershell
git init
# Repo-local identity & credential helper (does NOT modify global/company Git config)
git config user.name "Your Personal Name"
git config user.email "your-personal@email.com"
git config credential.helper manager
git config credential.useHttpPath true

git add .
git commit -m "Initial KidGuard setup"
git branch -M main
git remote add origin https://YOUR_USERNAME@github.com/YOUR_USERNAME/kidguard.git
git push -u origin main
```

---

## Step 2 — Download the Built APK from GitHub Actions

1. Open your GitHub repo → **Actions** tab → **Build KidGuard Android APK**.
2. Wait ~2–3 minutes for the green ✅ run.
3. Scroll to **Artifacts** at the bottom and download **`kidguard-agent-apk`**.
4. Unzip to get **`kidguard-agent.apk`** and transfer it to your Android phones.

> **Upgrading to a newer APK version:** Because GitHub Actions debug builds generate a fresh signing key each run, deactivate **Device Admin** for KidGuard (`Settings → Security/Privacy → Device admin apps`), uninstall the old KidGuard Agent, and install the new APK.

---

## Step 3 — Free Firebase Setup (Spark Plan, No Credit Card)

1. Open [Firebase Console](https://console.firebase.google.com) (personal Google account) → **Add project**.
2. **Enable Authentication:**
   - **Build → Authentication → Get started → Sign-in method**:
     - Enable **Email/Password** → Save.
     - Enable **Google** → Save.
   - Under **Authentication → Users**, click **Add user** to create one shared **Agent Email + Password** for your Android phones (e.g., `your-dev-email@gmail.com`).
     > **Important:** Keep that Agent Email purely for **Email/Password** on the Android phones — use your and your spouse's personal Gmails for **Sign in with Google** on the web (signing into Google with the same email as an unverified Email/Password account causes Firebase to remove its password login).
   - Under **Authentication → Settings → Authorized domains**, add your Netlify hostname (e.g., `your-site.netlify.app`).
3. **Create Realtime Database:**
   - **Build → Realtime Database → Create Database** (pick closest region, e.g., **Singapore `asia-southeast1`**, Locked mode).
   - Open the **Rules** tab, paste `firebase/database.rules.json` with your 3 lowercase emails (Agent Email + your Gmail + spouse's Gmail), and click **Publish**:
     ```json
     {
       "rules": {
         "family": {
           ".read": "auth != null && (auth.token.email == 'agent@gmail.com' || (auth.token.email == 'dad@gmail.com' && auth.token.email_verified == true) || (auth.token.email == 'mom@gmail.com' && auth.token.email_verified == true))",
           ".write": "auth != null && (auth.token.email == 'agent@gmail.com' || (auth.token.email == 'dad@gmail.com' && auth.token.email_verified == true) || (auth.token.email == 'mom@gmail.com' && auth.token.email_verified == true))"
         }
       }
     }
     ```
4. **Copy Web App Config:**
   - Click **⚙️ → Project settings → Your apps → `</>` (Web)** → Register app → copy the `firebaseConfig` object (make sure `databaseURL` is included).

---

## Step 4 — Host the Parent Web Dashboard (Free Auto-Deploy on Netlify)

1. Log into [Netlify](https://app.netlify.com) → **Add new site → Import an existing project → GitHub** → pick your private `kidguard` repo.
2. Choose **Configure manually**:
   - **Branch:** `main`
   - **Base directory:** *(blank)*
   - **Build command:** *(blank)*
   - **Publish directory:** `web`
3. Click **Deploy**. From now on, every push to `main` auto-updates your dashboard URL!
4. Open your Netlify URL:
   - Paste your `firebaseConfig` JSON once → click **Connect Firebase** *(optional: put your config in `web/firebase-config.js` in your private repo to skip this screen on all future devices)*.
   - Click **🔐 Sign in with Google** with your whitelisted personal Gmail.
   - Click **🔑 Parent PIN** and set your 4–8 digit unlock PIN (default `1234`).
   - Click **📱 Pair a Phone**:
     - Click **Copy Phone Pairing Code** for your Android phones.
     - Click **🔗 Copy Spouse Web Link** and send it to your spouse so their phone auto-connects straight to **Sign in with Google**.

---

## Step 5 — Install & Pair on Android Phones

1. **Install `kidguard-agent.apk`:**
   - If **Google Play Protect** shows *"Blocked by Play Protect"*, tap **More details → Install anyway** *(or temporarily turn off Play Protect scanning in Play Store → Profile → Play Protect → ⚙️, install the APK, then turn Play Protect back ON)*.
2. **Grant Permissions (Step 1 in the app):**
   - **First (Android 13/14/15 — Crucial!):** Tap **`🔓 0. Open App Info → Allow Restricted Settings`**, scroll to the bottom (or tap `⋮` top-right), and enable **Allow restricted settings**. This prevents "App was denied access" on Usage Access and unlocks Accessibility.
   - Tap and enable all 6 items:
     1. Notifications
     2. Display Over Other Apps (Lock Screen)
     3. Usage Access (Screen Time & Limits)
     4. Accessibility Service *(on phones with General / Vision / Hearing / Physical tabs, go to **General → Downloaded apps → KidGuard App & Screen Guard → ON**)*
     5. Device Admin (Remote Screen Lock & Uninstall Protection)
     6. Ignore Battery Optimizations
3. **Pair the Phone (Step 2 in the app):**
   - Paste the **Pairing Code** from the Web Dashboard.
   - Enter your shared **Agent Email & Password** (same on every phone — kids do not need emails).
   - Give the phone a clear **Device Name** (`Kid 1`, `Kid 2`, `Kid 3`, `Dad Phone`, `Mom Phone`).
   - Select **Kid's Phone (Always Managed)** or **My Phone (Borrow / Kid Session Mode)**.
   - Tap **Connect & Start Protection**.

---

## Recommended Usage & OEM Background Tips

### Best Setup per Device Type
- **🧒 Kid's Phone:** Use **Schedules** (e.g., Bedtime `21:00 – 07:00`), **Total Daily Screen Time Limit**, **Per-App Limits / Blocks**, and enable **Protect Android Settings**.
- **👤 My Phone (Borrow Mode):** Keep **Total Daily Screen Time Limit = `0`** (so your own daytime usage doesn't trigger it), toggle **Blocked** on work/banking/shopping apps you want off-limits during borrow time, and use **Kid Session (`15m / 30m / 1h / Until Locked`)**.

### Keep KidGuard Online 24/7 (Xiaomi / Samsung / Oppo / Vivo)
- **Xiaomi / Redmi / Poco (HyperOS / MIUI):** `Settings → Apps → Manage apps → KidGuard Agent` → turn ON **Background autostart**, set **Battery saver → No restrictions**, and lock KidGuard in Recent Apps (long-press → 🔒).
- **Samsung:** `Settings → Apps → KidGuard Agent → Battery → Unrestricted`.
- **Oppo / Realme / Vivo:** Enable **Auto-launch / Allow background activity**.
