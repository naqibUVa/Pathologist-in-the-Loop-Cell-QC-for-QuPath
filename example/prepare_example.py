"""Makes the example image from the public TCGA slide. The result is already in this folder,
so you only need this script to reproduce it or to choose another region.

    pip install numpy openslide-python openslide-bin tifffile imagecodecs
    python prepare_example.py                    # downloads the slide (390.6 MB) first
    python prepare_example.py --slide FILE.svs   # uses a slide you already have
"""
import argparse
import tempfile
import urllib.request
from pathlib import Path

import numpy as np
import openslide
import tifffile

URL = 'https://api.gdc.cancer.gov/data/4a1d3e85-21a8-493f-bc5a-663e3299113c'  # TCGA-F7-A50J-01Z-00-DX1
X, Y, SIZE = 8128, 24386, 4096  # region, in full-resolution pixels
HERE = Path(__file__).parent

parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
parser.add_argument('--slide', type=Path, help='slide file; downloaded if left out')
parser.add_argument('--out', type=Path, default=HERE / 'tcga_hnsc_crop.ome.tif')
args = parser.parse_args()

if args.slide is None:
    args.slide = Path(tempfile.gettempdir()) / 'TCGA-F7-A50J-01Z-00-DX1.svs'
    if not args.slide.exists():
        print('Downloading the slide from the NCI Genomic Data Commons...')
        part = args.slide.with_suffix('.part')
        urllib.request.urlretrieve(URL, part)
        part.rename(args.slide)

slide = openslide.OpenSlide(str(args.slide))
um_per_px = round(float(slide.properties['openslide.mpp-x']), 4)
rgb = np.asarray(slide.read_region((X, Y), 0, (SIZE, SIZE)).convert('RGB'))
tifffile.imwrite(args.out, rgb, photometric='rgb', tile=(512, 512), compression='jpeg', compressionargs={'level': 90},
                 metadata={'axes': 'YXS', 'PhysicalSizeX': um_per_px, 'PhysicalSizeY': um_per_px})
print(f'Wrote {args.out} ({args.out.stat().st_size / 1e6:.1f} MB, {um_per_px} um per pixel)')
