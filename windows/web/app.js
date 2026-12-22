(function () {
  "use strict";

  const $ = (selector, root) => (root || document).querySelector(selector);
  const $$ = (selector, root) => Array.from((root || document).querySelectorAll(selector));
  const state = {
    token: sessionStorage.getItem("jarvis_session") || "",
    view: "dashboard",
    dashboard: null,
    info: null,
    remote: null,
    remoteTimer: 0,
    dashboardTimer: 0,
    clockTimer: 0,
    screenTimer: 0,
    screenLive: true,
    screenBusy: false,
    screenObjectUrl: "",
    controlPreviewBusy: false,
    controlPreviewObjectUrl: "",
    confirmResolve: null,
    recognition: null,
    appsLoaded: false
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
    if (error.name === "TypeError") return "Нет связи с компьютером. Проверьте, что сервер и интернет работают.";
    return error.message || "Операция не выполнена";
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
    const headers = Object.assign({ "Accept": "application/json" }, opts.headers || {});
    if (state.token) headers.Authorization = "Bearer " + state.token;
    if (opts.json !== undefined) {
      headers["Content-Type"] = "application/json";
      opts.body = JSON.stringify(opts.json);
      delete opts.json;
    }
    opts.headers = headers;
    let response;
    try {
      response = await fetch(path, opts);
    } catch (error) {
      const networkError = new Error("Нет связи с компьютером");
      networkError.name = "TypeError";
      throw networkError;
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

  async function rawRequest(path) {
    let response;
    try {
      response = await fetch(path, { headers: { Authorization: "Bearer " + state.token }, cache: "no-store" });
    } catch (_) {
      throw new Error("Нет связи с компьютером");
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
    window.clearInterval(state.dashboardTimer);
    window.clearInterval(state.clockTimer);
    window.clearTimeout(state.screenTimer);
    window.clearTimeout(state.remoteTimer);
    state.dashboardTimer = 0;
    state.screenTimer = 0;
  }

  async function enterApp() {
    $("#loginScreen").hidden = true;
    $("#appShell").hidden = false;
    updateClock();
    state.clockTimer = window.setInterval(updateClock, 1000);
    try {
      const results = await Promise.all([api("/api/info"), api("/api/dashboard")]);
      state.info = results[0];
      renderInfo();
      applyDashboard(results[1]);
      await loadRemote(false);
      const requested = location.hash.replace("#", "");
      switchView($$(".nav-item").some((item) => item.dataset.view === requested) ? requested : "dashboard");
      state.dashboardTimer = window.setInterval(() => {
        if (!document.hidden && state.token) refreshDashboard(true);
      }, 2200);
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
    if (!$$(".nav-item").some((item) => item.dataset.view === name)) name = "dashboard";
    state.view = name;
    $$(".nav-item").forEach((item) => item.classList.toggle("active", item.dataset.view === name));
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
    if (name === "control") captureControlPreview();
    if (name === "files") loadFiles();
    if (name === "system") loadSystem();
    if (name === "settings") { renderInfo(); loadRemote(false); }
  }

  function openSidebar() {
    $("#sidebar").classList.add("open");
    $("#sidebarScrim").hidden = false;
  }

  function closeSidebar() {
    $("#sidebar").classList.remove("open");
    $("#sidebarScrim").hidden = true;
  }

  async function refreshDashboard(silent) {
    try {
      const data = await api("/api/dashboard");
      applyDashboard(data);
      if (state.view === "system") renderWindows(data.windows || []);
    } catch (error) {
      if (!silent && state.token) toast(formatError(error), "error");
    }
  }

  function setGauge(id, value) {
    const numeric = Math.max(0, Math.min(100, Number(value) || 0));
    const gauge = $("#" + id + "Gauge");
    gauge.style.setProperty("--value", numeric.toFixed(1));
  }

  function applyDashboard(data) {
    state.dashboard = data;
    const stats = data.stats || {};
    const cpu = Number(stats.cpu_percent);
    const ram = Number(stats.mem_percent);
    const diskTotal = Number(stats.disk_total);
    const diskFree = Number(stats.disk_free);
    const diskUsed = diskTotal > 0 ? ((diskTotal - diskFree) / diskTotal) * 100 : NaN;
    $("#cpuValue").textContent = Number.isFinite(cpu) ? Math.round(cpu) : "—";
    setGauge("cpu", cpu);
    $("#cpuDetail").textContent = (stats.cpu_count || "—") + " логических ядер";
    $("#ramValue").textContent = Number.isFinite(ram) ? Math.round(ram) : "—";
    setGauge("ram", ram);
    $("#ramDetail").textContent = formatBytes(stats.mem_used) + " из " + formatBytes(stats.mem_total);
    $("#diskValue").textContent = Number.isFinite(diskUsed) ? Math.round(diskUsed) : "—";
    setGauge("disk", diskUsed);
    $("#diskDetail").textContent = "Свободно " + formatBytes(diskFree);
    $("#uptimeValue").textContent = formatDuration(stats.uptime);
    const monitors = Array.isArray(data.monitors) ? data.monitors.length : 0;
    $("#monitorDetail").textContent = monitors ? monitors + " " + plural(monitors, "монитор", "монитора", "мониторов") : "Дисплеи не обнаружены";
    $("#lastUpdate").textContent = "Обновлено " + new Date().toLocaleTimeString("ru-RU", { hour: "2-digit", minute: "2-digit", second: "2-digit" });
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
    $("#mediaTitle").textContent = available ? (media.title || media.detail || "Медиа запущено") : "Ничего не воспроизводится";
    $("#mediaArtist").textContent = available ? [media.artist, media.app].filter(Boolean).join(" · ") || "Активный медиаплеер" : "Запустите музыку на компьютере";
    $("#mediaSource").textContent = available ? (media.app || "SMTC") : "Нет сигнала";
    const play = $("[data-media='play_pause']");
    if (play) setIcon(play, media && media.playing === false ? "play" : "pause");
  }

  function renderActivity(items) {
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
    try {
      const result = await post("/api/action", { action: action });
      toast(successText || result.detail || "Команда выполнена");
      refreshDashboard(true);
      return true;
    } catch (error) {
      toast(formatError(error), "error");
      return false;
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
    if (state.view !== "screen" || !state.screenLive || !state.token) return;
    if (!state.screenBusy) {
      state.screenBusy = true;
      try {
        const response = await rawRequest("/api/screen?quality=62&max_width=1440");
        const blob = await response.blob();
        if (state.screenObjectUrl) URL.revokeObjectURL(state.screenObjectUrl);
        state.screenObjectUrl = URL.createObjectURL(blob);
        $("#screenImage").src = state.screenObjectUrl;
        $("#screenFrame").classList.add("has-image");
        $("#screenStatus").textContent = "Кадр обновлён " + new Date().toLocaleTimeString("ru-RU");
      } catch (error) {
        $("#screenStatus").textContent = formatError(error);
      } finally {
        state.screenBusy = false;
      }
    }
    if (state.view === "screen" && state.screenLive) state.screenTimer = window.setTimeout(captureScreen, 1100);
  }

  async function captureControlPreview() {
    window.clearTimeout(state.screenTimer);
    if (state.view !== "control" || !state.token) return;
    if (!state.controlPreviewBusy) {
      state.controlPreviewBusy = true;
      try {
        const response = await rawRequest("/api/screen?quality=45&max_width=900");
        const blob = await response.blob();
        if (state.controlPreviewObjectUrl) URL.revokeObjectURL(state.controlPreviewObjectUrl);
        state.controlPreviewObjectUrl = URL.createObjectURL(blob);
        $("#controlPreviewImage").src = state.controlPreviewObjectUrl;
        $("#controlPreview").classList.add("has-image");
      } catch (_) { /* quick preview is optional */ }
      finally { state.controlPreviewBusy = false; }
    }
    if (state.view === "control") state.screenTimer = window.setTimeout(captureControlPreview, 2800);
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
      const response = await rawRequest("/api/download?name=" + encodeURIComponent(name));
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
      const title = document.createElement("strong");
      title.textContent = win.title || "Без названия";
      const process = document.createElement("small");
      process.textContent = win.process || "";
      info.appendChild(title);
      info.appendChild(process);
      const focus = document.createElement("button");
      focus.type = "button";
      focus.className = "secondary-button";
      focus.textContent = "Открыть";
      focus.addEventListener("click", () => windowCommand("focus", win.title));
      const close = document.createElement("button");
      close.type = "button";
      close.className = "icon-button";
      close.setAttribute("aria-label", "Закрыть окно");
      close.appendChild(icon("close"));
      close.addEventListener("click", () => closeWindow(win.title));
      row.appendChild(info);
      row.appendChild(focus);
      row.appendChild(close);
      list.appendChild(row);
    });
  }

  async function windowCommand(action, title) {
    try {
      const result = await post("/api/windows/action", { action: action, title: title });
      toast(result.detail || "Готово");
    } catch (error) { toast(formatError(error), "error"); }
  }

  async function closeWindow(title) {
    const accepted = await askConfirmation("Закрыть окно?", "Окно «" + title + "» может запросить сохранение несохранённых данных.", "Закрыть окно");
    if (accepted) windowCommand("close", title);
  }

  async function loadRemote(showError) {
    window.clearTimeout(state.remoteTimer);
    if (!state.token) return;
    try {
      const result = await api("/api/web-remote");
      state.remote = result;
      renderRemote(result);
      if (result.state === "downloading" || result.state === "starting") {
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
    const busy = remote.state === "downloading" || remote.state === "starting";
    badge.className = "remote-state" + (remote.online ? " online" : busy ? " busy" : remote.state === "error" ? " error" : "");
    $("i", badge).textContent = "";
    const badgeText = remote.online ? "Работает" : busy ? "Подключается" : remote.state === "error" ? "Ошибка" : "Выключен";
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
    const parts = String(text || "").split(/\s+(?:и\s+потом|и\s+затем|потом|затем)\s+|\s*;\s*|\s+и\s+/i).map((part) => part.trim()).filter(Boolean);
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
    recognition.maxAlternatives = 1;
    const button = $("#voiceButton");
    button.classList.add("listening");
    toast("Слушаю…");
    recognition.addEventListener("result", (event) => {
      const phrase = event.results[0][0].transcript;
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
    $$(".nav-item").forEach((item) => item.addEventListener("click", () => switchView(item.dataset.view)));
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
    $("#fileInput").addEventListener("change", (event) => uploadFiles(Array.from(event.target.files || [])));
    $("#refreshFiles").addEventListener("click", loadFiles);
    $("#refreshSystem").addEventListener("click", loadSystem);
    $("#volumeSlider").addEventListener("input", (event) => { $("#volumeValue").textContent = event.target.value + "%"; });
    $("#volumeSlider").addEventListener("change", (event) => changeVolume(event.target.value));
    $("#muteButton").addEventListener("click", toggleMute);
    $("#remoteStart").addEventListener("click", startRemote);
    $("#remoteStop").addEventListener("click", stopRemote);
    $("#copyRemoteUrl").addEventListener("click", copyRemote);
    $("#confirmCancel").addEventListener("click", () => resolveConfirmation(false));
    $("#confirmAccept").addEventListener("click", () => resolveConfirmation(true));
    $("#confirmDialog").addEventListener("cancel", (event) => { event.preventDefault(); resolveConfirmation(false); });
    document.addEventListener("visibilitychange", () => {
      if (!document.hidden && state.token && state.view === "screen" && state.screenLive) captureScreen();
      if (!document.hidden && state.token && state.view === "control") captureControlPreview();
    });
  }

  function startAtmosphere() {
    const canvas = $("#atmosphere");
    const context = canvas.getContext("2d", { alpha: true });
    if (!context) return;
    const reduced = window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    const particles = [];
    let width = 0;
    let height = 0;
    let pixelRatio = 1;
    function resize() {
      pixelRatio = Math.min(window.devicePixelRatio || 1, 1.6);
      width = window.innerWidth;
      height = window.innerHeight;
      canvas.width = Math.round(width * pixelRatio);
      canvas.height = Math.round(height * pixelRatio);
      context.setTransform(pixelRatio, 0, 0, pixelRatio, 0, 0);
      if (!particles.length) {
        for (let i = 0; i < 38; i += 1) {
          particles.push({ x: Math.random() * width, y: Math.random() * height, r: Math.random() * 1.2 + 0.3, vx: (Math.random() - 0.5) * 0.08, vy: (Math.random() - 0.5) * 0.08, a: Math.random() * 0.3 + 0.08 });
        }
      }
    }
    function draw(time) {
      context.clearRect(0, 0, width, height);
      const t = (time || 0) / 1000;
      const blob = (x, y, radius, color) => {
        const gradient = context.createRadialGradient(x, y, 0, x, y, radius);
        gradient.addColorStop(0, color);
        gradient.addColorStop(1, "rgba(0,0,0,0)");
        context.fillStyle = gradient;
        context.fillRect(x - radius, y - radius, radius * 2, radius * 2);
      };
      blob(width * 0.17 + Math.sin(t * 0.09) * 45, height * 0.22, Math.max(width, height) * 0.42, "rgba(19,112,157,.11)");
      blob(width * 0.85 + Math.cos(t * 0.07) * 55, height * 0.65, Math.max(width, height) * 0.48, "rgba(80,55,168,.09)");
      blob(width * 0.5, height * 1.03, Math.max(width, height) * 0.35, "rgba(20,107,111,.07)");
      context.fillStyle = "#9edff5";
      particles.forEach((particle) => {
        if (!reduced) {
          particle.x += particle.vx;
          particle.y += particle.vy;
          if (particle.x < -5) particle.x = width + 5;
          if (particle.x > width + 5) particle.x = -5;
          if (particle.y < -5) particle.y = height + 5;
          if (particle.y > height + 5) particle.y = -5;
        }
        context.globalAlpha = particle.a;
        context.beginPath();
        context.arc(particle.x, particle.y, particle.r, 0, Math.PI * 2);
        context.fill();
      });
      context.globalAlpha = 1;
      if (!reduced) requestAnimationFrame(draw);
    }
    resize();
    window.addEventListener("resize", resize);
    draw(0);
  }

  function init() {
    installEvents();
    startAtmosphere();
    updateClock();
    if (state.token) enterApp();
    else showLogin();
  }

  init();
})();
