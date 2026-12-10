# 🛡️ KidGuard — Personal Android Parental Control System

A free, self-controlled parental control system designed for **both your kid's Android phone and your own Android phone** (when they borrow yours).

## What's Inside

| Folder / File | Purpose |
|---|---|
| `web/` | **Parent Web Dashboard** — control phones from any browser (laptop, tablet, or phone) |
| `android/` | **KidGuard Android Agent (APK)** — background service, lock screen, app blocker, scheduler |
| `firebase/database.rules.json` | Firebase Realtime Database security rules (locks data strictly to your parent account) |
| `.github/workflows/build-apk.yml` | Builds `kidguard-agent.apk` automatically in the cloud via GitHub Actions |
| `.github/workflows/deploy-web.yml` | Optional GitHub Pages deployment for the web dashboard |

## Features
- **On-Demand Remote Lock & Unlock** (`Lock Now` turns off the screen + shows a PIN-locked shield).
- **Two Device Modes:**
  - **Kid's Phone (Always Managed):** Schedules, app blocks, and daily limits always run.
  - **My Phone (Borrow / Kid Session Mode):** Rules stay **OFF** while you use your phone. Start a **Kid Session** (`15m`, `30m`, `1h`, or `Until Locked`) from your phone or remotely from any browser. Unlock with your **Parent PIN** when you take it back.
- **Schedules:** Weekday/weekend & overnight schedules (e.g., Bedtime `21:00 – 07:00`), cached locally so they work even if offline.
- **App Blocker & Daily Limits:** Automatically syncs each phone's installed app list to the dashboard so you can block specific apps or set per-app / total daily minute limits.
- **Pop-up Messages:** Send instant reminders like *"Dinner in 5 mins!"*.
- **Emergency Calls Always Allowed:** The dialer is always accessible from the lock screen.

---

## Step 1 — Push to Your Personal GitHub Account (Safely Separate from Company Git)

You can use your **own personal GitHub account** without changing your company's global Git settings.

1. Log into your **personal GitHub** in a browser and create a new **Private** repository (e.g., `kidguard`).
2. Open PowerShell in this project folder and run:

```powershell
git init
# Set repo-local identity ONLY for this folder (does NOT touch your company global config)
git config user.name "Your Personal Name"
git config user.email "your-personal@email.com"

git add .
git commit -m "Initial KidGuard setup"
git branch -M main

# Use your personal GitHub username in the URL so Git asks for your personal login
git remote add origin https://YOUR_PERSONAL_USERNAME@github.com/YOUR_PERSONAL_USERNAME/kidguard.git
git push -u origin main
```

> **Tip:** If Windows tries to use your company GitHub credentials, either push using a Personal Access Token from your personal GitHub (`Settings → Developer settings → Personal access tokens`), or upload the repo files using GitHub Desktop logged into your personal account.

---

## Step 2 — Download Your Built APK from GitHub Actions

1. Open your personal repo on GitHub → click the **Actions** tab.
2. Click the **Build KidGuard Android APK** workflow run (it starts automatically on push; you can also click **Run workflow** manually).
3. Wait ~2–3 minutes until it turns green ✅.
4. Scroll to the bottom under **Artifacts** and download **`kidguard-agent-apk`**.
5. Unzip it to get **`kidguard-agent.apk`** and send it to your Android phones (via USB, Google Drive, Telegram/WhatsApp Saved Messages, etc.).

---

## Step 3 — Set Up Free Firebase Backend (5 Minutes, No Credit Card)

1. Go to [Firebase Console](https://console.firebase.google.com) (using your personal Google account) and click **Add project** (Spark Free Plan).
2. **Enable Authentication:**
   - Left menu → **Build → Authentication → Get started**.
   - Under **Sign-in method**, enable **Email/Password** → Save.
3. **Create Realtime Database:**
   - Left menu → **Build → Realtime Database → Create Database**.
   - Pick the region closest to you (e.g., **Singapore `asia-southeast1`**).
   - Start in **Locked mode**.
   - Open the **Rules** tab, paste the contents of `firebase/database.rules.json`, and click **Publish**:
     ```json
     {
       "rules": {
         "users": {
           "$uid": {
             ".read": "auth != null && auth.uid == $uid",
             ".write": "auth != null && auth.uid == $uid"
           }
         }
       }
     }
     ```
4. **Get Your Web App Config:**
   - Click the ⚙️ gear icon → **Project settings** → scroll to **Your apps** → click the **`</>` (Web)** icon.
   - Name it `KidGuard Web` → Register app.
   - Copy the `firebaseConfig` block (`apiKey`, `authDomain`, `databaseURL`, `projectId`, `appId`).
   - *(Make sure `databaseURL` is included — if it wasn't shown yet, copy the URL from the top of your Realtime Database Data tab.)*

---

## Step 4 — Open or Host the Parent Web Dashboard (Free)

Choose whichever is easiest for you:

- **Option A — Netlify Drop / Cloudflare Pages (Easiest free private URL, works from any phone/laptop):**
  1. Go to [app.netlify.com/drop](https://app.netlify.com/drop).
  2. Drag and drop the **`web`** folder from this project.
  3. Bookmark the URL (or "Add to Home Screen" on your phone!).
- **Option B — Open Locally on Your Laptop:**
  - Serve `web/` with any simple local server (or use VS Code Live Server). *(Note: Firebase Auth requires `http://localhost` or `https://`, not `file://`.)*
- **Option C — GitHub Pages (Free for Public repos):**
  - Since no passwords or Firebase keys are committed to Git, you can enable **Settings → Pages → Source: GitHub Actions** if your repo is public.

### First-Time Dashboard Login
1. Open your Web Dashboard URL.
2. Paste your `firebaseConfig` from Step 3 → click **Connect Firebase**.
3. Click **Create New Parent Account** with your email & password.
4. Click **🔑 Parent PIN** at the top and set your 4–8 digit unlock PIN (default is `1234`).
5. Click **📱 Pair a Phone** and copy the **Pairing Code**.

---

## Step 5 — Install & Pair on Your Android Phones

1. Install **`kidguard-agent.apk`** on the phone (allow "Install unknown apps" when prompted).
2. Open **KidGuard Agent** and grant all **6 permissions** in Step 1:
   - Notifications
   - Display Over Other Apps
   - Usage Access
   - Accessibility Service *(see Android 13/14/15 note below!)*
   - Device Admin
   - Ignore Battery Optimizations
3. **Important Android 13/14/15 Tip for Accessibility:**
   - Because this is a sideloaded personal APK, Android may show *"Restricted setting"* when you try to enable Accessibility.
   - To unlock it: open **Android Settings → Apps → KidGuard Agent → tap the 3-dot menu (⋮) in the top-right corner → Allow restricted settings** (confirm with your phone fingerprint/PIN). Then go back and turn on **KidGuard App & Screen Guard** in Accessibility!
4. Under **Step 2 — Pair with Parent Web Dashboard**:
   - Paste the **Pairing Code** copied from your Web Dashboard.
   - Enter the same **Parent Email & Password**.
   - Name the device (e.g., `Kid's Phone` or `Dad's Phone`).
   - Pick the right mode:
     - On your kid's phone → **Kid's Phone (Always Managed)**
     - On your own phone → **My Phone (Borrow / Kid Session Mode)**
   - Tap **Connect & Start Protection**.

Within seconds, both phones will appear on your Web Dashboard!

---

## OEM Background Reliability Tips (Samsung / Xiaomi / Oppo / Vivo)
Some Android brands aggressively stop background apps. To keep KidGuard online reliably:
- **Samsung:** Settings → Apps → KidGuard Agent → Battery → **Unrestricted**.
- **Xiaomi / Redmi / Poco:** Settings → Apps → KidGuard Agent → enable **Autostart** and set Battery Saver to **No restrictions**.
- **Oppo / Realme / Vivo:** Enable **Auto-launch / Allow background activity** for KidGuard Agent.
