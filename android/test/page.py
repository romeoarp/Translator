import json, subprocess, time, urllib.request
from websocket import create_connection
A = 'io.github.romeoarp.translator'
def adb(c): return subprocess.run('adb ' + c, shell=True, capture_output=True, text=True).stdout.strip()
for attempt in range(12): # sistem emulator yang baru menyala kadang mematikan aplikasi
    try:
        if not adb(f'shell pidof {A}'): print('mulai', adb(f'shell am start -W -n {A}/.MainActivity')[:20]); time.sleep(8)
        adb('forward tcp:9222 localabstract:webview_devtools_remote_' + adb(f'shell pidof {A}'))
        url = json.load(urllib.request.urlopen('http://localhost:9222/json', timeout=10))[0]['webSocketDebuggerUrl']
        ws = create_connection(url, suppress_origin=True, timeout=60)
        break
    except Exception as e: print('ulang', e); time.sleep(10)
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
events = {}
# Terjemahan dan animasi dimatikan supaya CPU emulator cukup untuk pengenal suara.
js("refresh = p => { p.said.textContent = joinSegs(p); p.soon.textContent = ' ' + p.interim; }; document.head.append(Object.assign(document.createElement('style'), {textContent: '*{animation:none!important;transition:none!important}'}))")
for file, gain, mode in [('jauh', 12, m) for m in (0, 1, 7, 2, 3) * 2]:
    adb(f'shell run-as {A} cp /data/local/tmp/{file}.pcm files/test.pcm')
    js(f"$('log').replaceChildren(); para=null; $('clear').hidden=true; setPair('en','id'); NATIVE.setGain({100 + mode}); NATIVE.setGain({gain}); window.lv=[]; window.evs=[]; window.t0=Date.now(); window._on=window._on||onNative; window.onNative=m=>{{if(['partial','final','quiet','end','error'].includes(m.type))evs.push([Date.now()-t0,m.type,m.text]);if(m.type=='level')lv.push(+m.text);if(m.type=='mode')window.md=m.text;_on(m)}}; $('mic').click()")
    start = time.time()
    while time.time() - start < 230:
        time.sleep(3)
        idle = js("Date.now() - t0 - (evs.filter(e => e[1] != 'quiet').pop() || [0])[0]")
        if time.time() - start > 45 and idle > 15000: break
    if file == 'jauh': subprocess.run('adb exec-out screencap -p > out/2-kuliah.png', shell=True)
    js("if (want) $('mic').click()")
    time.sleep(4)
    src = js("[...document.querySelectorAll('.src')].map(p => p.innerText).join(' ')")
    norm = lambda t: ''.join(c if c.isalnum() else ' ' for c in t.lower()).split()
    import difflib
    ref = norm(open('android/test/lecture.txt').read())
    hit = sum(m.size for m in difflib.SequenceMatcher(None, ref, norm(src), False).get_matching_blocks())
    events[f'{file}-{gain}-{mode}-{len(events)}'] = js('evs')
    json.dump(events, open('out/events.json', 'w'), ensure_ascii=False)
    print('GAIN', round(time.time() - start), 'detik', file, gain, 'MODE', mode, js('md'), 'kata benar', hit, 'dari', len(ref), 'level', js("(a=>[a[a.length>>1],Math.max(...a)].join('/'))(lv.slice().sort((x,y)=>x-y))"))
    print('SRC', src)
