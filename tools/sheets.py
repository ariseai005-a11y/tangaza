# Merges the parts and makes contact sheets (48 per page) of the new cutouts, so each one can be checked by eye
import json, os, glob
from PIL import Image, ImageDraw
rep = json.load(open('cut/report.json')) if os.path.exists('cut/report.json') else {}
new = []
for f in glob.glob('parts/*/report-*.json'):
    r = json.load(open(f)); d = os.path.dirname(f)
    for k, v in r.items():
        rep[k] = v
        if os.path.exists(f'{d}/{k}.webp'): os.replace(f'{d}/{k}.webp', f'cut/{k}.webp'); new.append(k)
json.dump(rep, open('cut/report.json', 'w'), indent=0)
new.sort(); os.makedirs('tools/sheets2', exist_ok=True); json.dump(new, open('tools/sheets2/order.json', 'w'))
for p in range(0, len(new), 48):
    sh = Image.new('RGB', (8 * 160, 6 * 200), (40, 160, 90)); d = ImageDraw.Draw(sh)
    for i, k in enumerate(new[p:p + 48]):
        t = Image.open(f'cut/{k}.webp'); t.thumbnail((156, 180)); cx, cy = (i % 8) * 160 + 2, (i // 8) * 200 + 14
        sh.paste(t, (cx, cy), t); d.text((cx, cy - 13), str(p + i), fill=(255, 255, 0))
    sh.save(f'tools/sheets2/s{p // 48:02d}.jpg', quality=80)
