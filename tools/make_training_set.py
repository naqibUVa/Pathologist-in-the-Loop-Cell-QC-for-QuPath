"""Turns a review log into training data: only cells an expert confirmed or corrected.

    python make_training_set.py cell_review_log.csv cells.geojson training
    python make_training_set.py cell_review_log.csv cells.geojson training --image slide.ome.tif --size 64

Writes training/reviewed_cells.geojson and training/labels.csv. With --image, it also saves one
picture per cell in training/patches/<class>/. Cells marked unsure or undone are left out. If a cell
was reviewed more than once, the last decision counts. Use one image's log rows at a time (--name).
Needs: only Python. For --image: numpy, pillow, tifffile, imagecodecs
"""
import argparse
import csv
import json
import re
from collections import Counter
from pathlib import Path

p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
p.add_argument('log', type=Path)
p.add_argument('cells', type=Path)
p.add_argument('out', type=Path)
p.add_argument('--name', help='image name in the log; needed if the log covers several images')
p.add_argument('--image', type=Path)
p.add_argument('--size', type=int, default=64, help='patch width in pixels')
a = p.parse_args()

with open(a.log, newline='', encoding='utf-8') as f:
    rows = list(csv.DictReader(f))
names = sorted({r['image'] for r in rows})
if a.name:
    rows = [r for r in rows if r['image'] == a.name]
elif len(names) > 1:
    raise SystemExit('The log covers several images. Choose one with --name:\n  ' + '\n  '.join(names))
last = {r['source_id'] or r['cell_id']: r for r in rows}  # later rows replace earlier ones
keep = {k: r for k, r in last.items() if r['action'] in ('confirmed', 'changed')}

data = json.loads(a.cells.read_text(encoding='utf-8'))
found = {}
for cell in data['features'] if isinstance(data, dict) else data:
    r = keep.get(str(cell.get('id')))
    if r is None:
        continue
    props = cell['properties']
    old = props.get('classification') or {}
    props['classification'] = old if old.get('name') == r['final_label'] else {'name': r['final_label'], 'color': [128, 128, 128]}
    props['name'] = r['final_label']
    props['metadata'] = {'model_label': r['model_label'], 'review': r['action'], 'reviewer': r['reviewer']}
    found[str(cell['id'])] = cell
if len(found) < len(keep):
    print(f'Warning: {len(keep) - len(found)} reviewed cells are not in {a.cells.name}')

a.out.mkdir(parents=True, exist_ok=True)
(a.out / 'reviewed_cells.geojson').write_text(json.dumps({'type': 'FeatureCollection', 'features': list(found.values())}), encoding='utf-8')
fields = ['id', 'x_px', 'y_px', 'label', 'model_label', 'model_confidence', 'reviewer', 'patch']
pixels = None
if a.image:
    import numpy as np
    import tifffile
    from PIL import Image
    pixels = tifffile.imread(a.image)
    half = a.size // 2
    pixels = np.pad(pixels, ((half, half), (half, half), (0, 0)), constant_values=255)
with open(a.out / 'labels.csv', 'w', newline='', encoding='utf-8') as f:
    w = csv.DictWriter(f, fields)
    w.writeheader()
    for key in found:
        r, patch = keep[key], ''
        x, y = int(r['x_px']), int(r['y_px'])
        safe = lambda s: re.sub(r'[^\w-]+', '_', s)
        if pixels is not None:
            patch = f"patches/{safe(r['final_label'])}/{safe(key)}.png"
            (a.out / patch).parent.mkdir(parents=True, exist_ok=True)
            Image.fromarray(pixels[y:y + a.size, x:x + a.size]).save(a.out / patch)
        w.writerow(dict(zip(fields, [key, x, y, r['final_label'], r['model_label'], r['model_confidence'], r['reviewer'], patch])))
print(f'{len(found)} reviewed cells:', dict(Counter(keep[k]['final_label'] for k in found)))
