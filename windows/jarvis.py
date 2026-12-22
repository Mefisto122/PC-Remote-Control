"""JARVIS 4.0 - Windows automation modules.

ApplicationManager, MonitorManager, WindowManager, AudioManager, MediaManager,
FileManager and SystemManager built on ctypes + psutil (+ optional pycaw for volume).
Every operation returns a dict with a human-readable Russian ``detail`` and, where
possible, a ``verified`` flag from re-reading the real Windows state.
"""
from __future__ import annotations

import ctypes
import os
import queue
import re
import subprocess
import threading
import time
from ctypes import wintypes
from pathlib import Path

try:
    import psutil
except Exception:  # pragma: no cover
    psutil = None

try:
    import pyautogui
except Exception:  # pragma: no cover
    pyautogui = None

IS_WINDOWS = os.name == "nt"

# ---------------------------------------------------------------------------
# DPI awareness (so window/monitor coordinates are physical pixels)
# ---------------------------------------------------------------------------

if IS_WINDOWS:
    try:
        ctypes.windll.user32.SetProcessDpiAwarenessContext(ctypes.c_void_p(-4))
    except Exception:
        try:
            ctypes.windll.shcore.SetProcessDpiAwareness(2)
        except Exception:
            try:
                ctypes.windll.user32.SetProcessDPIAware()
            except Exception:
                pass

user32 = ctypes.windll.user32 if IS_WINDOWS else None

# ---------------------------------------------------------------------------
# WinAPI declarations
# ---------------------------------------------------------------------------

LRESULT = ctypes.c_ssize_t
WNDENUMPROC = ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM) if IS_WINDOWS else None
MONITORENUMPROC = ctypes.WINFUNCTYPE(
    wintypes.BOOL, wintypes.HANDLE, wintypes.HDC, ctypes.POINTER(wintypes.RECT), wintypes.LPARAM
) if IS_WINDOWS else None

SW_RESTORE = 9
SW_SHOW = 5
SW_MAXIMIZE = 3
SW_MINIMIZE = 6
SWP_NOZORDER = 0x0004
SWP_NOACTIVATE = 0x0010
SWP_SHOWWINDOW = 0x0040
SWP_NOSIZE = 0x0001
SWP_NOMOVE = 0x0002
HWND_TOPMOST = -1
HWND_NOTOPMOST = -2
GWL_EXSTYLE = -20
WS_EX_TOPMOST = 0x0008
MONITOR_DEFAULTTONEAREST = 2
MONITORINFOF_PRIMARY = 1
WM_CLOSE = 0x0010
DWMWA_CLOAKED = 14
VK_MENU = 0x12
KEYEVENTF_KEYUP = 0x0002

if IS_WINDOWS:
    class MONITORINFOEXW(ctypes.Structure):
        _fields_ = [
            ("cbSize", wintypes.DWORD),
            ("rcMonitor", wintypes.RECT),
            ("rcWork", wintypes.RECT),
            ("dwFlags", wintypes.DWORD),
            ("szDevice", wintypes.WCHAR * 32),
        ]

    user32.GetWindowTextLengthW.argtypes = [wintypes.HWND]
    user32.GetWindowTextW.argtypes = [wintypes.HWND, wintypes.LPWSTR, ctypes.c_int]
    user32.IsWindowVisible.argtypes = [wintypes.HWND]
    user32.IsIconic.argtypes = [wintypes.HWND]
    user32.IsZoomed.argtypes = [wintypes.HWND]
    user32.GetWindowThreadProcessId.argtypes = [wintypes.HWND, ctypes.POINTER(wintypes.DWORD)]
    user32.GetWindowRect.argtypes = [wintypes.HWND, ctypes.POINTER(wintypes.RECT)]
    user32.SetWindowPos.argtypes = [wintypes.HWND, wintypes.HWND, ctypes.c_int, ctypes.c_int,
                                    ctypes.c_int, ctypes.c_int, wintypes.UINT]
    user32.GetWindowLongW.argtypes = [wintypes.HWND, ctypes.c_int]
    user32.GetWindowLongW.restype = ctypes.c_long
    user32.ShowWindow.argtypes = [wintypes.HWND, ctypes.c_int]
    user32.SetForegroundWindow.argtypes = [wintypes.HWND]
    user32.BringWindowToTop.argtypes = [wintypes.HWND]
    user32.PostMessageW.argtypes = [wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM]
    user32.MonitorFromWindow.argtypes = [wintypes.HWND, wintypes.DWORD]
    user32.MonitorFromWindow.restype = wintypes.HANDLE
    user32.GetMonitorInfoW.argtypes = [wintypes.HANDLE, ctypes.POINTER(MONITORINFOEXW)]
    try:
        dwmapi = ctypes.windll.dwmapi
        dwmapi.DwmGetWindowAttribute.argtypes = [wintypes.HWND, wintypes.DWORD, ctypes.c_void_p, wintypes.DWORD]
    except Exception:
        dwmapi = None


def _require_windows() -> None:
    if not IS_WINDOWS:
        raise RuntimeError("Функция доступна только в Windows")


def _norm(text: str) -> str:
    return (text or "").lower().replace("ё", "е").strip()


# ---------------------------------------------------------------------------
# MonitorManager
# ---------------------------------------------------------------------------

def _raw_monitors() -> list[dict]:
    _require_windows()
    found: list[dict] = []

    def _cb(hmon, hdc, rect, lparam):
        info = MONITORINFOEXW()
        info.cbSize = ctypes.sizeof(MONITORINFOEXW)
        if user32.GetMonitorInfoW(hmon, ctypes.byref(info)):
            found.append({
                "hmon": int(hmon),
                "name": info.szDevice,
                "left": info.rcMonitor.left, "top": info.rcMonitor.top,
                "right": info.rcMonitor.right, "bottom": info.rcMonitor.bottom,
                "work_left": info.rcWork.left, "work_top": info.rcWork.top,
                "work_right": info.rcWork.right, "work_bottom": info.rcWork.bottom,
                "primary": bool(info.dwFlags & MONITORINFOF_PRIMARY),
            })
        return True

    user32.EnumDisplayMonitors(None, None, MONITORENUMPROC(_cb), 0)
    # Follow the Windows display numbers (\\.\DISPLAY1, \\.\DISPLAY2, ...), not
    # physical left-to-right order. This is the number users see in Windows
    # Settings and expect from "move to monitor 2".
    def display_number(monitor: dict) -> int:
        match = re.search(r"DISPLAY(\d+)$", str(monitor.get("name", "")), re.I)
        return int(match.group(1)) if match else 999

    found.sort(key=lambda m: (display_number(m), m["left"], m["top"]))
    for i, m in enumerate(found, start=1):
        m["index"] = i
        m["width"] = m["right"] - m["left"]
        m["height"] = m["bottom"] - m["top"]
    return found


def list_monitors() -> list[dict]:
    result = []
    for m in _raw_monitors():
        result.append({
            "index": m["index"], "primary": m["primary"], "name": m["name"],
            "left": m["left"], "top": m["top"], "width": m["width"], "height": m["height"],
        })
    return result


if IS_WINDOWS:
    class _PHYSICAL_MONITOR(ctypes.Structure):
        _fields_ = [
            ("hPhysicalMonitor", wintypes.HANDLE),
            ("szPhysicalMonitorDescription", wintypes.WCHAR * 128),
        ]


def _read_brightness(dxva2, handle) -> tuple[bool, int, int, int]:
    """Read DDC/CI brightness using the Windows parameter order: min, current, max."""
    minimum = wintypes.DWORD(0)
    current = wintypes.DWORD(0)
    maximum = wintypes.DWORD(0)
    ok = bool(dxva2.GetMonitorBrightness(
        handle, ctypes.byref(minimum), ctypes.byref(current), ctypes.byref(maximum)
    ))
    return ok, int(minimum.value), int(current.value), int(maximum.value)


def _brightness_percent(current: int, minimum: int, maximum: int) -> int:
    span = maximum - minimum
    if span <= 0:
        return 0
    return max(0, min(100, round((current - minimum) * 100.0 / span)))


def _brightness_entries(level: int | None = None, monitor_index: int | None = None) -> list[dict]:
    """Read (and optionally set) DDC/CI brightness for physical monitors."""
    _require_windows()
    try:
        dxva2 = ctypes.windll.dxva2
        dxva2.GetNumberOfPhysicalMonitorsFromHMONITOR.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
        dxva2.GetNumberOfPhysicalMonitorsFromHMONITOR.restype = wintypes.BOOL
        dxva2.GetPhysicalMonitorsFromHMONITOR.argtypes = [
            wintypes.HANDLE, wintypes.DWORD, ctypes.POINTER(_PHYSICAL_MONITOR)
        ]
        dxva2.GetPhysicalMonitorsFromHMONITOR.restype = wintypes.BOOL
        dxva2.GetMonitorBrightness.argtypes = [
            wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD),
            ctypes.POINTER(wintypes.DWORD), ctypes.POINTER(wintypes.DWORD),
        ]
        dxva2.GetMonitorBrightness.restype = wintypes.BOOL
        dxva2.SetMonitorBrightness.argtypes = [wintypes.HANDLE, wintypes.DWORD]
        dxva2.SetMonitorBrightness.restype = wintypes.BOOL
        dxva2.DestroyPhysicalMonitor.argtypes = [wintypes.HANDLE]
    except Exception as exc:
        raise RuntimeError("Управление яркостью недоступно в этой версии Windows") from exc

    by_handle = {int(m["hmon"]): m for m in _raw_monitors()}
    found: list[dict] = []

    def _cb(hmon, hdc, rect, lparam):
        info = by_handle.get(int(hmon))
        if info is None:
            return True
        entry = {
            "index": info["index"], "name": info["name"], "primary": bool(info["primary"]),
            "supported": False, "brightness": None, "min": 0, "max": 100, "description": "",
        }
        count = wintypes.DWORD(0)
        if not dxva2.GetNumberOfPhysicalMonitorsFromHMONITOR(hmon, ctypes.byref(count)) or not count.value:
            found.append(entry)
            return True
        physical = (_PHYSICAL_MONITOR * count.value)()
        if not dxva2.GetPhysicalMonitorsFromHMONITOR(hmon, count, physical):
            found.append(entry)
            return True
        chosen = None
        for i in range(count.value):
            item = physical[i]
            ok, minimum, current, maximum = _read_brightness(dxva2, item.hPhysicalMonitor)
            supported = ok and maximum > minimum
            candidate = {
                "index": info["index"], "name": info["name"], "primary": bool(info["primary"]),
                "supported": supported,
                "brightness": _brightness_percent(current, minimum, maximum) if supported else None,
                "min": minimum, "max": maximum,
                "description": str(item.szPhysicalMonitorDescription or ""),
            }
            if supported and level is not None and (monitor_index is None or monitor_index == info["index"]):
                target = minimum + round((maximum - minimum) * level / 100.0)
                if dxva2.SetMonitorBrightness(item.hPhysicalMonitor, int(target)):
                    after_ok, after_min, after_current, after_max = _read_brightness(dxva2, item.hPhysicalMonitor)
                    if after_ok and after_max > after_min:
                        candidate["brightness"] = _brightness_percent(after_current, after_min, after_max)
                        candidate["min"] = after_min
                        candidate["max"] = after_max
                else:
                    candidate["supported"] = False
            if candidate["supported"] and (chosen is None or (monitor_index is not None and monitor_index == info["index"])):
                chosen = candidate
            dxva2.DestroyPhysicalMonitor(item.hPhysicalMonitor)
        found.append(chosen or entry)
        return True

    user32.EnumDisplayMonitors(None, None, MONITORENUMPROC(_cb), 0)
    found.sort(key=lambda item: item["index"])
    if level is not None:
        applied = [item for item in found if item["supported"] and (monitor_index is None or item["index"] == monitor_index)]
        if not applied:
            raise RuntimeError("Монитор не поддерживает управление яркостью через DDC/CI")
    return found


def get_brightness() -> dict:
    monitors = _brightness_entries()
    supported = [item for item in monitors if item["supported"]]
    return {
        "ok": True, "monitors": monitors, "supported": bool(supported),
        "brightness": supported[0]["brightness"] if supported else None,
        "detail": (f"Яркость {supported[0]['brightness']}%" if supported else "Мониторы не поддерживают управление яркостью"),
    }


def set_brightness(level: int, monitor_index: int | None = None) -> dict:
    try:
        value = max(0, min(100, int(level)))
    except (TypeError, ValueError):
        raise ValueError("Яркость должна быть числом от 0 до 100")
    monitors = _brightness_entries(level=value, monitor_index=monitor_index)
    supported = [item for item in monitors if item["supported"]]
    return {
        "ok": True, "monitors": monitors, "supported": True,
        "brightness": supported[0]["brightness"] if supported else value,
        "detail": f"Яркость установлена: {value}%",
    }


def adjust_brightness(delta: int, monitor_index: int | None = None) -> dict:
    """Change each supported monitor relative to its own current brightness."""
    try:
        step = max(-100, min(100, int(delta)))
    except (TypeError, ValueError):
        raise ValueError("Шаг яркости должен быть числом от -100 до 100")
    monitors = _brightness_entries()
    supported = [
        item for item in monitors
        if item["supported"] and (monitor_index is None or item["index"] == monitor_index)
    ]
    if not supported:
        raise RuntimeError("Монитор не поддерживает управление яркостью через DDC/CI")
    result = None
    for item in supported:
        target = max(0, min(100, int(item["brightness"]) + step))
        result = set_brightness(target, item["index"])
    return result or {"ok": True, "monitors": monitors, "supported": True}


def _monitor_for_hwnd(hwnd) -> int | None:
    hmon = user32.MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST)
    for m in _raw_monitors():
        if m["hmon"] == int(hmon):
            return m["index"]
    return None


def resolve_monitor(selector: str | int | None, current_index: int | None = None) -> dict | None:
    """Turns 'next' / 'prev' / 'left' / 'right' / 'primary' / 'secondary' / '2' into a monitor."""
    monitors = _raw_monitors()
    if not monitors:
        return None
    sel = _norm(str(selector)) if selector is not None else ""
    sel = sel.replace("экран", "monitor").replace("монитор", "monitor").replace("дисплей", "monitor")
    primary = next((m for m in monitors if m["primary"]), monitors[0])
    if sel in ("current", "same", "этот", "текущий"):
        if current_index is None:
            return primary
        return next((m for m in monitors if m["index"] == current_index), primary)
    if sel in ("", "primary", "main", "first", "1", "основн", "главн", "первый"):
        return primary
    if sel in ("secondary", "second", "other", "2", "второй", "дополнительн", "доп"):
        others = [m for m in monitors if not m["primary"]]
        if not others:
            return None
        return others[0]
    if sel in ("left", "левый", "лево"):
        return min(monitors, key=lambda m: m["left"])
    if sel in ("right", "правый", "право"):
        return max(monitors, key=lambda m: m["right"])
    if sel in ("next", "следующий", "вперёд", "вперед"):
        if current_index is None:
            return None
        cur = next((m for m in monitors if m["index"] == current_index), monitors[0])
        idx = monitors.index(cur)
        return monitors[(idx + 1) % len(monitors)]
    if sel in ("prev", "previous", "предыдущий", "назад"):
        if current_index is None:
            return None
        cur = next((m for m in monitors if m["index"] == current_index), monitors[0])
        idx = monitors.index(cur)
        return monitors[(idx - 1) % len(monitors)]
    m = re.match(r"^monitor\s*(\d+)$", sel) or re.match(r"^(\d+)$", sel)
    if m:
        num = int(m.group(1))
        if 1 <= num <= len(monitors):
            return monitors[num - 1]
    return None


# ---------------------------------------------------------------------------
# WindowManager
# ---------------------------------------------------------------------------

_proc_cache: dict[int, str] = {}
_proc_cache_ts = 0.0


def _process_name(pid: int) -> str:
    global _proc_cache_ts
    now = time.time()
    if now - _proc_cache_ts > 5:
        _proc_cache.clear()
        _proc_cache_ts = now
    if pid in _proc_cache:
        return _proc_cache[pid]
    name = ""
    if psutil is not None:
        try:
            name = psutil.Process(pid).name() or ""
        except Exception:
            name = ""
    _proc_cache[pid] = name
    return name


def _window_title(hwnd) -> str:
    length = user32.GetWindowTextLengthW(hwnd)
    if length <= 0:
        return ""
    buf = ctypes.create_unicode_buffer(length + 1)
    user32.GetWindowTextW(hwnd, buf, length + 1)
    return buf.value


def _is_cloaked(hwnd) -> bool:
    if dwmapi is None:
        return False
    cloaked = wintypes.DWORD(0)
    try:
        res = dwmapi.DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED, ctypes.byref(cloaked), ctypes.sizeof(cloaked))
        return res == 0 and cloaked.value != 0
    except Exception:
        return False


def _is_topmost(hwnd) -> bool:
    try:
        return bool(user32.GetWindowLongW(hwnd, GWL_EXSTYLE) & WS_EX_TOPMOST)
    except Exception:
        return False


def list_windows() -> list[dict]:
    _require_windows()
    my_pid = os.getpid()
    foreground = user32.GetForegroundWindow()
    result: list[dict] = []

    def _cb(hwnd, lparam):
        if not user32.IsWindowVisible(hwnd):
            return True
        if _is_cloaked(hwnd):
            return True
        title = _window_title(hwnd)
        if not title or title in ("Program Manager", "Default IME", "MSCTFIME UI"):
            return True
        pid = wintypes.DWORD(0)
        user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
        if pid.value == my_pid:
            return True
        rect = wintypes.RECT()
        if not user32.GetWindowRect(hwnd, ctypes.byref(rect)):
            return True
        result.append({
            "hwnd": int(hwnd), "title": title, "pid": int(pid.value),
            "process": _process_name(int(pid.value)),
            "left": rect.left, "top": rect.top,
            "width": max(0, rect.right - rect.left), "height": max(0, rect.bottom - rect.top),
            "minimized": bool(user32.IsIconic(hwnd)),
            "maximized": bool(user32.IsZoomed(hwnd)),
            "topmost": _is_topmost(hwnd),
            "foreground": int(hwnd) == int(foreground),
        })
        return True

    user32.EnumWindows(WNDENUMPROC(_cb), 0)
    for w in result:
        w["monitor"] = _monitor_for_hwnd(w["hwnd"])
    return result


_ALIASES = {
    "телега": "telegram", "телеграм": "telegram", "телеграмм": "telegram", "тг": "telegram",
    "хром": "chrome", "гугл хром": "chrome", "chrome": "chrome",
    "файрфокс": "firefox", "лис": "firefox",
    "яндекс браузер": "browser", "яндекс": "yandex", "музыка": "music", "яндекс музыка": "music",
    "стим": "steam", "дискорд": "discord", "ворд": "winword", "word": "winword", "эксель": "excel",
    "проводник": "explorer", "блокнот": "notepad", "калькулятор": "calc", "влц": "vlc",
    "обс": "obs", "спотифай": "spotify", "спотифy": "spotify", "телеграм десктоп": "telegram",
    "опера": "opera", "эдж": "msedge", "edge": "msedge",
}


def _alias_query(query: str) -> list[str]:
    q = _norm(query)
    variants = [q]
    if q in _ALIASES:
        variants.append(_ALIASES[q])
    for key, value in _ALIASES.items():
        if key in q and value not in variants:
            variants.append(value)
    return [v for v in variants if v]


def find_window(query: str | None = None, active: bool = False) -> dict | None:
    """Best visible window for an app/alias/title query, or the foreground window."""
    _require_windows()
    windows = list_windows()
    if active or not query:
        for w in windows:
            if w["foreground"]:
                return w
        # Foreground may be a window without a title (e.g. a game); fall back to a raw lookup.
        fg = int(user32.GetForegroundWindow())
        for w in windows:
            if w["hwnd"] == fg:
                return w
        return None
    variants = _alias_query(query)
    best = None
    best_score = 0
    for w in windows:
        proc = _norm(w["process"]).replace(".exe", "")
        title = _norm(w["title"])
        score = 0
        for v in variants:
            if proc == v:
                score = max(score, 100)
            elif len(v) >= 3 and v in proc:
                score = max(score, 80)
            elif len(v) >= 3 and v in title:
                score = max(score, 60)
            elif len(proc) >= 3 and proc in v:
                score = max(score, 50)
        if score and w["foreground"]:
            score += 3
        if score > best_score:
            best_score = score
            best = w
    return best


def activate_window(hwnd: int) -> bool:
    _require_windows()
    try:
        if user32.IsIconic(hwnd):
            user32.ShowWindow(hwnd, SW_RESTORE)
        # ALT key tap lets SetForegroundWindow succeed even from a background process.
        user32.keybd_event(VK_MENU, 0, 0, 0)
        user32.keybd_event(VK_MENU, 0, KEYEVENTF_KEYUP, 0)
        user32.ShowWindow(hwnd, SW_SHOW)
        user32.BringWindowToTop(hwnd)
        user32.SetForegroundWindow(hwnd)
        time.sleep(0.15)
        return int(user32.GetForegroundWindow()) == int(hwnd)
    except Exception:
        return False


def move_window(hwnd: int, selector: str | int, mode: str = "normal") -> dict:
    """Move (and optionally resize) an existing window to the target monitor; verifies the result."""
    _require_windows()
    if not user32.IsWindow(hwnd):
        raise RuntimeError("Окно не найдено")
    mode = _norm(mode) or "normal"
    current = _monitor_for_hwnd(hwnd)
    target = resolve_monitor(selector, current)
    monitors = _raw_monitors()
    if target is None:
        if len(monitors) <= 1:
            raise RuntimeError("Обнаружен только один монитор — перемещать окно некуда")
        raise RuntimeError("Не удалось определить целевой монитор")
    title = _window_title(hwnd) or "окно"
    if user32.IsIconic(hwnd):
        user32.ShowWindow(hwnd, SW_RESTORE)
        time.sleep(0.15)
    was_maximized = bool(user32.IsZoomed(hwnd))
    if was_maximized:
        user32.ShowWindow(hwnd, SW_RESTORE)
        time.sleep(0.1)
    rect = wintypes.RECT()
    user32.GetWindowRect(hwnd, ctypes.byref(rect))
    w = max(320, rect.right - rect.left)
    h = max(200, rect.bottom - rect.top)
    work_left, work_top = target["work_left"], target["work_top"]
    work_w = target["work_right"] - target["work_left"]
    work_h = target["work_bottom"] - target["work_top"]
    if mode in ("left_half", "left"):
        x, y, w, h = work_left, work_top, work_w // 2, work_h
    elif mode in ("right_half", "right"):
        x, y, w, h = work_left + work_w // 2, work_top, work_w // 2, work_h
    elif mode == "center":
        w, h = min(w, work_w), min(h, work_h)
        x, y = work_left + (work_w - w) // 2, work_top + (work_h - h) // 2
    elif mode == "maximized":
        w, h = work_w, work_h
        x, y = work_left, work_top
    else:
        w, h = min(w, work_w), min(h, work_h)
        x, y = work_left + (work_w - w) // 2, work_top + (work_h - h) // 2
    user32.SetWindowPos(hwnd, 0, int(x), int(y), int(w), int(h), SWP_NOZORDER | SWP_NOACTIVATE | SWP_SHOWWINDOW)
    time.sleep(0.2)
    if mode == "maximized":
        user32.ShowWindow(hwnd, SW_MAXIMIZE)
        time.sleep(0.2)
    new_rect = wintypes.RECT()
    user32.GetWindowRect(hwnd, ctypes.byref(new_rect))
    landed = _monitor_for_hwnd(hwnd)
    verified = landed == target["index"]
    return {
        "ok": True, "verified": verified, "window": title,
        "monitor": landed, "target_monitor": target["index"],
        "x": new_rect.left, "y": new_rect.top,
        "width": new_rect.right - new_rect.left, "height": new_rect.bottom - new_rect.top,
        "moved": current != landed or mode in ("left_half", "right_half", "center", "maximized"),
    }


def window_action(hwnd: int, action: str) -> dict:
    _require_windows()
    action = _norm(action)
    title = _window_title(hwnd) or "окно"
    if not user32.IsWindow(hwnd):
        raise RuntimeError("Окно не найдено")
    if action in ("maximize", "max"):
        user32.ShowWindow(hwnd, SW_MAXIMIZE)
    elif action in ("minimize", "min"):
        user32.ShowWindow(hwnd, SW_MINIMIZE)
    elif action in ("restore", "normal"):
        user32.ShowWindow(hwnd, SW_RESTORE)
    elif action in ("close", "kill"):
        user32.PostMessageW(hwnd, WM_CLOSE, 0, 0)
    elif action in ("focus", "activate"):
        return {"ok": activate_window(hwnd), "window": title}
    elif action in ("topmost", "always_on_top", "pin"):
        if not user32.SetWindowPos(hwnd, HWND_TOPMOST, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE):
            raise RuntimeError("Windows не разрешила закрепить окно поверх остальных")
    elif action in ("not_topmost", "normal_z", "unpin"):
        if not user32.SetWindowPos(hwnd, HWND_NOTOPMOST, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE):
            raise RuntimeError("Windows не разрешила снять закрепление окна")
    else:
        raise ValueError("Неизвестное действие с окном")
    time.sleep(0.25)
    alive = bool(user32.IsWindow(hwnd))
    return {
        "ok": True, "window": title, "alive": alive,
        "minimized": alive and bool(user32.IsIconic(hwnd)),
        "maximized": alive and bool(user32.IsZoomed(hwnd)),
        "topmost": alive and _is_topmost(hwnd),
    }


def minimize_all() -> dict:
    _require_windows()
    # Minimize each visible application window directly. The previous Win+D
    # key injection could be ignored when focus was changing or UAC was active,
    # and a second press unexpectedly restored all windows.
    minimized = 0
    for window in list_windows():
        hwnd = int(window.get("hwnd") or 0)
        if not hwnd or window.get("minimized") or not user32.IsWindow(hwnd):
            continue
        user32.ShowWindow(hwnd, SW_MINIMIZE)
        minimized += 1
    if minimized:
        time.sleep(0.15)
    detail = f"Свернул окон: {minimized}" if minimized else "Все окна уже свёрнуты"
    return {"ok": True, "detail": detail, "count": minimized}


# ---------------------------------------------------------------------------
# ApplicationManager
# ---------------------------------------------------------------------------

_app_index_cache: dict = {"ts": 0.0, "apps": []}
_app_lock = threading.Lock()
_APP_INDEX_TTL = 300.0


def _shortcut_dirs() -> list[Path]:
    dirs = []
    for env in ("APPDATA", "PROGRAMDATA"):
        base = os.environ.get(env)
        if base:
            dirs.append(Path(base) / r"Microsoft\Windows\Start Menu\Programs")
    for env in ("USERPROFILE", "PUBLIC"):
        base = os.environ.get(env)
        if base:
            dirs.append(Path(base) / "Desktop")
    return [d for d in dirs if d.is_dir()]


def _exe_from_icon(value: str) -> str:
    value = (value or "").strip().strip('"')
    if not value:
        return ""
    m = re.match(r"^(.*?\.exe)", value, re.IGNORECASE)
    return m.group(1) if m else ""


def _discover_apps() -> list[dict]:
    apps: dict[str, dict] = {}
    skip = ("uninstall", "удалить", "деинсталл", "readme", "справка", "help", "website")

    def add(name: str, target: str, kind: str, exe: str = ""):
        key = _norm(name)
        if not key or any(s in key for s in skip) or len(name) > 80:
            return
        if key in apps:
            return
        apps[key] = {"name": name.strip(), "target": target, "kind": kind, "exe": _norm(exe)}

    for root in _shortcut_dirs():
        try:
            for lnk in root.rglob("*.lnk"):
                add(lnk.stem, str(lnk), "lnk")
        except OSError:
            continue

    try:
        import winreg
        for hive in (winreg.HKEY_LOCAL_MACHINE, winreg.HKEY_CURRENT_USER):
            for sub in (r"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall",
                        r"SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall"):
                try:
                    with winreg.OpenKey(hive, sub) as key:
                        count = winreg.QueryInfoKey(key)[0]
                        for i in range(count):
                            try:
                                with winreg.OpenKey(key, winreg.EnumKey(key, i)) as item:
                                    try:
                                        name = winreg.QueryValueEx(item, "DisplayName")[0]
                                    except OSError:
                                        continue
                                    exe = ""
                                    for value_name in ("DisplayIcon", "InstallLocation"):
                                        try:
                                            raw = str(winreg.QueryValueEx(item, value_name)[0])
                                        except OSError:
                                            continue
                                        candidate = _exe_from_icon(raw)
                                        if candidate and Path(candidate).is_file():
                                            exe = candidate
                                            break
                                        if value_name == "InstallLocation" and raw:
                                            folder = Path(raw.strip('"'))
                                            if folder.is_dir():
                                                found = sorted(folder.glob("*.exe"))
                                                found = [f for f in found if "unins" not in f.name.lower()]
                                                if found:
                                                    exe = str(found[0])
                                                    break
                                    if exe:
                                        add(str(name), exe, "exe", Path(exe).name)
                            except OSError:
                                continue
                except OSError:
                    continue
        for sub in (r"SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths",):
            try:
                with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, sub) as key:
                    count = winreg.QueryInfoKey(key)[0]
                    for i in range(count):
                        try:
                            exe_name = winreg.EnumKey(key, i)
                            with winreg.OpenKey(key, exe_name) as item:
                                path = str(winreg.QueryValueEx(item, "")[0]).strip('"')
                                if Path(path).is_file():
                                    add(Path(exe_name).stem, path, "exe", exe_name)
                        except OSError:
                            continue
            except OSError:
                pass
    except Exception:
        pass
    return list(apps.values())


def app_index(refresh: bool = False) -> list[dict]:
    with _app_lock:
        now = time.time()
        if refresh or now - _app_index_cache["ts"] > _APP_INDEX_TTL or not _app_index_cache["apps"]:
            _app_index_cache["apps"] = _discover_apps()
            _app_index_cache["ts"] = now
        return list(_app_index_cache["apps"])


def search_apps(query: str, limit: int = 8) -> list[dict]:
    variants = _alias_query(query)
    scored = []
    for app in app_index():
        name = _norm(app["name"])
        exe = app.get("exe", "")
        if len(name) < 3 and len(exe) < 3:
            continue
        score = 0
        for v in variants:
            if not v:
                continue
            if name == v or exe == v or exe == v + ".exe":
                score = max(score, 100)
            elif name.startswith(v) or exe.startswith(v):
                score = max(score, 85)
            elif v in name or (exe and v in exe):
                score = max(score, 70)
            elif len(name) >= 4 and name in v:
                score = max(score, 55)
            else:
                words = [w for w in re.split(r"[\s\-_]+", v) if len(w) >= 3]
                if words and all(w in name or w in exe for w in words):
                    score = max(score, 60)
        if score:
            scored.append((score, app))
    scored.sort(key=lambda item: -item[0])
    return [app for _, app in scored[:limit]]


def _running_matches(app: dict) -> list:
    if psutil is None:
        return []
    exe = (app.get("exe") or "").replace(".exe", "")
    names = {_norm(app["name"]), exe} | {_norm(a) for a in _alias_query(app["name"])}
    names = {n for n in names if n and len(n) >= 3}
    procs = []
    for proc in psutil.process_iter(["pid", "name"]):
        try:
            pname = _norm(proc.info.get("name") or "").replace(".exe", "")
        except Exception:
            continue
        if any(pname == n or n in pname for n in names):
            procs.append(proc)
    return procs


def open_app(name: str, new_instance: bool = False, monitor: str | None = None) -> dict:
    """Activate the existing window of an app (or launch it), optionally moving it to a monitor."""
    _require_windows()
    query = (name or "").strip()
    if not query:
        raise ValueError("Не указано название приложения")
    matches = search_apps(query, 5)
    app = matches[0] if matches else {"name": query, "target": "", "kind": "", "exe": _norm(query)}
    app_name = app["name"]
    win = None if new_instance else find_window(app_name) or find_window(app.get("exe", "") or query)
    launched = False
    if win is None and not new_instance:
        # Try to find a running process window by process name.
        for proc in _running_matches(app):
            for w in list_windows():
                if w["pid"] == proc.pid:
                    win = w
                    break
            if win:
                break
    if win is not None and not new_instance:
        focused = activate_window(win["hwnd"])
        detail = ("Активировал окно " if focused else "Нашёл окно ") + app_name
        result = {"ok": True, "action": "activated", "app": app_name, "detail": detail,
                  "focused": focused, "verified": focused}
        if monitor:
            moved = move_window(win["hwnd"], monitor, "normal")
            result["move"] = moved
            result["detail"] = detail + f"; окно на мониторе {moved['monitor']}"
            result["verified"] = bool(moved["verified"])
        return result
    target = app.get("target", "")
    if not target:
        raise RuntimeError(f"Не нашёл приложение «{query}». Проверьте название или установите его.")
    if target.lower().endswith(".lnk"):
        os.startfile(target)  # noqa: S606 - user's own shortcut
    else:
        subprocess.Popen([target], cwd=str(Path(target).parent), close_fds=True)
        launched = True
    # Wait for a window to appear.
    deadline = time.time() + 10.0
    win = None
    while time.time() < deadline:
        win = find_window(app_name) or find_window(app.get("exe", ""))
        if win:
            break
        time.sleep(0.4)
    detail = f"Открыл {app_name}"
    result = {"ok": True, "action": "launched", "app": app_name, "detail": detail,
              "window_found": win is not None, "verified": win is not None}
    if win and monitor:
        moved = move_window(win["hwnd"], monitor, "normal")
        result["move"] = moved
        result["detail"] = detail + f"; окно на мониторе {moved['monitor']}"
        result["verified"] = bool(moved["verified"])
    elif win:
        activate_window(win["hwnd"])
    return result


def close_application(name: str) -> dict:
    _require_windows()
    query = (name or "").strip()
    if not query:
        raise ValueError("Не указано название приложения")
    matches = search_apps(query, 3)
    app = matches[0] if matches else {"name": query, "exe": _norm(query)}
    procs = _running_matches(app)
    if not procs:
        return {"ok": True, "detail": f"{app['name']} не запущено", "closed": 0}
    pids = []
    for proc in procs:
        try:
            pids.append(int(proc.pid))
            subprocess.run(["taskkill", "/PID", str(proc.pid)], capture_output=True, timeout=5)
        except Exception:
            continue
    time.sleep(0.8)
    for pid in pids:
        try:
            proc = psutil.Process(pid)
            if proc.is_running():
                proc.terminate()
        except Exception:
            continue
    time.sleep(0.3)
    alive = 0
    for pid in pids:
        try:
            if psutil.Process(pid).is_running():
                alive += 1
        except Exception:
            pass
    return {"ok": True, "detail": f"Закрыл {app['name']}", "closed": len(pids) - alive, "verified": alive == 0}


# ---------------------------------------------------------------------------
# AudioManager (pycaw optional) and MediaManager
# ---------------------------------------------------------------------------

def _com_init():
    """Initializes COM for the current worker thread (each HTTP request runs in its own thread)."""
    try:
        import comtypes
        comtypes.CoInitialize()
    except Exception:
        pass


def _volume_interface():
    """Master endpoint volume. Supports both the classic pycaw (IMMDevice.Activate)
    and the 2024+ pycaw API where GetSpeakers() returns an AudioDevice with .EndpointVolume."""
    from pycaw.pycaw import AudioUtilities
    device = AudioUtilities.GetSpeakers()
    if hasattr(device, "EndpointVolume"):
        return device.EndpointVolume
    from comtypes import CLSCTX_ALL
    from ctypes import POINTER, cast
    from pycaw.pycaw import IAudioEndpointVolume
    interface = device.Activate(IAudioEndpointVolume._iid_, CLSCTX_ALL, None)
    return cast(interface, POINTER(IAudioEndpointVolume))


def get_volume() -> dict:
    _require_windows()
    try:
        _com_init()
        volume = _volume_interface()
        level = round(float(volume.GetMasterVolumeLevelScalar()) * 100)
        muted = bool(volume.GetMute())
        return {"ok": True, "level": level, "muted": muted}
    except Exception as exc:
        raise RuntimeError(f"Управление громкостью недоступно: {exc}") from exc


def set_volume(level: int) -> dict:
    _require_windows()
    level = max(0, min(100, int(level)))
    try:
        _com_init()
        volume = _volume_interface()
        volume.SetMasterVolumeLevelScalar(level / 100.0, None)
        time.sleep(0.1)
        actual = round(float(volume.GetMasterVolumeLevelScalar()) * 100)
        verified = abs(actual - level) <= 2
        return {"ok": True, "level": actual, "verified": verified,
                "detail": f"Громкость {actual}%" + ("" if verified else " (не удалось подтвердить)")}
    except Exception as exc:
        raise RuntimeError(f"Управление громкостью недоступно: {exc}") from exc


def mute_volume(muted: bool) -> dict:
    _require_windows()
    try:
        _com_init()
        volume = _volume_interface()
        volume.SetMute(1 if muted else 0, None)
        time.sleep(0.1)
        actual = bool(volume.GetMute())
        return {"ok": True, "muted": actual, "verified": actual == muted,
                "detail": "Звук выключен" if actual else "Звук включён"}
    except Exception as exc:
        raise RuntimeError(f"Управление звуком недоступно: {exc}") from exc


def set_app_volume(app_query: str, level: int | None = None, muted: bool | None = None) -> dict:
    _require_windows()
    _com_init()
    try:
        from pycaw.pycaw import AudioUtilities
    except Exception as exc:
        raise RuntimeError(f"Управление громкостью приложений недоступно: {exc}") from exc
    variants = _alias_query(app_query)
    matched = []
    for session in AudioUtilities.GetAllSessions():
        proc = getattr(session, "Process", None)
        if proc is None:
            continue
        try:
            pname = _norm(proc.name()).replace(".exe", "")
        except Exception:
            continue
        if any(v and (v in pname or pname in v) for v in variants):
            matched.append((pname, session))
    if not matched:
        raise RuntimeError(f"Не нашёл активный звук приложения «{app_query}»")
    pname, session = matched[0]
    simple = session.SimpleAudioVolume
    if level is not None:
        level = max(0, min(100, int(level)))
        simple.SetMasterVolume(level / 100.0, None)
        time.sleep(0.1)
        actual = round(float(simple.GetMasterVolume()) * 100)
        return {"ok": True, "app": pname, "level": actual, "verified": abs(actual - level) <= 2,
                "detail": f"Громкость {pname}: {actual}%"}
    if muted is not None:
        simple.SetMute(bool(muted), None)
        time.sleep(0.1)
        actual = bool(simple.GetMute())
        return {"ok": True, "app": pname, "muted": actual, "verified": actual == bool(muted),
                "detail": (f"Выключил звук в {pname}" if actual else f"Включил звук в {pname}")}
    raise ValueError("Не указано значение громкости")


_MEDIA_KEYS = {"playpause": "playpause", "play": "playpause", "pause": "playpause",
               "next": "nexttrack", "nexttrack": "nexttrack", "prev": "prevtrack",
               "prevtrack": "prevtrack", "stop": "stop"}


class _SmtcWorker(threading.Thread):
    """Single dedicated thread for all Windows SMTC (WinRT) calls.

    WinRT objects are apartment-bound and must be created, awaited and released on
    the same COM-initialised thread. Calling them from arbitrary HTTP worker threads
    crashed the frozen server inside _winrt.pyd (access violation). This worker owns
    one COM apartment and one asyncio event loop for the whole server lifetime.
    """

    def __init__(self):
        super().__init__(name="smtc-worker", daemon=True)
        self.jobs: "queue.Queue" = queue.Queue(maxsize=16)
        self.ready = threading.Event()

    def run(self):
        loop = None
        try:
            try:
                from winrt.runtime import ApartmentType, init_apartment
                init_apartment(ApartmentType.MULTI_THREADED)
            except Exception:
                pass
            import asyncio
            loop = asyncio.new_event_loop()
            asyncio.set_event_loop(loop)
        except Exception:
            loop = None
        self.ready.set()
        while True:
            job = self.jobs.get()
            if job is None:
                break
            coro_fn, box = job
            try:
                if loop is None:
                    raise RuntimeError("SMTC event loop unavailable")
                box["value"] = loop.run_until_complete(coro_fn())
            except BaseException as exc:  # never let the worker thread die
                box["error"] = exc
            finally:
                box["event"].set()
        try:
            if loop is not None:
                loop.close()
        except Exception:
            pass


_smtc_worker: _SmtcWorker | None = None
_smtc_worker_lock = threading.Lock()
_smtc_busy = threading.Lock()  # serialize SMTC requests


def _smtc_call(coro_fn, timeout: float = 3.0):
    """Runs a coroutine factory on the dedicated SMTC thread; returns (value, error)."""
    global _smtc_worker
    if not _smtc_busy.acquire(timeout=timeout):
        return None, TimeoutError("SMTC занят")
    try:
        with _smtc_worker_lock:
            if _smtc_worker is None or not _smtc_worker.is_alive():
                _smtc_worker = _SmtcWorker()
                _smtc_worker.start()
                _smtc_worker.ready.wait(2.0)
            worker = _smtc_worker
        box = {"event": threading.Event(), "value": None, "error": None}
        try:
            worker.jobs.put((coro_fn, box), timeout=0.5)
        except Exception as exc:
            return None, exc
        if not box["event"].wait(timeout):
            return None, TimeoutError("SMTC не ответил вовремя")
        return box["value"], box["error"]
    finally:
        _smtc_busy.release()


def _friendly_app_id(app_id: str) -> str:
    raw = str(app_id or "").strip()
    if not raw:
        return ""
    if raw.lower().endswith(".exe"):
        return raw[:-4].replace("_", " ").strip()
    if "!" in raw:
        raw = raw.split("!", 1)[0]
    if "_" in raw:
        raw = raw.split("_", 1)[0]
    if "." in raw:
        raw = raw.rsplit(".", 1)[-1]
    return raw.replace("_", " ").strip()


_MEDIA_PLAYERS = ("yandex", "яндекс", "spotify", "aimp", "foobar", "vlc", "musicbee", "winamp",
                  "media player", "itunes", "deezer", "soundcloud", "tidal", "zaycev", "boom")
_media_cache: dict = {"t": 0.0, "data": None}
_media_cache_lock = threading.Lock()
_MEDIA_CACHE_TTL = 1.5


def _remember_media(info: dict) -> dict:
    with _media_cache_lock:
        _media_cache["t"] = time.monotonic()
        _media_cache["data"] = dict(info)
    return info


def _smtc_query_coro():
    async def _query():
        from winrt.windows.media.control import GlobalSystemMediaTransportControlsSessionManager as Manager
        manager = await Manager.request_async()
        session = manager.get_current_session()
        if session is None:
            return None
        props = await session.try_get_media_properties_async()
        playback = session.get_playback_info()
        status = getattr(playback.playback_status, "name", str(playback.playback_status)).lower()
        return {
            "app_id": str(session.source_app_user_model_id or ""),
            "title": str(getattr(props, "title", "") or ""),
            "artist": str(getattr(props, "artist", "") or ""),
            "album": str(getattr(props, "album_title", "") or ""),
            "status": status,
        }
    return _query()


def media_info(use_cache: bool = True) -> dict:
    """Current playback state from Windows SMTC (title/artist/app/status), with a foreground fallback."""
    _require_windows()
    if use_cache:
        with _media_cache_lock:
            cached = _media_cache["data"]
            if cached is not None and time.monotonic() - _media_cache["t"] < _MEDIA_CACHE_TTL:
                return dict(cached)
    info = {
        "available": False, "source": "none", "app": "", "app_id": "",
        "title": "", "artist": "", "album": "", "playing": None,
        "detail": "Нет данных о воспроизведении",
    }
    # 1) System Media Transport Controls — real metadata from the active player.
    data, _error = _smtc_call(_smtc_query_coro)
    if data:
        app_name = _friendly_app_id(data["app_id"])
        title = data["title"].strip()
        artist = data["artist"].strip()
        playing = True if data["status"] == "playing" else (False if data["status"] in ("paused", "stopped") else None)
        if title or artist:
            info.update({
                "available": True, "source": "smtc", "app": app_name, "app_id": data["app_id"],
                "title": title, "artist": artist, "album": data["album"].strip(), "playing": playing,
            })
            parts = [p for p in (title, artist) if p]
            info["detail"] = " · ".join(parts) + (f" ({app_name})" if app_name else "")
            return _remember_media(info)
    # 2) Fallback: foreground window of a known media player (honest: no track metadata).
    try:
        fg = _foreground_window()
        proc = _norm(fg.get("process", ""))
        title = str(fg.get("title", "") or "").strip()
        if proc and any(key in proc for key in _MEDIA_PLAYERS):
            info.update({
                "available": True, "source": "foreground", "app": fg.get("process", ""),
                "title": title, "playing": None,
                "detail": "Активное окно: " + title,
            })
    except Exception:
        pass
    return _remember_media(info)


def media_control(action: str) -> dict:
    _require_windows()
    key = _MEDIA_KEYS.get(_norm(action))
    if not key:
        raise ValueError("Неизвестная медиа-команда")
    labels = {"playpause": "Пауза / воспроизведение", "nexttrack": "Следующий трек",
              "prevtrack": "Предыдущий трек", "stop": "Стоп"}

    def _send_coro():
        async def _send():
            from winrt.windows.media.control import GlobalSystemMediaTransportControlsSessionManager as Manager
            manager = await Manager.request_async()
            session = manager.get_current_session()
            if session is None:
                return False
            if key == "playpause":
                return bool(await session.try_toggle_play_pause_async())
            if key == "nexttrack":
                return bool(await session.try_skip_next_async())
            if key == "prevtrack":
                return bool(await session.try_skip_previous_async())
            if key == "stop":
                return bool(await session.try_stop_async())
            return False
        return _send()

    # Prefer the Windows media session so the result can be verified.
    sent, _error = _smtc_call(_send_coro)
    if sent:
        time.sleep(0.15)
        after = media_info(use_cache=False)
        state = "играет" if after.get("playing") else ("на паузе" if after.get("playing") is False else "")
        detail = labels.get(key, key) + (f": {after.get('title', '')}".rstrip(": ") if after.get("title") else "")
        return {"ok": True, "detail": detail, "verified": True, "state": state,
                "media": after}
    if pyautogui is None:
        raise RuntimeError("pyautogui недоступен")
    pyautogui.press(key)
    with _media_cache_lock:
        _media_cache["t"] = 0.0
    return {"ok": True, "detail": labels.get(key, key), "verified": False,
            "note": "Медиа-сессия Windows не найдена, команда отправлена как мультимедиа-клавиша"}


# ---------------------------------------------------------------------------
# FileManager (limited to the user's profile folders)
# ---------------------------------------------------------------------------

_SPECIAL_FOLDERS = {
    "downloads": "Downloads", "загрузки": "Downloads", "загрузок": "Downloads",
    "documents": "Documents", "документы": "Documents", "документов": "Documents",
    "desktop": "Desktop", "рабочий стол": "Desktop",
    "pictures": "Pictures", "изображения": "Pictures", "картинки": "Pictures",
    "videos": "Videos", "видео": "Videos", "music": "Music", "музыка": "Music",
}


def _home() -> Path:
    return Path(os.environ.get("USERPROFILE", str(Path.home()))).resolve()


def _safe_path(raw: str) -> Path:
    candidate = Path(os.path.expandvars(str(raw or ""))).expanduser()
    if not candidate.is_absolute():
        candidate = _home() / candidate
    resolved = candidate.resolve()
    home = _home()
    if resolved != home and home not in resolved.parents:
        raise ValueError("Доступ только к папкам вашего профиля")
    return resolved


def open_folder(key: str) -> dict:
    _require_windows()
    name = _SPECIAL_FOLDERS.get(_norm(key))
    if not name:
        raise ValueError("Неизвестная папка")
    path = _home() / name
    path.mkdir(parents=True, exist_ok=True)
    os.startfile(str(path))  # noqa: S606
    return {"ok": True, "detail": f"Открыл папку {name}", "path": str(path)}


def search_files(query: str, limit: int = 12) -> dict:
    _require_windows()
    q = _norm(query)
    if len(q) < 2:
        raise ValueError("Слишком короткий запрос")
    roots = [p for p in (_home() / n for n in ("Downloads", "Documents", "Desktop", "Pictures", "Videos", "Music")) if p.is_dir()]
    matches = []
    deadline = time.time() + 4.0
    for root in roots:
        for dirpath, dirnames, filenames in os.walk(root):
            if time.time() > deadline or len(matches) >= limit:
                break
            depth = len(Path(dirpath).relative_to(root).parts)
            if depth >= 4:
                dirnames[:] = []
            dirnames[:] = [d for d in dirnames if not d.startswith(".")]
            for name in filenames + dirnames:
                if q in _norm(name):
                    matches.append({"name": name, "path": str(Path(dirpath) / name),
                                    "is_dir": name in dirnames})
                    if len(matches) >= limit:
                        break
            if time.time() > deadline or len(matches) >= limit:
                break
    return {"ok": True, "matches": matches[:limit], "count": len(matches[:limit]),
            "detail": (f"Нашёл: {matches[0]['name']}" if matches else "Ничего не нашёл")}


def mkdir(parent: str, name: str) -> dict:
    _require_windows()
    base = _safe_path(parent) if parent else _home()
    clean = re.sub(r'[<>:"/\\|?*\x00-\x1f]', "_", name or "").strip()
    if not clean:
        raise ValueError("Не указано имя папки")
    path = base / clean
    path.mkdir(parents=False, exist_ok=False)
    return {"ok": True, "detail": f"Создал папку {clean}", "path": str(path)}


def rename_path(raw_path: str, new_name: str) -> dict:
    _require_windows()
    src = _safe_path(raw_path)
    if not src.exists():
        raise FileNotFoundError("Файл или папка не найдены")
    clean = re.sub(r'[<>:"/\\|?*\x00-\x1f]', "_", new_name or "").strip()
    if not clean:
        raise ValueError("Не указано новое имя")
    dst = src.parent / clean
    if dst.exists():
        raise FileExistsError("Объект с таким именем уже существует")
    src.rename(dst)
    return {"ok": True, "detail": f"Переименовал в {clean}", "path": str(dst), "verified": dst.exists()}


def move_path(raw_path: str, destination: str) -> dict:
    _require_windows()
    import shutil
    src = _safe_path(raw_path)
    if not src.exists():
        raise FileNotFoundError("Файл или папка не найдены")
    dst_dir = _safe_path(destination)
    if dst_dir.is_file():
        raise ValueError("Назначение должно быть папкой")
    dst_dir.mkdir(parents=True, exist_ok=True)
    target = dst_dir / src.name
    if target.exists():
        raise FileExistsError("В папке назначения уже есть объект с таким именем")
    shutil.move(str(src), str(target))
    return {"ok": True, "detail": f"Переместил {src.name} в {dst_dir.name}", "path": str(target), "verified": target.exists()}


# ---------------------------------------------------------------------------
# SystemManager
# ---------------------------------------------------------------------------

_SETTINGS_URIS = {
    "settings": "ms-settings:", "параметры": "ms-settings:", "настройки": "ms-settings:",
    "display": "ms-settings:display", "экран": "ms-settings:display", "монитор": "ms-settings:display",
    "sound": "ms-settings:sound", "звук": "ms-settings:sound",
    "bluetooth": "ms-settings:bluetooth", "блютуз": "ms-settings:bluetooth",
    "wifi": "ms-settings:network-wifi", "wi-fi": "ms-settings:network-wifi", "вайфай": "ms-settings:network-wifi",
    "network": "ms-settings:network", "сеть": "ms-settings:network",
}


def open_system(what: str) -> dict:
    _require_windows()
    key = _norm(what)
    if key in ("taskmgr", "task_manager", "диспетчер задач", "диспетчер"):
        subprocess.Popen(["taskmgr.exe"], close_fds=True)
        return {"ok": True, "detail": "Открыл диспетчер задач"}
    if key in ("explorer", "проводник"):
        subprocess.Popen(["explorer.exe"], close_fds=True)
        return {"ok": True, "detail": "Открыл проводник"}
    uri = _SETTINGS_URIS.get(key)
    if not uri:
        raise ValueError("Неизвестный системный раздел")
    os.startfile(uri)  # noqa: S606 - fixed ms-settings URI
    return {"ok": True, "detail": "Открыл настройки Windows"}
