"use strict";
// Window UI. The host pushes messages through app.receive(), actions go back via send().
// Device and host names come from other devices: only ever set them as textContent.

const $ = (id) => document.getElementById(id);
const DATE = new Intl.DateTimeFormat(undefined, { day: "numeric", month: "short", year: "numeric" });

const state = { page: "devices", status: null, pairing: null, pairedName: null };
let countdown = null;

function send(message) {
  if (window.pywebview && window.pywebview.api) window.pywebview.api.send(message);
}

function show(page) {
  state.page = page;
  for (const button of document.querySelectorAll(".nav")) {
    if (button.dataset.page === page) button.setAttribute("aria-current", "page");
    else button.removeAttribute("aria-current");
  }
  for (const section of document.querySelectorAll(".page")) section.hidden = section.id !== "page-" + page;
  if (page === "pair" && !state.pairing) state.pairedName = null;
  renderPairing();
}

function renderStatus() {
  const s = state.status;
  if (!s) return;
  const connected = s.devices.some((d) => d.connected);
  $("status-dot").classList.toggle("on", connected);
  $("host-name").textContent = s.host;
  $("host-summary").textContent = s.summary;
  $("host-version").textContent = "Host " + s.version + " · Port " + s.port;
  $("pair-host").textContent = s.host;

  const list = $("device-list");
  list.replaceChildren(...s.devices.map(deviceRow));
  $("no-devices").hidden = s.devices.length > 0;

  $("setting-list").replaceChildren(...s.settings.map(settingRow));
  renderPairing();
}

function deviceRow(device) {
  const row = $("device-row").content.firstElementChild.cloneNode(true);
  row.classList.toggle("on", device.connected);
  row.querySelector(".name").textContent = device.name;
  const paired = device.paired_at ? "Paired " + DATE.format(new Date(device.paired_at)) : "Paired";
  row.querySelector(".detail").textContent = device.connected && device.address
    ? paired + " · " + device.address : paired;
  row.querySelector(".pill").textContent = device.connected ? "Connected" : "Offline";
  const remove = row.querySelector(".remove");
  remove.setAttribute("aria-label", "Remove " + device.name);
  remove.addEventListener("click", () => {
    remove.disabled = true;
    send({ type: "remove_device", id: device.id });
  });
  return row;
}

function settingRow(setting) {
  const row = $("setting-row").content.firstElementChild.cloneNode(true);
  row.querySelector(".label").textContent = setting.label;
  row.querySelector(".hint").textContent = setting.hint;
  const toggle = row.querySelector(".switch");
  toggle.setAttribute("aria-checked", String(setting.value));
  toggle.setAttribute("aria-label", setting.label);
  toggle.addEventListener("click", () => {
    const value = toggle.getAttribute("aria-checked") !== "true";
    toggle.setAttribute("aria-checked", String(value)); // the next status confirms it
    send({ type: "set_setting", key: setting.key, value });
  });
  return row;
}

function renderPairing() {
  const p = state.pairing;
  const done = !p && state.pairedName !== null;
  $("pair-idle").hidden = Boolean(p) || done;
  $("pair-code").hidden = !p;
  $("pair-done").hidden = !done;
  if (p) {
    $("pair-name").textContent = "Pair with " + p.name;
    $("pair-digits").textContent = p.code.slice(0, 3) + " " + p.code.slice(3);
  }
  if (done) $("pair-done-text").textContent = state.pairedName + " is paired";
}

function startCountdown(end, seconds) {
  clearInterval(countdown);
  const tick = () => {
    const left = Math.max(0, Math.round((end - Date.now()) / 1000));
    $("pair-left").textContent = String(left);
    $("pair-bar").style.width = (100 * left / seconds) + "%";
    if (left === 0) clearInterval(countdown);
  };
  tick();
  countdown = setInterval(tick, 1000);
}

function receive(message) {
  if (message.type === "status") {
    state.status = message;
    renderStatus();
  } else if (message.type === "pairing") {
    const before = state.pairing;
    if (message.active) {
      state.pairing = message;
      state.pairedName = null;
      startCountdown(message.expires_at, message.timeout);
      if (state.page !== "pair") show("pair");
    } else {
      state.pairing = null;
      clearInterval(countdown);
      // Paired if the phone now shows up as a device
      const ok = before && state.status && state.status.devices.some((d) => d.name === before.name);
      state.pairedName = ok ? before.name : null;
    }
    renderPairing();
  }
}

for (const button of document.querySelectorAll("[data-page]")) {
  button.addEventListener("click", () => show(button.dataset.page));
}
for (const button of document.querySelectorAll("[data-goto]")) {
  button.addEventListener("click", () => show(button.dataset.goto));
}
$("open-logs").addEventListener("click", () => send({ type: "open_logs" }));

window.app = { receive };
