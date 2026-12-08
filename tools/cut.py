# Cuts the example photos out with ISNet and writes cut/<name>.webp. Usage: python tools/cut.py SHARD SHARDS
import json, os, io, sys, time, urllib.request
import numpy as np, onnxruntime as ort
from PIL import Image
sh, n = (int(sys.argv[1]), int(sys.argv[2])) if len(sys.argv) > 2 else (0, 1)
urls = json.load(open('tools/cut-urls.json'))[sh::n]; os.makedirs('out', exist_ok=True)
done = set(json.load(open('cut/report.json'))) if os.path.exists('cut/report.json') else set()
S = ort.InferenceSession('isnet.onnx', providers=['CPUExecutionProvider']); inp = S.get_inputs()[0].name
report = {}
for u in urls:
    k = ('px-' + u.split('/photos/')[1].split('/')[0]) if 'pexels.com' in u else u.split('/')[-1].rsplit('_', 1)[0]
    if k in done: continue
    try:
        req = urllib.request.Request(u, headers={'User-Agent': 'Mozilla/5.0'})
        im = Image.open(io.BytesIO(urllib.request.urlopen(req, timeout=60).read())).convert('RGBA')
        x = np.asarray(im.convert('RGB').resize((1024, 1024), Image.BILINEAR), dtype=np.float32) / 255.0 - 0.5
        m = S.run(None, {inp: x.transpose(2, 0, 1)[None]})[0][0, 0]
        m = (m - m.min()) / max(1e-6, m.max() - m.min()); m = np.clip((m - 0.06) / 0.86, 0, 1)
        s = min(1, 1000 / max(im.size)); W, H = round(im.width * s), round(im.height * s)
        mask = Image.fromarray((m * 255).astype(np.uint8)).resize((W, H), Image.BILINEAR)
        rgba = im.resize((W, H), Image.LANCZOS); a = np.minimum(np.asarray(rgba)[..., 3], np.asarray(mask)); rgba.putalpha(Image.fromarray(a))
        rgba.save(f'out/{k}.webp', 'WEBP', quality=82, method=6)
        report[k] = {'w': W, 'h': H, 'cov': round(float((a > 128).mean()) * 100, 1), 'soft': round(float(((a > 20) & (a < 235)).mean()) * 100, 1)}
        print(k, report[k], flush=True)
    except Exception as e:
        print('ERR', k, e, flush=True); report[k] = {'err': str(e)}
    time.sleep(2)
json.dump(report, open(f'out/report-{sh}.json', 'w'))
