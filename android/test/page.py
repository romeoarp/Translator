import json, subprocess, time, urllib.request
from websocket import create_connection
url = json.load(urllib.request.urlopen('http://localhost:9222/json'))[0]['webSocketDebuggerUrl']
ws = create_connection(url, suppress_origin=True, timeout=60)
n = 0
def js(code):
    global n
    n += 1
    ws.send(json.dumps({'id': n, 'method': 'Runtime.evaluate', 'params': {'expression': code, 'returnByValue': True, 'awaitPromise': True}}))
    while True:
        m = json.loads(ws.recv())
        if m.get('id') == n: return m['result'].get('exceptionDetails') or m['result']['result'].get('value')
print('versi', js('NATIVE.version()'), 'saveddata', js('localStorage.setItem("x","1")||localStorage.getItem("x")'))
print('notice', js("$('notice').innerText"))
for a, b, text in [('zh', 'id', '今天我們要講經濟學的基本概念。需求增加的時候，價格就會上升。'), ('en', 'zh', 'Welcome to the lecture. Please open the textbook.'), ('id', 'en', 'Dosen menjelaskan materi ujian minggu depan.')]:
    js(f"setPair('{a}','{b}')")
    time.sleep(2)
    js('download()')
    t0 = time.time()
    for i in range(120):
        if js(f"localReady.has('{a}>{b}')"): break
        if i % 10 == 5:
            print(subprocess.run('adb shell "content query --uri content://downloads/my_downloads; dumpsys jobscheduler | grep -iA12 downloads | head -30"', shell=True, capture_output=True, text=True).stdout[:3000])
        time.sleep(2)
    print(round(time.time() - t0), 'detik', a, b, 'siap', js(f"localReady.has('{a}>{b}')"), js("$('notice').innerText"))
    js(f"addFinal('{a}', {json.dumps(text)})")
    time.sleep(5)
    print(js("[...document.querySelectorAll('.txt')].pop().textContent"), '|', js("[...document.querySelectorAll('.err')].pop().textContent"))
subprocess.run('adb exec-out screencap -p > out/2-terjemah.png', shell=True)
js("$('clear').click(); setPair('en','id'); window.S=0; const _s=NATIVE.start; $('mic').click()")
for i in range(24):
    time.sleep(5)
    print((i + 1) * 5, js("[want, $('status').textContent, para && para.interim].join(' / ')"))
    if i == 9: subprocess.run('adb exec-out screencap -p > out/2-kuliah.png', shell=True)
js("if (want) $('mic').click()")
time.sleep(4)
print('mati', js("[want, !!cur, $('mic').innerText].join(' / ')"))
for a, b in js("[...document.querySelectorAll('.para')].map(p => [p.querySelector('.src').innerText, p.querySelector('.txt').innerText])"):
    print('SRC', a); print('OUT', b)
