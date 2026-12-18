print("This legacy remote-control server is disabled.")
print("Use RustDesk over Tailscale. See README.md for setup.")
raise SystemExit(1)

from flask import Flask, request, jsonify, send_from_directory, abort
import pyautogui, socket, secrets, os, threading, time, subprocess
from pathlib import Path

app = Flask(__name__)
PIN = os.environ.get("PCREMOTE_PIN") or str(secrets.randbelow(900000) + 100000)
UPLOAD_DIR = Path.home() / "Downloads" / "PCRemoteUploads"
UPLOAD_DIR.mkdir(parents=True, exist_ok=True)

def ip_address():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80))
        return s.getsockname()[0]
    except Exception:
        return "127.0.0.1"
    finally:
        s.close()

PAGE = """<!doctype html><html lang="ru"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>PC Remote Control</title><style>
body{font:18px Arial;background:#101522;color:#fff;margin:18px}button,input{font-size:18px;padding:12px;margin:5px;border-radius:9px}
button{background:#263b61;color:white;border:0}input{max-width:90%;width:260px}
#pad{height:220px;background:#202d42;border-radius:16px;touch-action:none;margin:12px 0}
.grid{display:flex;flex-wrap:wrap}small{color:#bdc8da}
</style><h2>PC Remote Control</h2><p><small>Введите PIN, показанный в окне Windows.</small></p>
<input id="pin" placeholder="PIN" inputmode="numeric"><button onclick="login()">Подключить</button><p id="status"></p>
<div id="controls" hidden>
<h3>Мышь</h3><div id="pad"></div><div class="grid"><button onclick="act('click')">Левый клик</button><button onclick="act('right')">Правый клик</button><button onclick="act('scrollup')">Прокрутка вверх</button><button onclick="act('scrolldown')">Прокрутка вниз</button></div>
<h3>Клавиатура</h3><input id="txt" placeholder="Введите текст"><button onclick="typeText()">Отправить текст</button>
<div class="grid"><button onclick="key('enter')">Enter</button><button onclick="key('esc')">Esc</button><button onclick="key('alt+tab')">Alt+Tab</button><button onclick="key('win+d')">Рабочий стол</button></div>
<h3>Мультимедиа</h3><div class="grid"><button onclick="key('playpause')">Пауза/Пуск</button><button onclick="key('prevtrack')">Назад</button><button onclick="key('nexttrack')">Вперёд</button><button onclick="key('volumedown')">Громкость −</button><button onclick="key('volumeup')">Громкость +</button><button onclick="key('volumemute')">Без звука</button></div>
<h3>Питание</h3><div class="grid"><button onclick="act('lock')">Заблокировать</button><button onclick="act('sleep')">Сон</button><button onclick="if(confirm('Выключить компьютер?'))act('shutdown')">Выключить</button></div>
<h3>Файлы: телефон → ПК</h3><input type="file" id="file"><button onclick="upload()">Отправить файл</button>
</div>
<script>
let token='',lastX=0,lastY=0;
async function api(path,data={}){let r=await fetch(path,{method:'POST',headers:{'Content-Type':'application/json','X-PIN':token},body:JSON.stringify(data)});let j=await r.json();if(!r.ok)throw Error(j.error||'Ошибка');return j}
async function login(){try{token=document.getElementById('pin').value;await api('/api/ping');document.getElementById('controls').hidden=false;document.getElementById('status').textContent='Подключено'}catch(e){document.getElementById('status').textContent=e.message}}
function act(a){api('/api/action',{action:a}).catch(e=>alert(e.message))}
function key(k){api('/api/key',{key:k}).catch(e=>alert(e.message))}
function typeText(){api('/api/type',{text:document.getElementById('txt').value}).catch(e=>alert(e.message))}
let pad=document.getElementById('pad');pad.addEventListener('pointerdown',e=>{lastX=e.clientX;lastY=e.clientY;pad.setPointerCapture(e.pointerId)});
pad.addEventListener('pointermove',e=>{if(e.buttons){let dx=e.clientX-lastX,dy=e.clientY-lastY;lastX=e.clientX;lastY=e.clientY;api('/api/move',{dx,dy}).catch(()=>{})}});
async function upload(){let f=document.getElementById('file').files[0];if(!f)return alert('Выберите файл');let fd=new FormData();fd.append('file',f);let r=await fetch('/api/upload',{method:'POST',headers:{'X-PIN':token},body:fd});alert(r.ok?'Файл отправлен': 'Ошибка отправки')}
</script></html>"""

def auth():
    if request.headers.get("X-PIN") != PIN:
        abort(401)

@app.get("/")
def home():
    return PAGE

@app.post("/api/ping")
def ping():
    auth()
    return jsonify(ok=True)

@app.post("/api/move")
def move():
    auth()
    d=request.get_json() or {}
    pyautogui.moveRel(int(d.get("dx",0)), int(d.get("dy",0)), duration=0)
    return jsonify(ok=True)

@app.post("/api/type")
def type_text():
    auth()
    pyautogui.write((request.get_json() or {}).get("text",""), interval=0.01)
    return jsonify(ok=True)

@app.post("/api/key")
def key():
    auth()
    k=(request.get_json() or {}).get("key","")
    aliases={"playpause":"playpause","prevtrack":"prevtrack","nexttrack":"nexttrack",
             "volumeup":"volumeup","volumedown":"volumedown","volumemute":"volumemute",
             "esc":"esc","enter":"enter"}
    if k=="alt+tab": pyautogui.hotkey("alt","tab")
    elif k=="win+d": pyautogui.hotkey("win","d")
    elif k in aliases: pyautogui.press(aliases[k])
    else: abort(400)
    return jsonify(ok=True)

@app.post("/api/action")
def action():
    auth()
    a=(request.get_json() or {}).get("action")
    if a=="click": pyautogui.click()
    elif a=="right": pyautogui.click(button="right")
    elif a=="scrollup": pyautogui.scroll(4)
    elif a=="scrolldown": pyautogui.scroll(-4)
    elif a=="lock": subprocess.Popen("rundll32.exe user32.dll,LockWorkStation", shell=True)
    elif a=="sleep": subprocess.Popen("rundll32.exe powrprof.dll,SetSuspendState 0,1,0", shell=True)
    elif a=="shutdown": subprocess.Popen("shutdown /s /t 15", shell=True)
    else: abort(400)
    return jsonify(ok=True)

@app.post("/api/upload")
def upload():
    auth()
    f=request.files.get("file")
    if not f: abort(400)
    name=Path(f.filename).name
    f.save(UPLOAD_DIR / name)
    return jsonify(ok=True, saved=str(UPLOAD_DIR / name))

if __name__=="__main__":
    print("\\nPC Remote Control")
    print("PIN:", PIN)
    print("Откройте на телефоне: http://%s:8765\\n" % ip_address())
    app.run(host="0.0.0.0", port=8765, debug=False)
