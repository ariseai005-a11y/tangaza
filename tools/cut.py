# Cuts the example photos out with ISNet (same model the app was tested with) and writes cut/<name>.webp
import json, os, io, urllib.request
import numpy as np, onnxruntime as ort
from PIL import Image, ImageDraw
urls = json.load(open('tools/cut-urls.json')); os.makedirs('cut', exist_ok=True)
S = ort.InferenceSession('isnet.onnx', providers=['CPUExecutionProvider']); inp = S.get_inputs()[0].name
report = json.load(open('cut/report.json')) if os.path.exists('cut/report.json') else {}
for u in urls:
    k = u.split('/')[-1].rsplit('_', 1)[0]; out = f'cut/{k}.webp'
    if os.path.exists(out): continue
    try:
        req = urllib.request.Request(u, headers={'User-Agent': 'Mozilla/5.0'})
        im = Image.open(io.BytesIO(urllib.request.urlopen(req, timeout=60).read())).convert('RGBA')
        x = np.asarray(im.convert('RGB').resize((1024, 1024), Image.BILINEAR), dtype=np.float32) / 255.0 - 0.5
        m = S.run(None, {inp: x.transpose(2, 0, 1)[None]})[0][0, 0]
        m = (m - m.min()) / max(1e-6, m.max() - m.min()); m = np.clip((m - 0.06) / 0.86, 0, 1)
        s = min(1, 1000 / max(im.size)); W, H = round(im.width * s), round(im.height * s)
        mask = Image.fromarray((m * 255).astype(np.uint8)).resize((W, H), Image.BILINEAR)
        rgba = im.resize((W, H), Image.LANCZOS); a = np.minimum(np.asarray(rgba)[..., 3], np.asarray(mask)); rgba.putalpha(Image.fromarray(a))
        rgba.save(out, 'WEBP', quality=82, method=6)
        report[k] = {'w': W, 'h': H, 'cov': round(float((a > 128).mean()) * 100, 1)}
        print(k, report[k], flush=True)
    except Exception as e:
        print('ERR', k, e, flush=True); report[k] = {'err': str(e)}
json.dump(report, open('cut/report.json', 'w'), indent=0)
names = sorted(f[:-5] for f in os.listdir('cut') if f.endswith('.webp')); os.makedirs('tools/sheets', exist_ok=True)
for p in range(0, len(names), 24):
    sh = Image.new('RGB', (6 * 220, 4 * 300), (40, 160, 90)); d = ImageDraw.Draw(sh)
    for i, n in enumerate(names[p:p + 24]):
        t = Image.open(f'cut/{n}.webp'); t.thumbnail((216, 280)); cx, cy = (i % 6) * 220 + 2, (i // 6) * 300 + 18
        sh.paste(t, (cx, cy), t); d.text((cx, cy - 15), f'{p + i} {n[:26]}', fill=(255, 255, 0))
    sh.save(f'tools/sheets/sheet{p // 24:02d}.jpg', quality=80)
