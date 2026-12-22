(function () {
  "use strict";

  const $ = (selector, root) => (root || document).querySelector(selector);
  const $$ = (selector, root) => Array.from((root || document).querySelectorAll(selector));
  let deferredInstallPrompt = null;
  const state = {
    token: sessionStorage.getItem("jarvis_session") || "",
    view: "dashboard",
    dashboard: null,
    info: null,
    remote: null,
    remoteTimer: 0,
    dashboardTimer: 0,
    dashboardBusy: false,
    dashboardFailures: 0,
    clockTimer: 0,
    screenTimer: 0,
    screenLive: true,
    screenBusy: false,
    screenDelay: 900,
    screenQualityMode: "auto",
    screenObjectUrl: "",
    controlPreviewLive: !(window.matchMedia && window.matchMedia("(max-width: 820px)").matches),
    controlPreviewBusy: false,
    controlPreviewObjectUrl: "",
    activitySignature: "",
    windowsSignature: "",
    screenshotObjectUrl: "",
    confirmResolve: null,
    recognition: null,
    appsLoaded: false,
    routines: [],
    routineEditingId: "",
    memoryNotes: []
  };

  function icon(name) {
    const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
    svg.setAttribute("class", "icon");
    svg.setAttribute("aria-hidden", "true");
    const use = document.createElementNS("http://www.w3.org/2000/svg", "use");
    use.setAttribute("href", "#i-" + name);
    svg.appendChild(use);
    return svg;
  }

  function setIcon(button, name) {
    const use = $("use", button);
    if (use) use.setAttribute("href", "#i-" + name);
  }

  function toast(message, type) {
    const region = $("#toastRegion");
    const item = document.createElement("div");
    item.className = "toast" + (type === "error" ? " error" : "");
    item.textContent = message;
    region.appendChild(item);
    window.setTimeout(() => {
      item.classList.add("out");
      window.setTimeout(() => item.remove(), 240);
    }, 3300);
  }

  function formatError(error) {
    if (!error) return "Операция не выполнена";
    if (error.name === "AbortError") return "Компьютер не ответил вовремя. Проверьте связь и повторите.";
    if (error.name === "TypeError") return "Нет связи с компьютером. Проверьте, что сервер и интернет работают.";
    return error.message || "Операция не выполнена";
  }

  function setOffline(offline) {
    const banner = $("#offlineBanner");
    if (banner) banner.hidden = !offline;
  }

  async function installPwa() {
    if (!deferredInstallPrompt) return;
    const prompt = deferredInstallPrompt;
    deferredInstallPrompt = null;
    const button = $("#installPwa");
    if (button) button.hidden = true;
    prompt.prompt();
    try {
      await prompt.userChoice;
    } catch (_) { }
  }

  function clearSession() {
    state.token = "";
    sessionStorage.removeItem("jarvis_session");
  }

  function expireSession() {
    if (!state.token) return;
    clearSession();
    stopPolling();
    $("#appShell").hidden = true;
    $("#loginScreen").hidden = false;
    $("#loginError").textContent = "Сеанс завершён. Введите PIN ещё раз.";
    $("#pinInput").value = "";
    $("#pinInput").focus();
  }

  async function api(path, options) {
    const opts = Object.assign({}, options || {});
    const timeoutMs = Number(opts.timeout) > 0 ? Number(opts.timeout) : 15000;
    delete opts.timeout;
    const headers = Object.assign({ "Accept": "application/json" }, opts.headers || {});
    if (state.token) headers.Authorization = "Bearer " + state.token;
    if (opts.json !== undefined) {
      headers["Content-Type"] = "application/json";
      opts.body = JSON.stringify(opts.json);
      delete opts.json;
    }
    opts.headers = headers;
    const controller = new AbortController();
    opts.signal = controller.signal;
    const timeout = window.setTimeout(() => controller.abort(), timeoutMs);
    let response;
    try {
      response = await fetch(path, opts);
      setOffline(false);
    } catch (error) {
      setOffline(true);
      const networkError = new Error("Нет связи с компьютером");
      networkError.name = error && error.name === "AbortError" ? "AbortError" : "TypeError";
      throw networkError;
    } finally {
      window.clearTimeout(timeout);
    }
    let data = null;
    const text = await response.text();
    if (text) {
      try { data = JSON.parse(text); } catch (_) { data = null; }
    }
    if (response.status === 401 && state.token) {
      expireSession();
      throw new Error("Сеанс завершён. Введите PIN ещё раз.");
    }
    if (!response.ok) {
      throw new Error((data && data.error) || "Ошибка сервера (" + response.status + ")");
    }
    return data;
  }

  function post(path, body) {
    return api(path, { method: "POST", json: body || {} });
  }

  async function rawRequest(path, timeoutMs) {
    const controller = new AbortController();
    const timeout = window.setTimeout(() => controller.abort(), Number(timeoutMs) > 0 ? Number(timeoutMs) : 15000);
    let response;
    try {
      response = await fetch(path, { headers: { Authorization: "Bearer " + state.token }, cache: "no-store", signal: controller.signal });
    } catch (error) {
      const failure = new Error("Нет связи с компьютером");
      failure.name = error && error.name === "AbortError" ? "AbortError" : "TypeError";
      throw failure;
    } finally {
      window.clearTimeout(timeout);
    }
    if (response.status === 401) {
      expireSession();
      throw new Error("Сеанс завершён");
    }
    if (!response.ok) {
      let message = "Не удалось получить данные с компьютера";
      try {
        const payload = await response.json();
        if (payload && payload.error) message = payload.error;
      } catch (_) { /* binary error */ }
      throw new Error(message);
    }
    return response;
  }

  function formatBytes(value) {
    const bytes = Number(value);
    if (!Number.isFinite(bytes) || bytes < 0) return "—";
    const units = ["Б", "КБ", "МБ", "ГБ", "ТБ"];
    let amount = bytes;
    let index = 0;
    while (amount >= 1024 && index < units.length - 1) {
      amount /= 1024;
      index += 1;
    }
    return (index === 0 ? Math.round(amount) : amount.toFixed(amount >= 100 ? 0 : 1)) + " " + units[index];
  }

  function formatDuration(totalSeconds) {
    const seconds = Math.max(0, Number(totalSeconds) || 0);
    const days = Math.floor(seconds / 86400);
    const hours = Math.floor((seconds % 86400) / 3600);
    const minutes = Math.floor((seconds % 3600) / 60);
    if (days > 0) return days + " д " + hours + " ч";
    if (hours > 0) return hours + " ч " + minutes + " мин";
    return minutes + " мин";
  }

  function formatTime(timestamp) {
    if (!timestamp) return "";
    try {
      return new Intl.DateTimeFormat("ru-RU", { hour: "2-digit", minute: "2-digit", day: "2-digit", month: "short" }).format(new Date(timestamp * 1000));
    } catch (_) { return ""; }
  }

  function hexToRgb(hex) {
    const value = String(hex || "").replace("#", "");
    if (!/^[0-9a-f]{6}$/i.test(value)) return [93, 231, 255];
    return [parseInt(value.slice(0, 2), 16), parseInt(value.slice(2, 4), 16), parseInt(value.slice(4, 6), 16)];
  }

  function shadeHex(hex, percent) {
    const rgb = hexToRgb(hex).map((part) => Math.max(0, Math.min(255, Math.round(part + (percent < 0 ? part : 255 - part) * percent / 100))));
    return "#" + rgb.map((part) => part.toString(16).padStart(2, "0")).join("");
  }

  function rgba(hex, alpha) {
    const rgb = hexToRgb(hex);
    return "rgba(" + rgb.join(", ") + ", " + alpha + ")";
  }

  function applyPalette(primary, secondary, persist) {
    const first = /^#[0-9a-f]{6}$/i.test(primary || "") ? primary : "#5de7ff";
    const second = /^#[0-9a-f]{6}$/i.test(secondary || "") ? secondary : "#9875ff";
    const root = document.documentElement.style;
    root.setProperty("--cyan", first);
    root.setProperty("--cyan-strong", shadeHex(first, -18));
    root.setProperty("--cyan-soft", rgba(first, 0.12));
    root.setProperty("--violet", second);
    root.setProperty("--violet-soft", rgba(second, 0.14));
    root.setProperty("--atmosphere-a", rgba(first, 0.14));
    root.setProperty("--atmosphere-b", rgba(second, 0.12));
    if ($("#accentA")) $("#accentA").value = first;
    if ($("#accentB")) $("#accentB").value = second;
    if (persist) {
      try { localStorage.setItem("jarvis_web_palette", JSON.stringify({ primary: first, secondary: second })); } catch (_) { /* storage disabled */ }
    }
  }

  function loadPalette() {
    let saved = null;
    try { saved = JSON.parse(localStorage.getItem("jarvis_web_palette") || "null"); } catch (_) { saved = null; }
    applyPalette(saved && saved.primary, saved && saved.secondary, false);
  }

  function updateClock() {
    const current = new Date();
    $("#clockTime").textContent = current.toLocaleTimeString("ru-RU", { hour: "2-digit", minute: "2-digit" });
    $("#clockDate").textContent = current.toLocaleDateString("ru-RU", { weekday: "long", day: "numeric", month: "long" });
  }

  async function showLogin() {
    $("#loginScreen").hidden = false;
    $("#appShell").hidden = true;
    try {
      const response = await fetch("/health", { cache: "no-store" });
      const health = await response.json();
      $("#loginVersion").textContent = "v" + health.version;
    } catch (_) { /* server unavailable */ }
    window.setTimeout(() => $("#pinInput").focus(), 50);
  }

  async function login(event) {
    event.preventDefault();
    const input = $("#pinInput");
    const button = $("#loginButton");
    const error = $("#loginError");
    const pin = input.value.trim();
    error.textContent = "";
    if (!/^\d{6,12}$/.test(pin)) {
      error.textContent = "PIN состоит из 6–12 цифр";
      input.focus();
      return;
    }
    button.disabled = true;
    $("span", button).textContent = "Проверяю PIN…";
    try {
      const result = await post("/api/login", {
        pin: pin,
        session_only: true,
        device_name: "Браузерная панель"
      });
      state.token = result.token;
      sessionStorage.setItem("jarvis_session", state.token);
      input.value = "";
      await enterApp();
    } catch (failure) {
      error.textContent = formatError(failure);
      input.select();
    } finally {
      button.disabled = false;
      $("span", button).textContent = "Войти в систему";
    }
  }

  async function logout() {
    try { if (state.token) await post("/api/logout"); } catch (_) { /* local logout still works */ }
    clearSession();
    stopPolling();
    $("#appShell").hidden = true;
    $("#loginScreen").hidden = false;
    $("#loginError").textContent = "";
    $("#pinInput").focus();
  }

  function stopPolling() {
    window.clearTimeout(state.dashboardTimer);
    window.clearInterval(state.clockTimer);
    window.clearTimeout(state.screenTimer);
    window.clearTimeout(state.remoteTimer);
    state.dashboardTimer = 0;
    state.screenTimer = 0;
    state.dashboardBusy = false;
  }

  async function enterApp() {
    $("#loginScreen").hidden = true;
    $("#appShell").hidden = false;
    updateClock();
    state.clockTimer = window.setInterval(updateClock, 1000);
    try {
      const started = performance.now();
      const results = await Promise.all([api("/api/info"), api("/api/dashboard")]);
      updateLatency(performance.now() - started, false);
      state.info = results[0];
      renderInfo();
      applyDashboard(results[1]);
      await loadRemote(false);
      const requested = location.hash.replace("#", "");
      switchView($$("[data-view]").some((item) => item.dataset.view === requested) ? requested : "dashboard");
      scheduleDashboard(2600);
    } catch (error) {
      if (state.token) toast(formatError(error), "error");
    }
  }

  function renderInfo() {
    if (!state.info) return;
    $("#pcName").textContent = state.info.hostname || "Компьютер";
    $("#sidebarVersion").textContent = "Версия " + (state.info.version || "—");
    $("#heroVersion").textContent = "v" + (state.info.version || "—");
    $("#infoHost").textContent = state.info.hostname || "—";
    $("#infoVersion").textContent = state.info.version || "—";
    $("#infoTls").textContent = state.info.tls ? "HTTPS · TLS" : "HTTP · без шифрования";
    $("#infoFingerprint").textContent = state.info.fingerprint || "—";
    $("#infoAddress").textContent = location.origin;
    $("#connectionLabel").textContent = state.info.tls ? "Защищённый HTTPS-канал" : "Локальное HTTP-соединение";
  }

  function switchView(name) {
    if (!$$("[data-view]").some((item) => item.dataset.view === name)) name = "dashboard";
    state.view = name;
    $$(".nav-item, .dock-item").forEach((item) => item.classList.toggle("active", item.dataset.view === name));
    $$("[data-view-panel]").forEach((panel) => {
      const active = panel.dataset.viewPanel === name;
      panel.hidden = !active;
      panel.classList.toggle("active", active);
    });
    closeSidebar();
    history.replaceState(null, "", name === "dashboard" ? location.pathname : "#" + name);
    $("#viewScroll").scrollTop = 0;
    window.clearTimeout(state.screenTimer);
    if (name === "screen") captureScreen();
    if (name === "control") {
      updatePreviewToggle();
      if (state.controlPreviewLive) captureControlPreview();
    }
    if (name === "routines") loadRoutines();
    if (name === "control") loadClipboardHistory();
    if (name === "files") loadFiles();
    if (name === "system") { loadSystem(); loadBrightness(); }
    if (name === "settings") { renderInfo(); loadRemote(false); loadMemory(); }
    scheduleDashboard(name === "dashboard" ? 1800 : name === "system" ? 3500 : 6500);
  }

  function openSidebar() {
    $("#sidebar").classList.add("open");
    $("#sidebarScrim").hidden = false;
  }

  function closeSidebar() {
    $("#sidebar").classList.remove("open");
    $("#sidebarScrim").hidden = true;
  }

  function updateLatency(ms, failed) {
    const badge = $("#latencyBadge");
    const label = $("#latencyText");
    if (!badge || !label) return;
    badge.className = "latency-badge";
    if (failed) {
      badge.classList.add("bad");
      label.textContent = "Нет ответа";
      return;
    }
    const value = Math.max(0, Math.round(ms));
    badge.classList.add(value < 280 ? "good" : value < 850 ? "warn" : "bad");
    label.textContent = value >= 1000 ? "Задержка " + (value / 1000).toFixed(1).replace(".", ",") + " с" : "Онлайн · " + value + " мс";
  }

  function scheduleDashboard(delay) {
    window.clearTimeout(state.dashboardTimer);
    if (!state.token || document.hidden) return;
    state.dashboardTimer = window.setTimeout(() => refreshDashboard(true), Math.max(250, Number(delay) || 3000));
  }

  async function refreshDashboard(silent) {
    if (state.dashboardBusy || !state.token || document.hidden) return;
    state.dashboardBusy = true;
    const started = performance.now();
    try {
      const data = await api("/api/dashboard", { timeout: 12000 });
      applyDashboard(data);
      if (state.view === "system") loadSystem();
      state.dashboardFailures = 0;
      updateLatency(performance.now() - started, false);
      scheduleDashboard(state.view === "dashboard" ? 3000 : state.view === "system" ? 4500 : 8000);
    } catch (error) {
      state.dashboardFailures += 1;
      updateLatency(0, true);
      if (!silent && state.token) toast(formatError(error), "error");
      scheduleDashboard(Math.min(15000, 2500 * Math.pow(2, Math.min(3, state.dashboardFailures - 1))));
    } finally {
      state.dashboardBusy = false;
    }
  }

  function setGauge(id, value) {
    const numeric = Math.max(0, Math.min(100, Number(value) || 0));
    const gauge = $("#" + id + "Gauge");
    gauge.style.setProperty("--value", numeric.toFixed(1));
  }

  function setText(selector, value) {
    const element = $(selector);
    if (!element) return;
    const text = String(value);
    if (element.textContent !== text) element.textContent = text;
  }

  function applyDashboard(data) {
    state.dashboard = data;
    const stats = data.stats || {};
    const cpu = Number(stats.cpu_percent);
    const ram = Number(stats.mem_percent);
    const diskTotal = Number(stats.disk_total);
    const diskFree = Number(stats.disk_free);
    const diskUsed = diskTotal > 0 ? ((diskTotal - diskFree) / diskTotal) * 100 : NaN;
    setText("#cpuValue", Number.isFinite(cpu) ? Math.round(cpu) : "—");
    setGauge("cpu", cpu);
    setText("#cpuDetail", (stats.cpu_count || "—") + " логических ядер");
    setText("#ramValue", Number.isFinite(ram) ? Math.round(ram) : "—");
    setGauge("ram", ram);
    setText("#ramDetail", formatBytes(stats.mem_used) + " из " + formatBytes(stats.mem_total));
    setText("#diskValue", Number.isFinite(diskUsed) ? Math.round(diskUsed) : "—");
    setGauge("disk", diskUsed);
    setText("#diskDetail", "Свободно " + formatBytes(diskFree));
    setText("#uptimeValue", formatDuration(stats.uptime));
    const monitors = Array.isArray(data.monitors) ? data.monitors.length : 0;
    setText("#monitorDetail", monitors ? monitors + " " + plural(monitors, "монитор", "монитора", "мониторов") : "Дисплеи не обнаружены");
    setText("#lastUpdate", "Обновлено " + new Date().toLocaleTimeString("ru-RU", { hour: "2-digit", minute: "2-digit", second: "2-digit" }));
    renderMedia(data.media || {});
    renderActivity(data.activity || []);
    if (data.volume) renderVolume(data.volume);
  }

  function plural(number, one, few, many) {
    const mod10 = number % 10;
    const mod100 = number % 100;
    if (mod10 === 1 && mod100 !== 11) return one;
    if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) return few;
    return many;
  }

  function renderMedia(media) {
    const available = Boolean(media && media.available);
    setText("#mediaTitle", available ? (media.title || media.detail || "Медиа запущено") : "Ничего не воспроизводится");
    setText("#mediaArtist", available ? [media.artist, media.app].filter(Boolean).join(" · ") || "Активный медиаплеер" : "Запустите музыку на компьютере");
    setText("#mediaSource", available ? (media.app || "SMTC") : "Нет сигнала");
    const play = $("[data-media='play_pause']");
    if (play) setIcon(play, media && media.playing === false ? "play" : "pause");
  }

  function renderActivity(items) {
    const signature = JSON.stringify(items.slice(0, 10));
    if (signature === state.activitySignature) return;
    state.activitySignature = signature;
    const list = $("#activityList");
    list.textContent = "";
    if (!items.length) {
      const empty = document.createElement("p");
      empty.className = "empty-state";
      empty.textContent = "Действий пока нет";
      list.appendChild(empty);
      return;
    }
    items.slice(0, 10).forEach((entry) => {
      const row = document.createElement("div");
      row.className = "activity-item" + (entry.ok === false ? " failed" : "");
      row.appendChild(document.createElement("i"));
      const text = document.createElement("div");
      const title = document.createElement("strong");
      title.textContent = entry.text || "Действие";
      const time = document.createElement("small");
      time.textContent = formatTime(entry.time);
      text.appendChild(title);
      text.appendChild(time);
      row.appendChild(text);
      list.appendChild(row);
    });
  }

  function renderVolume(volume) {
    const level = Number(volume.level);
    if (Number.isFinite(level)) {
      $("#volumeSlider").value = String(Math.max(0, Math.min(100, level)));
      $("#volumeValue").textContent = Math.round(level) + "%";
    }
    $("#muteButton").classList.toggle("muted", Boolean(volume.muted));
    $("#volumeHint").textContent = volume.muted ? "Звук сейчас выключен" : "Изменения применяются на компьютере сразу.";
  }

  const routineActions = {
    open_app: { label: "Открыть приложение", placeholder: "Например: Telegram", value: true },
    open_url: { label: "Открыть сайт", placeholder: "https://youtube.com", value: true },
    volume: { label: "Громкость (%)", placeholder: "45", value: true, inputMode: "numeric" },
    media_playpause: { label: "Музыка: пуск / пауза", value: false },
    media_next: { label: "Следующий трек", value: false },
    media_prev: { label: "Предыдущий трек", value: false },
    media_stop: { label: "Остановить музыку", value: false },
    minimize_all: { label: "Свернуть все окна", value: false },
    screenshot: { label: "Сделать скриншот", value: false },
    lock: { label: "Заблокировать компьютер", value: false },
    key: { label: "Нажать клавиши", placeholder: "ctrl+c", value: true },
    wait: { label: "Подождать, секунд", placeholder: "1", value: true, inputMode: "decimal" },
    clipboard: { label: "Текст в буфер обмена", placeholder: "Текст для ПК", value: true }
  };

  function routineStepLabel(step) {
    const meta = routineActions[step.action];
    if (!meta) return step.action || "Действие";
    return meta.value && step.value ? meta.label + ": " + step.value : meta.label;
  }

  function syncRoutineStep(row) {
    const action = $(".routine-step-action", row).value;
    const meta = routineActions[action] || { value: false };
    const input = $(".routine-step-value", row);
    input.disabled = !meta.value;
    input.placeholder = meta.placeholder || "Не требует значения";
    input.inputMode = meta.inputMode || "text";
    if (!meta.value) input.value = "";
  }

  function addRoutineStep(step) {
    const container = $("#routineSteps");
    if (!container) return;
    const row = document.createElement("div");
    row.className = "routine-step";
    const select = document.createElement("select");
    select.className = "routine-step-action";
    select.setAttribute("aria-label", "Действие сценария");
    Object.keys(routineActions).forEach((action) => {
      const option = document.createElement("option");
      option.value = action;
      option.textContent = routineActions[action].label;
      select.appendChild(option);
    });
    select.value = step && routineActions[step.action] ? step.action : "open_app";
    const input = document.createElement("input");
    input.className = "routine-step-value";
    input.type = "text";
    input.maxLength = 10000;
    input.setAttribute("aria-label", "Значение шага");
    input.value = step && step.value ? String(step.value) : "";
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "icon-button";
    remove.setAttribute("aria-label", "Удалить шаг");
    remove.appendChild(icon("close"));
    select.addEventListener("change", () => syncRoutineStep(row));
    remove.addEventListener("click", () => {
      row.remove();
      if (!$(".routine-step", container)) addRoutineStep();
    });
    row.appendChild(select);
    row.appendChild(input);
    row.appendChild(remove);
    container.appendChild(row);
    syncRoutineStep(row);
  }

  function resetRoutineBuilder(routine) {
    state.routineEditingId = routine ? routine.id : "";
    $("#routineBuilderTitle").textContent = routine ? "Редактирование сценария" : "Новый сценарий";
    $("#routineName").value = routine ? routine.name : "";
    $("#routineSchedule").value = routine && routine.schedule ? routine.schedule : "";
    const container = $("#routineSteps");
    container.textContent = "";
    if (routine && Array.isArray(routine.steps) && routine.steps.length) {
      routine.steps.forEach((step) => addRoutineStep(step));
    } else {
      addRoutineStep();
    }
  }

  function renderRoutines() {
    const list = $("#routineList");
    if (!list) return;
    $("#routineCount").textContent = String(state.routines.length);
    list.textContent = "";
    if (!state.routines.length) {
      const empty = document.createElement("p");
      empty.className = "empty-state";
      empty.textContent = "Сценариев пока нет. Соберите первый слева.";
      list.appendChild(empty);
      return;
    }
    state.routines.forEach((routine) => {
      const card = document.createElement("div");
      card.className = "routine-card";
      const head = document.createElement("div");
      head.className = "routine-card-head";
      const title = document.createElement("strong");
      title.textContent = routine.name || "Сценарий";
      const actions = document.createElement("div");
      actions.className = "routine-card-actions";
      const addButton = (iconName, label, handler) => {
        const button = document.createElement("button");
        button.type = "button";
        button.className = "icon-button";
        button.title = label;
        button.setAttribute("aria-label", label);
        button.appendChild(icon(iconName));
        button.addEventListener("click", handler);
        actions.appendChild(button);
        return button;
      };
      const runButton = addButton("play", "Запустить сценарий", () => runRoutine(routine.id, runButton));
      addButton("sliders", "Изменить сценарий", () => {
        resetRoutineBuilder(routine);
        $("#routineName").focus();
      });
      addButton("trash", "Удалить сценарий", () => deleteRoutine(routine));
      head.appendChild(title);
      head.appendChild(actions);
      card.appendChild(head);
      const preview = document.createElement("div");
      preview.className = "routine-preview";
      if (routine.schedule) {
        const schedule = document.createElement("span");
        schedule.className = "routine-schedule";
        schedule.textContent = "Расписание: " + routine.schedule;
        preview.appendChild(schedule);
      }
      (routine.steps || []).forEach((step) => {
        const chip = document.createElement("span");
        chip.textContent = routineStepLabel(step);
        preview.appendChild(chip);
      });
      card.appendChild(preview);
      list.appendChild(card);
    });
  }

  async function loadRoutines() {
    try {
      const result = await api("/api/routines");
      state.routines = Array.isArray(result.routines) ? result.routines : [];
      renderRoutines();
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function saveRoutine() {
    const name = $("#routineName").value.trim();
    const steps = $$(".routine-step", $("#routineSteps")).map((row) => ({
      action: $(".routine-step-action", row).value,
      value: $(".routine-step-value", row).value.trim()
    }));
    if (!name) { toast("Укажите название сценария", "error"); $("#routineName").focus(); return; }
    if (!steps.length) { toast("Добавьте хотя бы один шаг", "error"); return; }
    const button = $("#routineSave");
    button.disabled = true;
    try {
      const result = await post("/api/routines", { id: state.routineEditingId, name: name, schedule: $("#routineSchedule").value || "", steps: steps });
      toast(result.detail || "Сценарий сохранён");
      resetRoutineBuilder();
      await loadRoutines();
    } catch (error) {
      toast(formatError(error), "error");
    } finally {
      button.disabled = false;
    }
  }

  async function deleteRoutine(routine) {
    const accepted = await askConfirmation("Удалить сценарий?", "Сценарий «" + routine.name + "» будет удалён с компьютера.", "Удалить");
    if (!accepted) return;
    try {
      await api("/api/routines?id=" + encodeURIComponent(routine.id), { method: "DELETE" });
      if (state.routineEditingId === routine.id) resetRoutineBuilder();
      toast("Сценарий удалён");
      await loadRoutines();
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function runRoutine(id, button) {
    if (button) button.disabled = true;
    try {
      const result = await post("/api/routines/run", { id: id });
      toast(result.detail || "Сценарий выполнен");
      refreshDashboard(true);
    } catch (error) {
      toast(formatError(error), "error");
    } finally {
      if (button) button.disabled = false;
    }
  }

  function renderMemory() {
    const list = $("#memoryList");
    if (!list) return;
    $("#memoryCount").textContent = String(state.memoryNotes.length);
    list.textContent = "";
    if (!state.memoryNotes.length) {
      const empty = document.createElement("p");
      empty.className = "empty-state";
      empty.textContent = "Память пока пуста";
      list.appendChild(empty);
      return;
    }
    state.memoryNotes.forEach((note) => {
      const row = document.createElement("div");
      row.className = "memory-row";
      const text = document.createElement("span");
      text.textContent = note.text || "";
      const remove = document.createElement("button");
      remove.type = "button";
      remove.className = "icon-button";
      remove.title = "Удалить из памяти";
      remove.setAttribute("aria-label", "Удалить из памяти");
      remove.appendChild(icon("trash"));
      remove.addEventListener("click", () => deleteMemory(note.id));
      row.appendChild(text);
      row.appendChild(remove);
      list.appendChild(row);
    });
  }

  async function loadMemory() {
    try {
      const result = await api("/api/memory");
      state.memoryNotes = Array.isArray(result.notes) ? result.notes : [];
      renderMemory();
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function addMemory(event) {
    event.preventDefault();
    const input = $("#memoryInput");
    const text = input.value.trim();
    if (!text) { toast("Напишите, что запомнить", "error"); input.focus(); return; }
    try {
      const result = await post("/api/memory", { text: text });
      input.value = "";
      toast(result.detail || "Заметка сохранена");
      await loadMemory();
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function deleteMemory(id) {
    try {
      await api("/api/memory?id=" + encodeURIComponent(id), { method: "DELETE" });
      toast("Заметка удалена");
      await loadMemory();
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function getClipboard() {
    try {
      const result = await api("/api/clipboard");
      $("#clipboardText").value = result.text || "";
      toast(result.text ? "Текст получен с ПК" : "Буфер обмена ПК пуст");
      loadClipboardHistory();
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function sendClipboard() {
    const text = $("#clipboardText").value;
    if (!text.trim()) { toast("Введите текст для отправки на ПК", "error"); return; }
    try {
      await post("/api/clipboard", { text: text });
      toast("Текст отправлен в буфер обмена ПК");
      loadClipboardHistory();
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function copyClipboardToBrowser() {
    const text = $("#clipboardText").value;
    if (!text) { toast("Сначала введите или получите текст", "error"); return; }
    try {
      await navigator.clipboard.writeText(text);
      toast("Текст скопирован в буфер обмена браузера");
    } catch (_) {
      $("#clipboardText").select();
      toast("Выделите текст и скопируйте его сочетанием клавиш", "error");
    }
  }

  function renderClipboardHistory(items) {
    const box = $("#clipboardHistory");
    if (!box) return;
    box.textContent = "";
    if (!items.length) {
      const empty = document.createElement("p");
      empty.className = "empty-state";
      empty.textContent = "История появится после отправки или получения текста";
      box.appendChild(empty);
      return;
    }
    items.forEach((item) => {
      const row = document.createElement("div");
      row.className = "clipboard-history-row";
      const use = document.createElement("button");
      use.type = "button";
      use.className = "clipboard-history-use";
      use.title = "Подставить текст в поле";
      const preview = item.text.length > 180 ? item.text.slice(0, 180) + "…" : item.text;
      use.textContent = preview;
      use.addEventListener("click", () => {
        $("#clipboardText").value = item.text;
        toast("Текст из истории подставлен");
      });
      const remove = document.createElement("button");
      remove.type = "button";
      remove.className = "icon-button";
      remove.title = "Удалить запись";
      remove.setAttribute("aria-label", "Удалить запись");
      remove.appendChild(icon("trash"));
      remove.addEventListener("click", () => deleteClipboardHistoryItem(item.id));
      row.appendChild(use);
      row.appendChild(remove);
      box.appendChild(row);
    });
  }

  async function loadClipboardHistory() {
    try {
      const result = await api("/api/clipboard/history");
      renderClipboardHistory(Array.isArray(result.items) ? result.items : []);
    } catch (error) {
      if (state.token) toast(formatError(error), "error");
    }
  }

  async function deleteClipboardHistoryItem(id) {
    try {
      await api("/api/clipboard/history?id=" + encodeURIComponent(id), { method: "DELETE" });
      await loadClipboardHistory();
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  function appVolumeName() {
    const input = $("#appVolumeName");
    const name = input ? input.value.trim() : "";
    if (!name) { toast("Укажите название приложения", "error"); if (input) input.focus(); }
    return name;
  }

  async function applyAppVolume() {
    const app = appVolumeName();
    if (!app) return;
    try {
      const result = await post("/api/volume", { app: app, level: Number($("#appVolumeSlider").value) });
      toast(result.detail || "Громкость приложения изменена");
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function muteApp() {
    const app = appVolumeName();
    if (!app) return;
    try {
      const result = await post("/api/volume", { app: app, mute: true });
      toast(result.detail || "Приложение выключено без звука");
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  function askConfirmation(title, text, acceptText) {
    return new Promise((resolve) => {
      state.confirmResolve = resolve;
      $("#confirmTitle").textContent = title;
      $("#confirmText").textContent = text;
      $("#confirmAccept").textContent = acceptText || "Подтвердить";
      $("#confirmDialog").showModal();
    });
  }

  function resolveConfirmation(value) {
    const resolve = state.confirmResolve;
    state.confirmResolve = null;
    const dialog = $("#confirmDialog");
    if (dialog.open) dialog.close();
    if (resolve) resolve(value);
  }

  const dangerousActions = {
    shutdown: ["Выключить компьютер?", "Windows начнёт выключение через 15 секунд. До этого его можно отменить.", "Выключить"],
    restart: ["Перезагрузить компьютер?", "Windows начнёт перезагрузку через 15 секунд. До этого её можно отменить.", "Перезагрузить"],
    sleep: ["Перевести в спящий режим?", "Удалённое соединение прервётся до следующего пробуждения компьютера.", "Перевести в сон"]
  };

  async function performAction(action, successText) {
    if (dangerousActions[action]) {
      const question = dangerousActions[action];
      const accepted = await askConfirmation(question[0], question[1], question[2]);
      if (!accepted) return false;
    }
    const lockable = !["click", "rightclick", "doubleclick", "middleclick"].includes(action);
    const controls = lockable ? $$("[data-action]").filter((button) => button.dataset.action === action) : [];
    controls.forEach((button) => { button.disabled = true; button.classList.add("busy"); });
    try {
      const result = await post("/api/action", { action: action });
      toast(successText || result.detail || "Команда выполнена");
      if (action === "screenshot" && result.file) await showScreenshot(result.file);
      refreshDashboard(true);
      return true;
    } catch (error) {
      toast(formatError(error), "error");
      return false;
    } finally {
      controls.forEach((button) => { button.disabled = false; button.classList.remove("busy"); });
    }
  }

  async function showScreenshot(name) {
    const dialog = $("#screenshotDialog");
    const image = $("#screenshotImage");
    const meta = $("#screenshotMeta");
    const download = $("#screenshotDownload");
    meta.textContent = "Загружаю " + name + "…";
    try {
      const response = await rawRequest("/api/download?name=" + encodeURIComponent(name), 60000);
      const blob = await response.blob();
      if (state.screenshotObjectUrl) URL.revokeObjectURL(state.screenshotObjectUrl);
      state.screenshotObjectUrl = URL.createObjectURL(blob);
      image.src = state.screenshotObjectUrl;
      download.href = state.screenshotObjectUrl;
      download.download = name;
      meta.textContent = name + " · " + formatBytes(blob.size);
      if (!dialog.open) dialog.showModal();
    } catch (error) {
      toast("Скриншот сохранён на ПК, но не загрузился в браузер: " + formatError(error), "error");
    }
  }

  function closeScreenshot() {
    const dialog = $("#screenshotDialog");
    if (dialog.open) dialog.close();
    if (state.screenshotObjectUrl) {
      URL.revokeObjectURL(state.screenshotObjectUrl);
      state.screenshotObjectUrl = "";
    }
  }

  async function sendMedia(action) {
    const normalized = action === "play_pause" ? "playpause" : action;
    try {
      const result = await post("/api/media", { action: normalized });
      toast(result.detail || "Медиа-команда выполнена");
      window.setTimeout(() => refreshDashboard(true), 350);
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function changeVolume(level) {
    try {
      const result = await post("/api/volume", { level: Number(level) });
      renderVolume({ level: result.level, muted: false });
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function toggleMute() {
    const volume = state.dashboard && state.dashboard.volume;
    const next = !(volume && volume.muted);
    try {
      const result = await post("/api/volume", { mute: next });
      renderVolume({ level: volume ? volume.level : Number($("#volumeSlider").value), muted: Boolean(result.muted) });
      toast(result.detail || (next ? "Звук выключен" : "Звук включён"));
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function captureScreen() {
    window.clearTimeout(state.screenTimer);
    if (state.view !== "screen" || !state.screenLive || !state.token || document.hidden) return;
    if (!state.screenBusy) {
      state.screenBusy = true;
      const started = performance.now();
      try {
        const mode = state.screenQualityMode;
        let quality;
        let baseWidth;
        if (mode === "eco") {
          quality = 38; baseWidth = 900; state.screenDelay = 1700;
        } else if (mode === "balanced") {
          quality = 52; baseWidth = 1200; state.screenDelay = 1100;
        } else if (state.screenDelay <= 1000) {
          quality = 58; baseWidth = 1280;
        } else if (state.screenDelay <= 1600) {
          quality = 48; baseWidth = 1050;
        } else {
          quality = 40; baseWidth = 900;
        }
        const viewportWidth = Math.max(640, Math.round(window.innerWidth * Math.min(window.devicePixelRatio || 1, 2)));
        const maxWidth = Math.max(640, Math.min(baseWidth, viewportWidth));
        const response = await rawRequest("/api/screen?quality=" + quality + "&max_width=" + maxWidth, 20000);
        const blob = await response.blob();
        if (state.screenObjectUrl) URL.revokeObjectURL(state.screenObjectUrl);
        state.screenObjectUrl = URL.createObjectURL(blob);
        $("#screenImage").src = state.screenObjectUrl;
        $("#screenFrame").classList.add("has-image");
        const elapsed = performance.now() - started;
        if (mode === "auto") state.screenDelay = elapsed < 500 ? 900 : elapsed < 1100 ? 1300 : 2100;
        $("#screenStatus").textContent = "Кадр обновлён " + new Date().toLocaleTimeString("ru-RU") + " · " + Math.round(elapsed) + " мс · " + formatBytes(blob.size);
      } catch (error) {
        $("#screenStatus").textContent = formatError(error);
        state.screenDelay = Math.min(5000, Math.max(1300, state.screenDelay + 700));
      } finally {
        state.screenBusy = false;
      }
    }
    if (state.view === "screen" && state.screenLive && !document.hidden) state.screenTimer = window.setTimeout(captureScreen, state.screenDelay);
  }

  function updatePreviewToggle() {
    const button = $("#controlPreviewToggle");
    if (!button) return;
    button.classList.toggle("active", state.controlPreviewLive);
    button.lastChild.textContent = state.controlPreviewLive ? " В эфире" : " Поток выключен";
  }

  async function captureControlPreview() {
    window.clearTimeout(state.screenTimer);
    if (state.view !== "control" || !state.token || !state.controlPreviewLive || document.hidden) return;
    if (!state.controlPreviewBusy) {
      state.controlPreviewBusy = true;
      try {
        const viewportWidth = Math.max(560, Math.round(window.innerWidth * Math.min(window.devicePixelRatio || 1, 2)));
        const maxWidth = Math.max(560, Math.min(720, viewportWidth));
        const response = await rawRequest("/api/screen?quality=40&max_width=" + maxWidth, 15000);
        const blob = await response.blob();
        if (state.controlPreviewObjectUrl) URL.revokeObjectURL(state.controlPreviewObjectUrl);
        state.controlPreviewObjectUrl = URL.createObjectURL(blob);
        $("#controlPreviewImage").src = state.controlPreviewObjectUrl;
        $("#controlPreview").classList.add("has-image");
      } catch (_) { /* quick preview is optional */ }
      finally { state.controlPreviewBusy = false; }
    }
    if (state.view === "control" && state.controlPreviewLive && !document.hidden) state.screenTimer = window.setTimeout(captureControlPreview, 3200);
  }

  async function clickPreview(event) {
    const image = event.currentTarget;
    if (!image.naturalWidth) return;
    const rect = image.getBoundingClientRect();
    const x = Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width));
    const y = Math.max(0, Math.min(1, (event.clientY - rect.top) / rect.height));
    try {
      await post("/api/click_at", { x: x, y: y, button: "left", count: 1 });
      toast("Клик выполнен");
    } catch (error) { toast(formatError(error), "error"); }
  }

  let moveX = 0;
  let moveY = 0;
  let moving = false;
  let moveTimer = 0;

  function queueMove() {
    if (moving || (!moveX && !moveY)) return;
    const dx = Math.max(-300, Math.min(300, Math.round(moveX)));
    const dy = Math.max(-300, Math.min(300, Math.round(moveY)));
    if (!dx && !dy) return;
    moveX = 0;
    moveY = 0;
    moving = true;
    post("/api/move", { dx: dx, dy: dy }).catch((error) => toast(formatError(error), "error")).finally(() => {
      moving = false;
      if (moveX || moveY) moveTimer = window.setTimeout(queueMove, 8);
    });
  }

  function installTouchpad() {
    const pad = $("#touchpad");
    let activePointer = null;
    let lastX = 0;
    let lastY = 0;
    pad.addEventListener("pointerdown", (event) => {
      if (activePointer !== null) return;
      activePointer = event.pointerId;
      lastX = event.clientX;
      lastY = event.clientY;
      pad.setPointerCapture(event.pointerId);
    });
    pad.addEventListener("pointermove", (event) => {
      if (event.pointerId !== activePointer) return;
      const sensitivity = event.pointerType === "touch" ? 1.65 : 1.25;
      moveX += (event.clientX - lastX) * sensitivity;
      moveY += (event.clientY - lastY) * sensitivity;
      lastX = event.clientX;
      lastY = event.clientY;
      queueMove();
    });
    const release = (event) => {
      if (event.pointerId === activePointer) activePointer = null;
    };
    pad.addEventListener("pointerup", release);
    pad.addEventListener("pointercancel", release);
    pad.addEventListener("wheel", (event) => {
      event.preventDefault();
      const delta = Math.round(-event.deltaY / 80);
      if (delta) post("/api/scroll", { dy: Math.max(-50, Math.min(50, delta)) }).catch(() => {});
    }, { passive: false });
  }

  async function sendText(event) {
    event.preventDefault();
    const input = $("#typeInput");
    const text = input.value;
    if (!text) return;
    try {
      const result = await post("/api/type", { text: text });
      input.value = "";
      toast(result.detail || "Текст введён");
    } catch (error) { toast(formatError(error), "error"); }
  }

  async function sendKey(key) {
    try {
      await post("/api/key", { key: key });
      toast("Клавиши отправлены");
    } catch (error) { toast(formatError(error), "error"); }
  }

  async function loadFiles() {
    const list = $("#fileList");
    try {
      const result = await api("/api/files");
      const files = Array.isArray(result.files) ? result.files : [];
      list.textContent = "";
      if (!files.length) {
        const empty = document.createElement("p");
        empty.className = "empty-state";
        empty.textContent = "В папке обмена пока нет файлов";
        list.appendChild(empty);
        return;
      }
      files.forEach((file) => {
        const row = document.createElement("div");
        row.className = "file-row";
        const badge = document.createElement("span");
        badge.className = "file-icon";
        badge.appendChild(icon("folder"));
        const info = document.createElement("div");
        info.className = "file-info";
        const name = document.createElement("strong");
        name.textContent = file.name;
        const detail = document.createElement("small");
        detail.textContent = formatBytes(file.size) + " · " + formatTime(file.modified);
        info.appendChild(name);
        info.appendChild(detail);
        const actions = document.createElement("div");
        actions.className = "file-actions";
        const download = document.createElement("button");
        download.type = "button";
        download.className = "icon-button";
        download.setAttribute("aria-label", "Скачать " + file.name);
        download.appendChild(icon("download"));
        download.addEventListener("click", () => downloadFile(file.name));
        const remove = document.createElement("button");
        remove.type = "button";
        remove.className = "icon-button";
        remove.setAttribute("aria-label", "Удалить " + file.name);
        remove.appendChild(icon("trash"));
        remove.addEventListener("click", () => deleteFile(file.name));
        actions.appendChild(download);
        actions.appendChild(remove);
        row.appendChild(badge);
        row.appendChild(info);
        row.appendChild(actions);
        list.appendChild(row);
      });
    } catch (error) {
      list.textContent = "";
      const empty = document.createElement("p");
      empty.className = "empty-state";
      empty.textContent = formatError(error);
      list.appendChild(empty);
    }
  }

  async function downloadFile(name) {
    try {
      toast("Получаю файл с компьютера…");
      const response = await rawRequest("/api/download?name=" + encodeURIComponent(name), 120000);
      const blob = await response.blob();
      const url = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = url;
      link.download = name;
      document.body.appendChild(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 30000);
    } catch (error) { toast(formatError(error), "error"); }
  }

  async function deleteFile(name) {
    const accepted = await askConfirmation("Удалить файл?", name + " будет удалён из папки обмена на компьютере.", "Удалить");
    if (!accepted) return;
    try {
      await api("/api/files?name=" + encodeURIComponent(name), { method: "DELETE" });
      toast("Файл удалён");
      loadFiles();
    } catch (error) { toast(formatError(error), "error"); }
  }

  function uploadOne(file) {
    return new Promise((resolve, reject) => {
      const request = new XMLHttpRequest();
      request.open("POST", "/api/upload");
      request.setRequestHeader("Authorization", "Bearer " + state.token);
      request.responseType = "text";
      request.upload.addEventListener("progress", (event) => {
        if (!event.lengthComputable) return;
        const percent = Math.round((event.loaded / event.total) * 100);
        $("#uploadBar").value = percent;
        $("#uploadPercent").textContent = percent + "%";
      });
      request.addEventListener("load", () => {
        if (request.status === 401) { expireSession(); reject(new Error("Сеанс завершён")); return; }
        let payload = null;
        try { payload = JSON.parse(request.responseText); } catch (_) { /* empty */ }
        if (request.status >= 200 && request.status < 300) resolve(payload || {});
        else reject(new Error((payload && payload.error) || "Ошибка загрузки (" + request.status + ")"));
      });
      request.addEventListener("error", () => reject(new Error("Соединение прервалось во время загрузки")));
      const form = new FormData();
      form.append("file", file, file.name);
      request.send(form);
    });
  }

  async function uploadFiles(files) {
    if (!files.length) return;
    $("#uploadProgress").hidden = false;
    $("#uploadBar").value = 0;
    $("#uploadPercent").textContent = "0%";
    let uploaded = 0;
    try {
      for (const file of files) {
        await uploadOne(file);
        uploaded += 1;
      }
      toast(uploaded === 1 ? "Файл загружен на компьютер" : "Загружено файлов: " + uploaded);
      loadFiles();
    } catch (error) {
      toast(formatError(error), "error");
    } finally {
      $("#fileInput").value = "";
      window.setTimeout(() => { $("#uploadProgress").hidden = true; }, 700);
    }
  }

  async function loadSystem() {
    if (!state.appsLoaded) {
      try {
        const result = await api("/api/apps");
        renderApps(result.apps || []);
        state.appsLoaded = true;
      } catch (error) {
        $("#appGrid").textContent = formatError(error);
      }
    }
    try {
      const result = await api("/api/windows");
      renderWindows(result.windows || []);
    } catch (error) {
      $("#windowList").textContent = formatError(error);
    }
  }

  async function loadBrightness() {
    const slider = $("#brightnessSlider");
    const value = $("#brightnessValue");
    const hint = $("#brightnessHint");
    if (!slider || !value || !hint) return;
    try {
      const result = await api("/api/brightness");
      const supported = (Array.isArray(result.monitors) ? result.monitors : []).filter((item) => item && item.supported);
      if (!supported.length) {
        slider.disabled = true;
        value.textContent = "—";
        hint.textContent = result.detail || "Этот монитор не поддерживает управление яркостью.";
        return;
      }
      const level = Number(result.brightness);
      slider.disabled = false;
      if (Number.isFinite(level)) {
        slider.value = String(Math.max(0, Math.min(100, Math.round(level))));
        value.textContent = Math.round(level) + "%";
      }
      const names = supported.map((item) => "монитор " + item.index).join(", ");
      hint.textContent = "Управляется: " + names + ". Изменения применяются сразу.";
    } catch (error) {
      slider.disabled = true;
      value.textContent = "—";
      hint.textContent = formatError(error);
    }
  }

  async function changeBrightness(level) {
    const slider = $("#brightnessSlider");
    const value = $("#brightnessValue");
    const hint = $("#brightnessHint");
    const clamped = Math.max(0, Math.min(100, Math.round(Number(level) || 0)));
    if (slider) slider.value = String(clamped);
    if (value) value.textContent = clamped + "%";
    try {
      const result = await post("/api/brightness", { level: clamped });
      if (hint) hint.textContent = result.detail || "Яркость изменена";
      toast(result.detail || "Яркость изменена");
    } catch (error) {
      toast(formatError(error), "error");
      loadBrightness();
    }
  }

  async function adjustBrightness(delta) {
    try {
      const result = await post("/api/brightness", { delta });
      const level = Number(result.brightness);
      const slider = $("#brightnessSlider");
      const value = $("#brightnessValue");
      const hint = $("#brightnessHint");
      if (Number.isFinite(level)) {
        if (slider) slider.value = String(Math.max(0, Math.min(100, Math.round(level))));
        if (value) value.textContent = Math.round(level) + "%";
      }
      if (hint) hint.textContent = result.detail || "Яркость изменена";
      toast(result.detail || "Яркость изменена");
    } catch (error) {
      toast(formatError(error), "error");
      loadBrightness();
    }
  }

  function renderApps(apps) {
    const grid = $("#appGrid");
    grid.textContent = "";
    const preferred = ["Браузер", "Проводник", "Блокнот", "Калькулятор", "Telegram", "Параметры"];
    const sorted = apps.slice().sort((a, b) => {
      const ai = preferred.findIndex((word) => (a.name || "").toLowerCase().includes(word.toLowerCase()));
      const bi = preferred.findIndex((word) => (b.name || "").toLowerCase().includes(word.toLowerCase()));
      return (ai < 0 ? 99 : ai) - (bi < 0 ? 99 : bi);
    }).slice(0, 18);
    if (!sorted.length) {
      const empty = document.createElement("p");
      empty.className = "empty-state";
      empty.textContent = "Приложения не найдены";
      grid.appendChild(empty);
      return;
    }
    sorted.forEach((app) => {
      const button = document.createElement("button");
      button.type = "button";
      button.className = "app-tile";
      const letter = document.createElement("span");
      letter.textContent = (app.name || "?").trim().charAt(0).toUpperCase() || "?";
      const label = document.createElement("span");
      label.textContent = app.name || app.exe || "Приложение";
      button.appendChild(letter);
      button.appendChild(label);
      button.addEventListener("click", () => openApplication(app.name));
      grid.appendChild(button);
    });
  }

  async function openApplication(name) {
    try {
      const result = await post("/api/apps/open", { name: name });
      toast(result.detail || "Приложение открыто");
    } catch (error) { toast(formatError(error), "error"); }
  }

  function renderWindows(windows) {
    const signature = JSON.stringify((windows || []).slice(0, 16).map((win) => [win.hwnd, win.title, win.process, win.minimized, win.maximized, win.topmost, win.foreground]));
    if (signature === state.windowsSignature) return;
    state.windowsSignature = signature;
    const list = $("#windowList");
    list.textContent = "";
    const visible = windows.slice(0, 16);
    if (!visible.length) {
      const empty = document.createElement("p");
      empty.className = "empty-state";
      empty.textContent = "Открытых окон не найдено";
      list.appendChild(empty);
      return;
    }
    visible.forEach((win) => {
      const row = document.createElement("div");
      row.className = "window-row";
      row.appendChild(icon("window"));
      const info = document.createElement("div");
      info.className = "window-info";
      const title = document.createElement("strong");
      title.textContent = win.title || "Без названия";
      const process = document.createElement("small");
      process.textContent = win.process || "";
      info.appendChild(title);
      info.appendChild(process);
      row.appendChild(info);
      const actions = document.createElement("div");
      actions.className = "window-actions";
      const addAction = (name, label, handler, disabled) => {
        const button = document.createElement("button");
        button.type = "button";
        button.className = "icon-button";
        button.title = label;
        button.setAttribute("aria-label", label);
        button.appendChild(icon(name));
        button.disabled = Boolean(disabled);
        button.addEventListener("click", handler);
        actions.appendChild(button);
      };
      addAction("arrow", "Переключиться на окно", () => windowCommand("focus", win.title));
      addAction("minimize", "Свернуть окно", () => windowCommand("minimize", win.title), win.minimized);
      addAction("maximize", win.maximized ? "Восстановить окно" : "Развернуть окно", () => windowCommand(win.maximized ? "restore" : "maximize", win.title));
      addAction("close", "Закрыть окно", () => closeWindow(win.title));
      row.appendChild(actions);
      const tools = document.createElement("div");
      tools.className = "window-tools";
      const addTool = (label, handler, active) => {
        const button = document.createElement("button");
        button.type = "button";
        button.className = "secondary-button compact-button" + (active ? " active" : "");
        button.textContent = label;
        button.addEventListener("click", handler);
        tools.appendChild(button);
      };
      addTool("Слева", () => moveWindow(win.title, "current", "left_half"));
      addTool("Справа", () => moveWindow(win.title, "current", "right_half"));
      addTool("Монитор →", () => moveWindow(win.title, "next", "normal"));
      addTool(win.topmost ? "Снять поверх" : "Поверх окон", () => windowCommand(win.topmost ? "not_topmost" : "topmost", win.title), win.topmost);
      row.appendChild(tools);
      list.appendChild(row);
    });
  }

  async function windowCommand(action, title) {
    try {
      const result = await post("/api/windows/action", { action: action, title: title });
      toast(result.detail || "Готово");
      state.windowsSignature = "";
      window.setTimeout(loadSystem, 350);
    } catch (error) { toast(formatError(error), "error"); }
  }

  async function closeWindow(title) {
    const accepted = await askConfirmation("Закрыть окно?", "Окно «" + title + "» может запросить сохранение несохранённых данных.", "Закрыть окно");
    if (accepted) windowCommand("close", title);
  }

  async function moveWindow(title, monitor, mode) {
    try {
      const result = await post("/api/windows/move", { title: title, monitor: monitor, mode: mode });
      toast(result.detail || "Окно перемещено");
      state.windowsSignature = "";
      window.setTimeout(loadSystem, 350);
    } catch (error) {
      toast(formatError(error), "error");
    }
  }

  async function loadRemote(showError) {
    window.clearTimeout(state.remoteTimer);
    if (!state.token) return;
    try {
      const result = await api("/api/web-remote");
      state.remote = result;
      renderRemote(result);
      if (result.state === "downloading" || result.state === "starting" || result.state === "reconnecting") {
        state.remoteTimer = window.setTimeout(() => loadRemote(false), 1100);
      }
    } catch (error) {
      if (showError) toast(formatError(error), "error");
    }
  }

  function renderRemote(remote) {
    const badge = $("#remoteState");
    const message = $("#remoteMessage");
    const box = $("#remoteLinkBox");
    const start = $("#remoteStart");
    const stop = $("#remoteStop");
    const busy = remote.state === "downloading" || remote.state === "starting" || remote.state === "reconnecting";
    badge.className = "remote-state" + (remote.online ? " online" : busy ? " busy" : remote.state === "error" ? " error" : "");
    $("i", badge).textContent = "";
    const badgeText = remote.online ? "Работает" : remote.state === "reconnecting" ? "Переподключается" : busy ? "Подключается" : remote.state === "error" ? "Ошибка" : "Выключен";
    badge.lastChild.textContent = " " + badgeText;
    message.textContent = (remote.message || "") + (remote.online && remote.provider ? " · " + remote.provider : "");
    box.hidden = !remote.online;
    if (remote.online && remote.url) $("#remoteUrl").value = remote.url;
    start.hidden = remote.online || busy;
    stop.hidden = !(remote.online || busy);
    start.disabled = busy;
  }

  async function startRemote() {
    const start = $("#remoteStart");
    start.disabled = true;
    try {
      const result = await post("/api/web-remote/start", {});
      state.remote = result;
      renderRemote(result);
      loadRemote(true);
    } catch (error) {
      start.disabled = false;
      toast(formatError(error), "error");
    }
  }

  async function stopRemote() {
    try {
      const result = await post("/api/web-remote/stop", {});
      state.remote = result;
      renderRemote(result);
      toast("Внешний доступ выключен");
    } catch (error) { toast(formatError(error), "error"); }
  }

  async function copyRemote() {
    const input = $("#remoteUrl");
    if (!input.value) return;
    try {
      await navigator.clipboard.writeText(input.value);
      toast("Ссылка скопирована");
    } catch (_) {
      input.focus();
      input.select();
      const copied = document.execCommand("copy");
      toast(copied ? "Ссылка скопирована" : "Выделите ссылку и скопируйте вручную", copied ? undefined : "error");
    }
  }

  async function executeCommand(text) {
    const parts = String(text || "").split(/\s+(?:и\s+потом|и\s+затем|потом|затем)\s+|\s*;\s*|\s+и\s+(?=(?:открой|запусти|включи|выключи|сделай|поставь|переключи|найди|напиши|введи|сверни|перенеси|покажи|запомни|скажи|убавь|прибавь)\b)/i).map((part) => part.trim()).filter(Boolean);
    if (!parts.length) return;
    for (const part of parts) await executeSingleCommand(part);
  }

  async function executeSingleCommand(text) {
    let command = text.toLowerCase().replace(/[.,!?]/g, " ").replace(/\s+/g, " ").trim();
    command = command.replace(/^(?:эй[ ,]+)?джарвис[ ,]+/, "");
    if (!command) return;
    const siteMatch = command.match(/^(?:открой|запусти|перейди на|зайди на)\s+(?:сайт\s+|страницу\s+)?((?:https?:\/\/)?[a-z0-9.-]+\.[a-z]{2,}(?:\/\S*)?)$/i);
    if (siteMatch) {
      try {
        const result = await post("/api/open", { app: "web_open", query: siteMatch[1] });
        toast(result.detail || "Сайт открыт");
      } catch (error) { toast(formatError(error), "error"); }
      return;
    }
    const searchMatch = command.match(/^(?:найди|поищи|поиск)\s+(.+)$/);
    if (searchMatch) {
      const query = searchMatch[1].replace(/^в\s+(?:интернете|гугле|яндексе|сети|браузере)\s+/, "").trim();
      const youtube = /^(?:в\s+)?(?:ютубе|youtube)\s+/.test(query);
      const cleanQuery = query.replace(/^(?:в\s+)?(?:ютубе|youtube)\s+/, "").trim();
      try {
        const result = await post("/api/open", { app: youtube ? "youtube_search" : "web_search", query: cleanQuery });
        toast(result.detail || "Поиск открыт");
      } catch (error) { toast(formatError(error), "error"); }
      return;
    }
    const typeMatch = text.match(/^(?:напиши|напечатай|введи|набери)\s+(.+)$/i);
    if (typeMatch) {
      try {
        const result = await post("/api/type", { text: typeMatch[1] });
        toast(result.detail || "Текст введён");
      } catch (error) { toast(formatError(error), "error"); }
      return;
    }
    if (/^(?:который час|сколько времени|время)$/.test(command)) {
      toast("Сейчас " + new Date().toLocaleTimeString("ru-RU", { hour: "2-digit", minute: "2-digit" }));
      return;
    }
    if (/^(?:статус|состояние (?:пк|компьютера|системы))$/.test(command)) {
      const data = state.dashboard || {};
      const stats = data.stats || {};
      toast("ЦП " + Math.round(Number(stats.cpu_percent) || 0) + "%, память " + Math.round(Number(stats.mem_percent) || 0) + "%, аптайм " + formatDuration(stats.uptime));
      return;
    }
    const routineMatch = command.match(/^(?:запусти|выполни)\s+(?:сценарий|рутину)\s+(.+)$/);
    if (routineMatch) {
      const wanted = routineMatch[1].trim();
      try {
        const result = await post("/api/routines/run", { name: wanted });
        toast(result.detail || "Сценарий выполнен");
        refreshDashboard(true);
      } catch (error) { toast(formatError(error), "error"); }
      return;
    }
    const memoryMatch = command.match(/^запомни(?:,?\s+что)?\s+(.+)$/);
    if (memoryMatch) {
      try {
        const result = await post("/api/memory", { text: memoryMatch[1].trim() });
        toast(result.detail || "Запомнил");
      } catch (error) { toast(formatError(error), "error"); }
      return;
    }
    if (/^(?:что ты помнишь|покажи память|список памяти)$/.test(command)) {
      try {
        const result = await api("/api/memory");
        const notes = Array.isArray(result.notes) ? result.notes : [];
        toast(notes.length ? "Помню: " + notes.slice(0, 5).map((note) => note.text).join(" · ") : "Память пока пуста");
      } catch (error) { toast(formatError(error), "error"); }
      return;
    }
    const openMatch = command.match(/^(?:джарвис[ ,]+)?(?:открой|запусти)\s+(.+)$/);
    if (openMatch) {
      const target = openMatch[1].trim();
      const siteApps = { "браузер": "browser", "ютуб": "youtube", "youtube": "youtube", "телеграм": "telegram", "telegram": "telegram" };
      if (siteApps[target]) {
        try {
          const result = await post("/api/open", { app: siteApps[target], query: "" });
          toast(result.detail || "Готово");
        } catch (error) { toast(formatError(error), "error"); }
        return;
      }
      try {
        const result = await post("/api/apps/open", { name: target });
        toast(result.detail || "Приложение открыто");
      } catch (error) { toast(formatError(error), "error"); }
      return;
    }
    if (/заблок/.test(command)) { performAction("lock"); return; }
    if (/скриншот/.test(command)) { performAction("screenshot"); return; }
    if (/сверни.*(?:окн|все)/.test(command)) { performAction("show_desktop"); return; }
    if (/отмен.*(?:выключ|перезагруз)/.test(command)) { performAction("cancel_shutdown"); return; }
    if (/^(?:скопируй|получи|возьми).*(?:буфер|с пк|с компьютера)/.test(command)) { await getClipboard(); return; }
    const levelMatch = command.match(/(?:громкость|звук)\s+(?:на\s+)?(\d{1,3})\s*(?:%|процент(?:а|ов)?)?$/);
    if (levelMatch) { await changeVolume(Math.max(0, Math.min(100, Number(levelMatch[1])))); return; }
    const brightnessMatch = command.match(/(?:яркость|свет)\s+(?:на\s+)?(\d{1,3})\s*(?:%|процент(?:а|ов)?)?$/);
    if (brightnessMatch) { await changeBrightness(Math.max(0, Math.min(100, Number(brightnessMatch[1])))); return; }
    if (/ярче|ярчи|ярчей|светлее|светлей|поприбавь свет|увеличь яркость|подними яркость|прибавь яркость/.test(command)) { await adjustBrightness(10); return; }
    if (/темнее|потемнее|темней|мрачнее|убавь свет|уменьши яркость|снизь яркость|опусти яркость/.test(command)) { await adjustBrightness(-10); return; }
    if (/включи.*(?:музык|яндекс музык)/.test(command)) {
      try {
        const result = await post("/api/open", { app: "yandex_music_play", query: "" });
        toast(result.detail || "Музыка включена");
      } catch (error) { toast(formatError(error), "error"); }
      return;
    }
    if (/выключи (?:звук|музыку)/.test(command)) { await setMute(true); return; }
    if (/включи звук/.test(command)) { await setMute(false); return; }
    if (/громче/.test(command)) { await changeVolume(Math.min(100, Number($("#volumeSlider").value) + 10)); return; }
    if (/тише/.test(command)) { await changeVolume(Math.max(0, Number($("#volumeSlider").value) - 10)); return; }
    if (/(пауз|продолж|играй|останови музык)/.test(command)) { sendMedia("playpause"); return; }
    if (/следующ.*(?:трек|песн)|переключи трек/.test(command)) { sendMedia("nexttrack"); return; }
    if (/предыдущ.*(?:трек|песн)/.test(command)) { sendMedia("prevtrack"); return; }
    if (/спящ|усыпи/.test(command)) { performAction("sleep"); return; }
    if (/перезагруз/.test(command)) { performAction("restart"); return; }
    if (/выключи (?:пк|компьютер)|заверши работу/.test(command)) { performAction("shutdown"); return; }
    toast("Не понял команду. Попробуйте: «заблокируй компьютер», «открой браузер», «сделай громче».", "error");
  }

  async function setMute(value) {
    try {
      const result = await post("/api/volume", { mute: value });
      const volume = state.dashboard && state.dashboard.volume;
      renderVolume({ level: volume ? volume.level : Number($("#volumeSlider").value), muted: Boolean(result.muted) });
      toast(result.detail || (value ? "Звук выключен" : "Звук включён"));
    } catch (error) { toast(formatError(error), "error"); }
  }

  function chooseVoiceTranscript(results) {
    const action = /(?:открой|запусти|включи|выключи|сделай|поставь|переключи|найди|напиши|введи|сверни|заблокируй|скриншот|громче|тише|ярче|темнее|яркость|запомни|сценарий|монитор)/i;
    let best = results[0] ? results[0].transcript : "";
    let score = -1;
    for (let index = 0; index < results.length; index += 1) {
      const candidate = results[index] && results[index].transcript ? results[index].transcript.trim() : "";
      if (!candidate) continue;
      const value = (action.test(candidate) ? 4 : 0) + (/джарвис|jarvis|гемини/i.test(candidate) ? 1 : 0) + Math.min(candidate.length, 80) / 100 - index * 0.05;
      if (value > score) { score = value; best = candidate; }
    }
    return best;
  }

  function startVoice() {
    const Recognition = window.SpeechRecognition || window.webkitSpeechRecognition;
    if (!Recognition) { toast("Голосовой ввод не поддерживается этим браузером", "error"); return; }
    if (state.recognition) {
      try { state.recognition.stop(); } catch (_) { /* already stopped */ }
      return;
    }
    const recognition = new Recognition();
    state.recognition = recognition;
    recognition.lang = "ru-RU";
    recognition.interimResults = false;
    recognition.maxAlternatives = 5;
    const button = $("#voiceButton");
    button.classList.add("listening");
    toast("Слушаю…");
    recognition.addEventListener("result", (event) => {
      const phrase = chooseVoiceTranscript(event.results[0]);
      $("#commandInput").value = phrase;
      executeCommand(phrase);
    });
    recognition.addEventListener("error", (event) => {
      if (event.error !== "aborted") toast("Не удалось распознать речь: " + event.error, "error");
    });
    recognition.addEventListener("end", () => {
      button.classList.remove("listening");
      state.recognition = null;
    });
    try { recognition.start(); } catch (error) {
      state.recognition = null;
      button.classList.remove("listening");
      toast("Не удалось включить микрофон", "error");
    }
  }

  function installEvents() {
    $("#loginForm").addEventListener("submit", login);
    $("#pinInput").addEventListener("input", (event) => {
      event.target.value = event.target.value.replace(/\D/g, "").slice(0, 12);
    });
    $("#togglePin").addEventListener("click", () => {
      const input = $("#pinInput");
      input.type = input.type === "password" ? "text" : "password";
      $("#togglePin").setAttribute("aria-label", input.type === "password" ? "Показать PIN" : "Скрыть PIN");
    });
    $("#logoutButton").addEventListener("click", logout);
    $("#menuButton").addEventListener("click", openSidebar);
    $("#sidebarScrim").addEventListener("click", closeSidebar);
    $$(".nav-item, .dock-item").forEach((item) => item.addEventListener("click", () => switchView(item.dataset.view)));
    $("#profileButton").addEventListener("click", () => switchView("settings"));
    $("#commandForm").addEventListener("submit", (event) => {
      event.preventDefault();
      const input = $("#commandInput");
      executeCommand(input.value);
      input.value = "";
    });
    if (!(window.SpeechRecognition || window.webkitSpeechRecognition)) $("#voiceButton").hidden = true;
    else $("#voiceButton").addEventListener("click", startVoice);
    $$(".quick-action").forEach((button) => button.addEventListener("click", () => performAction(button.dataset.action)));
    $$("[data-action]").forEach((button) => {
      if (button.classList.contains("quick-action")) return;
      button.addEventListener("click", () => performAction(button.dataset.action));
    });
    $$("[data-media]").forEach((button) => button.addEventListener("click", () => sendMedia(button.dataset.media)));
    $("#refreshActivity").addEventListener("click", () => refreshDashboard(false));
    $("#screenImage").addEventListener("click", clickPreview);
    $("#controlPreviewImage").addEventListener("click", clickPreview);
    $("#controlPreviewToggle").addEventListener("click", () => {
      state.controlPreviewLive = !state.controlPreviewLive;
      updatePreviewToggle();
      if (state.controlPreviewLive) captureControlPreview();
      else window.clearTimeout(state.screenTimer);
    });
    $("#screenQuality").addEventListener("change", (event) => {
      state.screenQualityMode = event.target.value;
      state.screenDelay = state.screenQualityMode === "eco" ? 1700 : state.screenQualityMode === "balanced" ? 1100 : 900;
      if (state.view === "screen" && state.screenLive) captureScreen();
    });
    $("#screenLiveToggle").addEventListener("click", () => {
      state.screenLive = !state.screenLive;
      $("#screenLiveToggle").classList.toggle("active", state.screenLive);
      $("#screenLiveToggle").lastChild.textContent = state.screenLive ? " Поток включён" : " Поток остановлен";
      if (state.screenLive) captureScreen(); else window.clearTimeout(state.screenTimer);
    });
    $("#fullscreenButton").addEventListener("click", () => {
      const frame = $("#screenFrame");
      if (document.fullscreenElement) document.exitFullscreen();
      else if (frame.requestFullscreen) frame.requestFullscreen().catch(() => toast("Полноэкранный режим недоступен", "error"));
    });
    installTouchpad();
    $("#typeForm").addEventListener("submit", sendText);
    $$("[data-key]").forEach((button) => button.addEventListener("click", () => sendKey(button.dataset.key)));
    $("#clipboardGet").addEventListener("click", getClipboard);
    $("#clipboardSend").addEventListener("click", sendClipboard);
    $("#clipboardCopy").addEventListener("click", copyClipboardToBrowser);
    $("#clipboardHistoryRefresh").addEventListener("click", loadClipboardHistory);
    $("#fileInput").addEventListener("change", (event) => uploadFiles(Array.from(event.target.files || [])));
    $("#refreshFiles").addEventListener("click", loadFiles);
    $("#refreshSystem").addEventListener("click", loadSystem);
    $("#volumeSlider").addEventListener("input", (event) => { $("#volumeValue").textContent = event.target.value + "%"; });
    $("#volumeSlider").addEventListener("change", (event) => changeVolume(event.target.value));
    $("#muteButton").addEventListener("click", toggleMute);
    $("#appVolumeSlider").addEventListener("input", (event) => { $("#appVolumeValue").textContent = event.target.value + "%"; });
    $("#appVolumeApply").addEventListener("click", applyAppVolume);
    $("#appMuteButton").addEventListener("click", muteApp);
    $("#brightnessSlider").addEventListener("input", (event) => { $("#brightnessValue").textContent = event.target.value + "%"; });
    $("#brightnessSlider").addEventListener("change", (event) => changeBrightness(event.target.value));
    $("#routineNew").addEventListener("click", () => { resetRoutineBuilder(); $("#routineName").focus(); });
    $("#routineCancel").addEventListener("click", () => resetRoutineBuilder());
    $("#addRoutineStep").addEventListener("click", () => addRoutineStep());
    $("#routineSave").addEventListener("click", saveRoutine);
    $("#memoryForm").addEventListener("submit", addMemory);
    $("#accentA").addEventListener("input", () => applyPalette($("#accentA").value, $("#accentB").value, true));
    $("#accentB").addEventListener("input", () => applyPalette($("#accentA").value, $("#accentB").value, true));
    $$("#palettePresets .palette-dot").forEach((button) => button.addEventListener("click", () => applyPalette(button.dataset.accent, button.dataset.accent2, true)));
    $("#paletteReset").addEventListener("click", () => applyPalette("#5de7ff", "#9875ff", true));
    $("#installPwa").addEventListener("click", installPwa);
    $("#remoteStart").addEventListener("click", startRemote);
    $("#remoteStop").addEventListener("click", stopRemote);
    $("#copyRemoteUrl").addEventListener("click", copyRemote);
    $("#confirmCancel").addEventListener("click", () => resolveConfirmation(false));
    $("#confirmAccept").addEventListener("click", () => resolveConfirmation(true));
    $("#confirmDialog").addEventListener("cancel", (event) => { event.preventDefault(); resolveConfirmation(false); });
    $("#screenshotClose").addEventListener("click", closeScreenshot);
    $("#screenshotDialog").addEventListener("cancel", (event) => { event.preventDefault(); closeScreenshot(); });
    $("#screenshotDialog").addEventListener("click", (event) => { if (event.target === event.currentTarget) closeScreenshot(); });
    document.addEventListener("visibilitychange", () => {
      if (document.hidden) {
        window.clearTimeout(state.dashboardTimer);
        window.clearTimeout(state.screenTimer);
        return;
      }
      if (!state.token) return;
      refreshDashboard(true);
      if (state.view === "screen" && state.screenLive) captureScreen();
      if (state.view === "control" && state.controlPreviewLive) captureControlPreview();
    });
  }

  function startAtmosphere() {
    // The background is rendered by CSS gradients. The old animated canvas
    // redrew three radial gradients and dozens of particles every frame,
    // which noticeably slowed phones and added input lag.
    const canvas = $("#atmosphere");
    if (canvas) canvas.setAttribute("aria-hidden", "true");
  }

  function init() {
    loadPalette();
    installEvents();
    updatePreviewToggle();
    resetRoutineBuilder();
    startAtmosphere();
    updateClock();
    if ("serviceWorker" in navigator) {
      navigator.serviceWorker.register("/sw.js").catch(() => {});
    }
    window.addEventListener("offline", () => setOffline(true));
    window.addEventListener("online", () => setOffline(false));
    window.addEventListener("beforeinstallprompt", (event) => {
      event.preventDefault();
      deferredInstallPrompt = event;
      const button = $("#installPwa");
      if (button) button.hidden = false;
    });
    window.addEventListener("appinstalled", () => {
      deferredInstallPrompt = null;
      const button = $("#installPwa");
      if (button) button.hidden = true;
    });
    if (!navigator.onLine) setOffline(true);
    if (state.token) enterApp();
    else showLogin();
  }

  init();
})();
