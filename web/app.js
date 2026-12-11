import { initializeApp, getApps } from "https://www.gstatic.com/firebasejs/10.14.1/firebase-app.js";
import {
  getAuth,
  GoogleAuthProvider,
  signInWithPopup,
  signInWithRedirect,
  onAuthStateChanged,
  signInWithEmailAndPassword,
  createUserWithEmailAndPassword,
  signOut
} from "https://www.gstatic.com/firebasejs/10.14.1/firebase-auth.js";
import {
  getDatabase,
  ref,
  onValue,
  set,
  update,
  remove,
  push
} from "https://www.gstatic.com/firebasejs/10.14.1/firebase-database.js";

const CONFIG_STORAGE_KEY = "kidguard_firebase_config_v1";
const DAY_LABELS = { 1: "Mon", 2: "Tue", 3: "Wed", 4: "Thu", 5: "Fri", 6: "Sat", 7: "Sun" };

let firebaseConfig = null;
let auth = null;
let db = null;
let currentUser = null;
let devicesData = {};
let selectedDeviceId = null;
let currentPin = "1234";
let activeTab = "schedules";
let unsubDevices = null;
let unsubPin = null;
let sessionTimerInterval = null;

// DOM helpers
const $ = (id) => document.getElementById(id);

function showToast(msg) {
  const el = $("toast");
  el.textContent = msg;
  el.classList.remove("hidden");
  clearTimeout(showToast._t);
  showToast._t = setTimeout(() => el.classList.add("hidden"), 2800);
}

function showScreen(name) {
  $("setupScreen").classList.toggle("hidden", name !== "setup");
  $("authScreen").classList.toggle("hidden", name !== "auth");
  $("dashboardScreen").classList.toggle("hidden", name !== "dashboard");
}

function sanitizeKey(pkg) {
  return pkg.replace(/[.#$\[\]\/]/g, "_");
}

function parseFirebaseConfig(raw) {
  const trimmed = raw.trim();
  // Try pure JSON first
  try {
    return validateConfig(JSON.parse(trimmed));
  } catch (_) {}

  // Safely extract key/value pairs directly (avoids breaking on https:// inside URLs)
  const extracted = {};
  const re = /["']?(apiKey|authDomain|databaseURL|projectId|appId)["']?\s*:\s*["']([^"']+)["']/g;
  let m;
  while ((m = re.exec(trimmed)) !== null) {
    extracted[m[1]] = m[2].trim();
  }
  if (!Object.keys(extracted).length) {
    throw new Error("Could not find a Firebase config object { ... }.");
  }
  return validateConfig(extracted);
}

function validateConfig(cfg) {
  const required = ["apiKey", "databaseURL", "projectId", "appId"];
  const missing = required.filter((k) => !cfg[k]);
  if (missing.length) {
    throw new Error(
      `Missing required field(s): ${missing.join(", ")}. Make sure Realtime Database is created so databaseURL is included.`
    );
  }
  return {
    apiKey: cfg.apiKey,
    authDomain: cfg.authDomain || `${cfg.projectId}.firebaseapp.com`,
    databaseURL: cfg.databaseURL,
    projectId: cfg.projectId,
    appId: cfg.appId
  };
}

function loadSavedConfig() {
  // Support 1-click Family Dashboard Invite Link (#cfg=<base64>)
  if (window.location.hash && window.location.hash.startsWith("#cfg=")) {
    try {
      const encoded = window.location.hash.slice(5);
      const parsed = validateConfig(JSON.parse(atob(encoded)));
      localStorage.setItem(CONFIG_STORAGE_KEY, JSON.stringify(parsed));
      history.replaceState(null, "", window.location.pathname + window.location.search);
      return parsed;
    } catch (_) {}
  }
  if (window.KIDGUARD_FIREBASE_CONFIG) {
    return validateConfig(window.KIDGUARD_FIREBASE_CONFIG);
  }
  const raw = localStorage.getItem(CONFIG_STORAGE_KEY);
  if (!raw) return null;
  try {
    return validateConfig(JSON.parse(raw));
  } catch {
    return null;
  }
}

function initFirebase(cfg) {
  firebaseConfig = cfg;
  const app = getApps().length ? getApps()[0] : initializeApp(cfg);
  auth = getAuth(app);
  db = getDatabase(app);

  onAuthStateChanged(auth, (user) => {
    currentUser = user;
    if (user) {
      $("userEmailPill").textContent = user.email || user.uid;
      showScreen("dashboard");
      subscribeUserData();
    } else {
      cleanupListeners();
      showScreen("auth");
    }
  });
}

function cleanupListeners() {
  if (unsubDevices) { unsubDevices(); unsubDevices = null; }
  if (unsubPin) { unsubPin(); unsubPin = null; }
  clearInterval(sessionTimerInterval);
  devicesData = {};
  selectedDeviceId = null;
}

function subscribeUserData() {
  cleanupListeners();

  const pinRef = ref(db, "family/settings/parentPin");
  unsubPin = onValue(
    pinRef,
    (snap) => {
      currentPin = snap.val() || "1234";
      $("parentPinInput").value = currentPin;
    },
    (err) => {
      if (err && String(err.message || "").toLowerCase().includes("permission")) {
        showToast("Access denied: add this email to Firebase Realtime Database Rules.");
      }
    }
  );

  const devRef = ref(db, "family/devices");
  unsubDevices = onValue(
    devRef,
    (snap) => {
      devicesData = snap.val() || {};
      const ids = Object.keys(devicesData);
      if (!selectedDeviceId || !devicesData[selectedDeviceId]) {
        selectedDeviceId = ids[0] || null;
      }
      renderDeviceList();
      renderSelectedDevice();
    },
    (err) => {
      if (err && String(err.message || "").toLowerCase().includes("permission")) {
        $("noDeviceSelected").innerHTML = `
          <h3>🔒 Email Not Whitelisted Yet</h3>
          <p style="margin-top:8px;">
            Signed in as <strong>${escapeHtml(currentUser?.email || "")}</strong>,
            which is not listed in your Firebase Realtime Database Rules yet.<br />
            Add this email in <strong>Firebase Console → Realtime Database → Rules</strong> and refresh.
          </p>
        `;
        $("noDeviceSelected").classList.remove("hidden");
        $("deviceDetail").classList.add("hidden");
      }
    }
  );

  sessionTimerInterval = setInterval(() => {
    if (selectedDeviceId && devicesData[selectedDeviceId]) {
      updateSessionBannerText(devicesData[selectedDeviceId]);
    }
  }, 1000);
}

function isDeviceOnline(info) {
  if (!info) return false;
  const lastSeen = Number(info.lastSeen || 0);
  const recent = Date.now() - lastSeen < 5 * 60 * 1000; // seen within 5 min
  return Boolean(info.online) && recent;
}

function formatRelativeTime(ts) {
  if (!ts) return "Never";
  const diff = Math.max(0, Math.floor((Date.now() - ts) / 1000));
  if (diff < 60) return `${diff}s ago`;
  if (diff < 3600) return `${Math.floor(diff / 60)}m ago`;
  if (diff < 86400) return `${Math.floor(diff / 3600)}h ago`;
  return new Date(ts).toLocaleDateString();
}

function formatMinutes(mins) {
  const m = Math.max(0, Math.round(Number(mins || 0)));
  if (m < 60) return `${m}m`;
  const h = Math.floor(m / 60);
  const rem = m % 60;
  return rem ? `${h}h ${rem}m` : `${h}h`;
}

function renderDeviceList() {
  const container = $("deviceList");
  const ids = Object.keys(devicesData);
  if (!ids.length) {
    container.innerHTML = `<div class="card empty-state" style="padding:20px;">No devices paired yet.</div>`;
    return;
  }

  container.innerHTML = ids.map((id) => {
    const dev = devicesData[id] || {};
    const info = dev.info || {};
    const cmd = dev.commands || {};
    const online = isDeviceOnline(info);
    const locked = info.lockState === "locked" || cmd.manualLocked;
    const isParent = (info.mode || "kid") === "parent";
    const sessionActive = isParent && cmd.kidSessionActive;

    return `
      <div class="device-card ${id === selectedDeviceId ? "active" : ""}" data-device-id="${id}">
        <div class="device-header">
          <div class="device-name">
            <span class="dot ${online ? "dot-online" : "dot-offline"}"></span>
            <span>${escapeHtml(info.name || id)}</span>
          </div>
          <span class="badge ${locked ? "badge-locked" : sessionActive ? "badge-session" : "badge-unlocked"}">
            ${locked ? "🔒 Locked" : sessionActive ? "👶 Session" : "🔓 Active"}
          </span>
        </div>
        <div class="device-meta">
          <span>${isParent ? "👤 My Phone" : "🧒 Kid Phone"}</span>
          <span>•</span>
          <span>⏱ ${formatMinutes(info.todayTotalMinutes)}</span>
          ${info.battery != null ? `<span>• 🔋 ${info.battery}%</span>` : ""}
        </div>
      </div>
    `;
  }).join("");

  container.querySelectorAll(".device-card").forEach((el) => {
    el.addEventListener("click", () => {
      selectedDeviceId = el.dataset.deviceId;
      renderDeviceList();
      renderSelectedDevice();
    });
  });
}

function renderSelectedDevice() {
  if (!selectedDeviceId || !devicesData[selectedDeviceId]) {
    $("noDeviceSelected").classList.remove("hidden");
    $("deviceDetail").classList.add("hidden");
    return;
  }

  $("noDeviceSelected").classList.add("hidden");
  $("deviceDetail").classList.remove("hidden");

  const dev = devicesData[selectedDeviceId] || {};
  const info = dev.info || {};
  const cmd = dev.commands || {};
  const online = isDeviceOnline(info);
  const mode = info.mode || "kid";
  const isLocked = info.lockState === "locked" || Boolean(cmd.manualLocked);

  $("detailOnlineDot").className = `dot ${online ? "dot-online" : "dot-offline"}`;
  $("detailName").textContent = info.name || selectedDeviceId;
  const diagParts = [info.model || "Android Device"];
  if (info.appVersion) diagParts.push(`APK v${info.appVersion}`);
  if (info.permAccessibility === false) diagParts.push("⚠️ Accessibility OFF");
  if (info.permUsage === false) diagParts.push("⚠️ Usage Access OFF");
  if (info.permOverlay === false) diagParts.push("⚠️ Overlay OFF");
  if (Number(cmd.overrideUntil || 0) > Date.now()) {
    const gMin = Math.ceil((Number(cmd.overrideUntil) - Date.now()) / 60000);
    diagParts.push(`⏱ Grace ${gMin}m`);
  }
  if (info.lockReason) diagParts.push(info.lockReason);
  $("detailModel").textContent = diagParts.join(" • ");
  $("detailModeBadge").textContent = mode === "parent" ? "👤 My Phone (Borrow Mode)" : "🧒 Kid Phone";

  const lockBadge = $("detailLockBadge");
  lockBadge.className = `badge ${isLocked ? "badge-locked" : "badge-unlocked"}`;
  lockBadge.textContent = isLocked ? "🔒 Locked" : "🔓 Unlocked";

  $("statCurrentApp").textContent = info.currentAppLabel || info.currentApp || "—";
  $("statScreenTime").textContent = formatMinutes(info.todayTotalMinutes);
  $("statBattery").textContent = info.battery != null ? `${info.battery}%` : "—";
  $("statLastSeen").textContent = formatRelativeTime(info.lastSeen);

  // Parent Borrow Mode box
  const parentBox = $("parentSessionBox");
  parentBox.classList.toggle("hidden", mode !== "parent");
  if (mode === "parent") {
    updateSessionBannerText(dev);
  }

  // Settings tab values
  $("renameDeviceInput").value = info.name || "";
  $("deviceModeSelect").value = mode;
  $("dailyTotalLimitInput").value = Number(cmd.dailyTotalLimitMinutes || 0);
  $("protectSettingsToggle").checked = Boolean(cmd.protectSettings);
  $("allowCallsToggle").checked = cmd.allowCallsWhileLocked !== false;
  $("allowWhatsAppToggle").checked = cmd.allowWhatsAppWhileLocked !== false;

  renderSchedules(dev.schedules || {});
  renderApps(dev.installedApps || {}, dev.appRules || {});
}

function updateSessionBannerText(dev) {
  const cmd = dev.commands || {};
  const endBtn = $("endSessionBtn");
  const statusText = $("sessionStatusText");
  if (!cmd.kidSessionActive) {
    endBtn.classList.add("hidden");
    statusText.textContent =
      "Standby mode: rules are OFF while you use your phone. Start a Kid Session when handing it to your kid.";
    return;
  }

  endBtn.classList.remove("hidden");
  const endsAt = Number(cmd.kidSessionEndsAt || 0);
  if (endsAt > 0) {
    const remMs = endsAt - Date.now();
    if (remMs > 0) {
      const mins = Math.floor(remMs / 60000);
      const secs = Math.floor((remMs % 60000) / 1000);
      statusText.textContent = `Kid Session ACTIVE — auto-locks in ${mins}m ${secs}s. Blocked apps & limits are currently enforced.`;
    } else {
      statusText.textContent = "Kid Session timer expired — phone is locked until you unlock or end the session.";
    }
  } else {
    statusText.textContent = "Kid Session ACTIVE (until you lock or end it). Blocked apps & limits are currently enforced.";
  }
}

function renderSchedules(schedulesObj) {
  const list = $("scheduleList");
  const entries = Object.entries(schedulesObj);
  if (!entries.length) {
    list.innerHTML = `<div class="empty-state" style="padding:20px;">No schedules yet. Add a bedtime or homework lock window above.</div>`;
    return;
  }

  list.innerHTML = entries.map(([schedId, s]) => {
    const days = Array.isArray(s.days) ? s.days.map((d) => DAY_LABELS[d] || d).join(", ") : "Every day";
    return `
      <div class="list-item">
        <div class="app-info">
          <div class="app-title">${escapeHtml(s.name || "Schedule")}</div>
          <div class="app-sub">🕒 ${escapeHtml(s.startTime)} → ${escapeHtml(s.endTime)} • ${days}</div>
        </div>
        <div class="app-controls">
          <label class="switch">
            <input type="checkbox" data-toggle-sched="${schedId}" ${s.enabled ? "checked" : ""} />
            <span class="slider"></span>
          </label>
          <button class="btn btn-sm btn-danger" data-delete-sched="${schedId}">Delete</button>
        </div>
      </div>
    `;
  }).join("");

  list.querySelectorAll("[data-toggle-sched]").forEach((input) => {
    input.addEventListener("change", async () => {
      const sid = input.dataset.toggleSched;
      await update(ref(db, `family/devices/${selectedDeviceId}/schedules/${sid}`), {
        enabled: input.checked
      });
      showToast(input.checked ? "Schedule enabled" : "Schedule paused");
    });
  });

  list.querySelectorAll("[data-delete-sched]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const sid = btn.dataset.deleteSched;
      await remove(ref(db, `family/devices/${selectedDeviceId}/schedules/${sid}`));
      showToast("Schedule deleted");
    });
  });
}

function renderApps(installedObj, rulesObj, force = false) {
  const list = $("appsList");
  // Avoid wiping an app limit input while the user is actively typing in it during a live heartbeat
  if (!force && document.activeElement && list.contains(document.activeElement) && document.activeElement.tagName === "INPUT") {
    return;
  }
  const search = ($("appSearchInput").value || "").trim().toLowerCase();
  const filter = $("appFilterSelect").value;

  const merged = new Map();
  Object.entries(installedObj).forEach(([key, app]) => {
    merged.set(key, {
      key,
      packageName: app.packageName || key,
      label: app.label || app.packageName || key,
      todayMinutes: Number(app.todayMinutes || 0),
      blocked: Boolean(rulesObj[key]?.blocked),
      dailyLimitMinutes: Number(rulesObj[key]?.dailyLimitMinutes || 0)
    });
  });
  Object.entries(rulesObj).forEach(([key, rule]) => {
    if (!merged.has(key)) {
      merged.set(key, {
        key,
        packageName: rule.packageName || key,
        label: rule.packageName || key,
        todayMinutes: 0,
        blocked: Boolean(rule.blocked),
        dailyLimitMinutes: Number(rule.dailyLimitMinutes || 0)
      });
    }
  });

  let apps = Array.from(merged.values());
  if (search) {
    apps = apps.filter(
      (a) => a.label.toLowerCase().includes(search) || a.packageName.toLowerCase().includes(search)
    );
  }
  if (filter === "restricted") {
    apps = apps.filter((a) => a.blocked || a.dailyLimitMinutes > 0);
  } else if (filter === "used") {
    apps = apps.filter((a) => a.todayMinutes > 0);
  }

  apps.sort((a, b) => {
    if (a.blocked !== b.blocked) return a.blocked ? -1 : 1;
    if (b.todayMinutes !== a.todayMinutes) return b.todayMinutes - a.todayMinutes;
    return a.label.localeCompare(b.label);
  });

  if (!apps.length) {
    list.innerHTML = `<div class="empty-state" style="padding:20px;">No matching apps found. Once the Android agent connects, its installed apps appear here automatically.</div>`;
    return;
  }

  list.innerHTML = apps.map((app) => `
    <div class="list-item">
      <div class="app-info">
        <div class="app-title">
          ${escapeHtml(app.label)}
          ${app.blocked ? '<span class="badge badge-locked" style="margin-left:6px;">Blocked</span>' : ""}
          ${app.dailyLimitMinutes > 0 ? `<span class="badge badge-session" style="margin-left:6px;">Limit: ${app.dailyLimitMinutes}m</span>` : ""}
        </div>
        <div class="app-sub">${escapeHtml(app.packageName)} • Used today: <strong>${formatMinutes(app.todayMinutes)}</strong></div>
      </div>
      <div class="app-controls">
        <input
          type="number"
          min="0"
          max="1440"
          class="limit-input"
          value="${app.dailyLimitMinutes}"
          title="Daily limit in minutes (0 = no limit)"
          data-app-limit="${app.key}"
          data-app-pkg="${escapeHtml(app.packageName)}"
        />
        <span class="app-sub">min</span>
        <button
          type="button"
          class="btn btn-sm btn-primary"
          data-save-app-limit="${app.key}"
          data-app-pkg="${escapeHtml(app.packageName)}"
        >Save</button>
        <label class="switch danger" title="Block app completely">
          <input
            type="checkbox"
            data-app-block="${app.key}"
            data-app-pkg="${escapeHtml(app.packageName)}"
            ${app.blocked ? "checked" : ""}
          />
          <span class="slider"></span>
        </label>
      </div>
    </div>
  `).join("");

  list.querySelectorAll("[data-app-block]").forEach((input) => {
    input.addEventListener("change", async () => {
      const key = input.dataset.appBlock;
      const pkg = input.dataset.appPkg;
      await update(ref(db, `family/devices/${selectedDeviceId}/appRules/${key}`), {
        packageName: pkg,
        blocked: input.checked
      });
      showToast(input.checked ? "App blocked" : "App unblocked");
    });
  });

  const saveAppLimit = async (key, pkg, minsVal) => {
    const mins = Math.max(0, parseInt(minsVal || "0", 10));
    await update(ref(db, `family/devices/${selectedDeviceId}/appRules/${key}`), {
      packageName: pkg,
      dailyLimitMinutes: mins
    });
    await update(deviceCmdRef(), { overrideUntil: 0 });
    showToast(mins > 0 ? `Daily limit saved: ${mins} min` : "App limit removed");
  };

  list.querySelectorAll("[data-save-app-limit]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const key = btn.dataset.saveAppLimit;
      const pkg = btn.dataset.appPkg;
      const input = list.querySelector(`[data-app-limit="${key}"]`);
      await saveAppLimit(key, pkg, input ? input.value : "0");
    });
  });

  list.querySelectorAll("[data-app-limit]").forEach((input) => {
    input.addEventListener("keydown", async (e) => {
      if (e.key === "Enter") {
        e.preventDefault();
        input.blur();
        await saveAppLimit(input.dataset.appLimit, input.dataset.appPkg, input.value);
      }
    });
  });
}

function escapeHtml(str) {
  return String(str)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

function deviceCmdRef() {
  return ref(db, `family/devices/${selectedDeviceId}/commands`);
}

function deviceInfoRef() {
  return ref(db, `family/devices/${selectedDeviceId}/info`);
}

// Event Wiring
function bindUIEvents() {
  $("saveConfigBtn").addEventListener("click", () => {
    $("setupError").classList.add("hidden");
    try {
      const cfg = parseFirebaseConfig($("firebaseConfigInput").value);
      localStorage.setItem(CONFIG_STORAGE_KEY, JSON.stringify(cfg));
      window.location.reload();
    } catch (err) {
      $("setupError").textContent = err.message;
      $("setupError").classList.remove("hidden");
    }
  });

  $("changeConfigFromAuthBtn").addEventListener("click", () => {
    localStorage.removeItem(CONFIG_STORAGE_KEY);
    showScreen("setup");
  });

  $("googleSignInBtn").addEventListener("click", async () => {
    $("authError").classList.add("hidden");
    const provider = new GoogleAuthProvider();
    provider.setCustomParameters({ prompt: "select_account" });
    try {
      await signInWithPopup(auth, provider);
    } catch (err) {
      if (err?.code === "auth/popup-blocked" || err?.code === "auth/operation-not-supported-in-this-environment") {
        await signInWithRedirect(auth, provider);
      } else {
        $("authError").textContent = err.message;
        $("authError").classList.remove("hidden");
      }
    }
  });

  $("authForm").addEventListener("submit", async (e) => {
    e.preventDefault();
    $("authError").classList.add("hidden");
    try {
      await signInWithEmailAndPassword(auth, $("emailInput").value.trim(), $("passwordInput").value);
    } catch (err) {
      $("authError").textContent = err.message;
      $("authError").classList.remove("hidden");
    }
  });

  $("signUpBtn").addEventListener("click", async () => {
    $("authError").classList.add("hidden");
    const email = $("emailInput").value.trim();
    const pass = $("passwordInput").value;
    if (!email || pass.length < 6) {
      $("authError").textContent = "Enter an email and a password of at least 6 characters.";
      $("authError").classList.remove("hidden");
      return;
    }
    try {
      await createUserWithEmailAndPassword(auth, email, pass);
      showToast("Parent account created!");
    } catch (err) {
      $("authError").textContent = err.message;
      $("authError").classList.remove("hidden");
    }
  });

  $("signOutBtn").addEventListener("click", () => signOut(auth));

  // Tabs
  document.querySelectorAll(".tab-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      activeTab = btn.dataset.tab;
      document.querySelectorAll(".tab-btn").forEach((b) => b.classList.toggle("active", b === btn));
      ["schedules", "apps", "settings"].forEach((t) => {
        $(`tab-${t}`).classList.toggle("hidden", t !== activeTab);
      });
    });
  });

  // Lock / Unlock / Extend
  $("lockNowBtn").addEventListener("click", async () => {
    if (!selectedDeviceId) return;
    await update(deviceCmdRef(), {
      manualLocked: true,
      lockTriggerAt: Date.now(),
      overrideUntil: 0
    });
    showToast("Lock command sent!");
  });

  $("unlockNowBtn").addEventListener("click", async () => {
    if (!selectedDeviceId) return;
    const dev = devicesData[selectedDeviceId] || {};
    const isParent = (dev.info?.mode || "kid") === "parent";
    if (isParent) {
      await update(deviceCmdRef(), {
        manualLocked: false,
        kidSessionActive: false,
        kidSessionEndsAt: 0,
        kidSessionExpiredLock: false,
        overrideUntil: 0
      });
      showToast("Unlocked & returned to Parent Mode");
    } else {
      await update(deviceCmdRef(), {
        manualLocked: false,
        kidSessionExpiredLock: false,
        overrideUntil: Date.now() + 15 * 60 * 1000
      });
      showToast("Unlocked (15m schedule/limit grace window)");
    }
  });

  $("extend15Btn").addEventListener("click", async () => {
    if (!selectedDeviceId) return;
    const dev = devicesData[selectedDeviceId] || {};
    const cmd = dev.commands || {};
    const mode = dev.info?.mode || "kid";

    if (mode === "parent" && cmd.kidSessionActive) {
      const base = Math.max(Date.now(), Number(cmd.kidSessionEndsAt || Date.now()));
      await update(deviceCmdRef(), {
        manualLocked: false,
        kidSessionExpiredLock: false,
        kidSessionEndsAt: base + 15 * 60 * 1000
      });
      showToast("Extended Kid Session by +15 min");
    } else {
      const base = Math.max(Date.now(), Number(cmd.overrideUntil || Date.now()));
      await update(deviceCmdRef(), {
        manualLocked: false,
        overrideUntil: base + 15 * 60 * 1000
      });
      showToast("Granted +15 min extra time");
    }
  });

  // Kid Session buttons (for Parent Phone)
  document.querySelectorAll("[data-session-min]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      if (!selectedDeviceId) return;
      const mins = parseInt(btn.dataset.sessionMin, 10);
      const now = Date.now();
      await update(deviceCmdRef(), {
        kidSessionActive: true,
        kidSessionEndsAt: mins > 0 ? now + mins * 60 * 1000 : 0,
        kidSessionExpiredLock: false,
        sessionStartedAt: now,
        overrideUntil: 0,
        manualLocked: false
      });
      showToast(mins > 0 ? `Kid Session started (${mins} min)` : "Kid Session started (until locked)");
    });
  });

  $("endSessionBtn").addEventListener("click", async () => {
    if (!selectedDeviceId) return;
    await update(deviceCmdRef(), {
      kidSessionActive: false,
      kidSessionEndsAt: 0,
      kidSessionExpiredLock: false,
      manualLocked: false
    });
    showToast("Kid Session ended — phone returned to Parent Mode");
  });

  // Pop-up message
  $("sendAlertBtn").addEventListener("click", async () => {
    const msg = $("alertMessageInput").value.trim();
    if (!msg || !selectedDeviceId) return;
    await update(deviceCmdRef(), {
      alertMessage: msg,
      alertAt: Date.now()
    });
    $("alertMessageInput").value = "";
    showToast("Message sent to phone!");
  });

  // Schedule day chips
  $("schedDays").querySelectorAll(".day-chip").forEach((chip) => {
    chip.addEventListener("click", () => chip.classList.toggle("selected"));
  });

  $("addScheduleBtn").addEventListener("click", async () => {
    if (!selectedDeviceId) return;
    const name = $("schedName").value.trim() || "Lock Schedule";
    const startTime = $("schedStart").value;
    const endTime = $("schedEnd").value;
    const days = Array.from($("schedDays").querySelectorAll(".day-chip.selected")).map((c) =>
      parseInt(c.dataset.day, 10)
    );
    if (!startTime || !endTime || !days.length) {
      showToast("Pick start time, end time, and at least 1 day");
      return;
    }
    const newRef = push(ref(db, `family/devices/${selectedDeviceId}/schedules`));
    await set(newRef, { name, startTime, endTime, days, enabled: true });
    $("schedName").value = "";
    showToast("Schedule added!");
  });

  // Apps & Limits
  $("saveDailyTotalBtn").addEventListener("click", async () => {
    if (!selectedDeviceId) return;
    const mins = Math.max(0, parseInt($("dailyTotalLimitInput").value || "0", 10));
    await update(deviceCmdRef(), {
      dailyTotalLimitMinutes: mins,
      overrideUntil: 0
    });
    showToast(mins > 0 ? `Daily total limit set to ${mins} min` : "Daily total limit removed");
  });

  $("protectSettingsToggle").addEventListener("change", async () => {
    if (!selectedDeviceId) return;
    await update(deviceCmdRef(), { protectSettings: $("protectSettingsToggle").checked });
    showToast($("protectSettingsToggle").checked ? "Android Settings protected" : "Android Settings protection off");
  });

  $("allowCallsToggle").addEventListener("change", async () => {
    if (!selectedDeviceId) return;
    await update(deviceCmdRef(), { allowCallsWhileLocked: $("allowCallsToggle").checked });
    showToast($("allowCallsToggle").checked ? "Phone calls allowed while locked" : "Phone calls disabled while locked");
  });

  $("allowWhatsAppToggle").addEventListener("change", async () => {
    if (!selectedDeviceId) return;
    await update(deviceCmdRef(), { allowWhatsAppWhileLocked: $("allowWhatsAppToggle").checked });
    showToast($("allowWhatsAppToggle").checked ? "WhatsApp allowed while locked" : "WhatsApp disabled while locked");
  });

  $("appSearchInput").addEventListener("input", () => {
    if (!selectedDeviceId) return;
    const dev = devicesData[selectedDeviceId] || {};
    renderApps(dev.installedApps || {}, dev.appRules || {}, true);
  });

  $("appFilterSelect").addEventListener("change", () => {
    if (!selectedDeviceId) return;
    const dev = devicesData[selectedDeviceId] || {};
    renderApps(dev.installedApps || {}, dev.appRules || {}, true);
  });

  // Device settings
  $("renameDeviceBtn").addEventListener("click", async () => {
    const name = $("renameDeviceInput").value.trim();
    if (!name || !selectedDeviceId) return;
    await update(deviceInfoRef(), { name });
    showToast("Device renamed");
  });

  $("deviceModeSelect").addEventListener("change", async () => {
    if (!selectedDeviceId) return;
    await update(deviceInfoRef(), { mode: $("deviceModeSelect").value });
    showToast("Device mode updated");
  });

  $("removeDeviceBtn").addEventListener("click", async () => {
    if (!selectedDeviceId) return;
    if (!confirm("Remove this device from your dashboard?")) return;
    await remove(ref(db, `family/devices/${selectedDeviceId}`));
    selectedDeviceId = null;
    showToast("Device removed");
  });

  // Pairing Modal
  $("openPairingBtn").addEventListener("click", () => {
    const payload = {
      apiKey: firebaseConfig.apiKey,
      databaseURL: firebaseConfig.databaseURL,
      projectId: firebaseConfig.projectId,
      appId: firebaseConfig.appId
    };
    $("pairingCodeBox").textContent = btoa(JSON.stringify(payload));
    $("pairingModal").classList.remove("hidden");
  });
  $("closePairingBtn").addEventListener("click", () => $("pairingModal").classList.add("hidden"));
  $("copyPairingBtn").addEventListener("click", async () => {
    await navigator.clipboard.writeText($("pairingCodeBox").textContent);
    showToast("Pairing code copied!");
  });
  $("copyFamilyLinkBtn").addEventListener("click", async () => {
    const code = $("pairingCodeBox").textContent;
    const baseUrl = window.location.origin + window.location.pathname;
    await navigator.clipboard.writeText(`${baseUrl}#cfg=${code}`);
    showToast("Spouse/Family dashboard link copied!");
  });
  $("resetFirebaseConfigBtn").addEventListener("click", () => {
    localStorage.removeItem(CONFIG_STORAGE_KEY);
    window.location.reload();
  });

  // Parent PIN Modal
  $("openPinBtn").addEventListener("click", () => {
    $("parentPinInput").value = currentPin;
    $("pinModal").classList.remove("hidden");
  });
  $("closePinBtn").addEventListener("click", () => $("pinModal").classList.add("hidden"));
  $("savePinBtn").addEventListener("click", async () => {
    const pin = $("parentPinInput").value.trim();
    if (!/^\d{4,8}$/.test(pin)) {
      showToast("PIN must be 4 to 8 digits");
      return;
    }
    await set(ref(db, "family/settings/parentPin"), pin);
    $("pinModal").classList.add("hidden");
    showToast("Parent PIN updated on all phones!");
  });
}

// Boot
bindUIEvents();
const savedCfg = loadSavedConfig();
if (savedCfg) {
  initFirebase(savedCfg);
} else {
  showScreen("setup");
}
