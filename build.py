"""Puts src/page.html inside the script, so users only need one file: cell_review.groovy"""
from pathlib import Path

root = Path(__file__).parent
page = (root / 'src/page.html').read_text(encoding='utf-8')
if "'''" in page or '\\' in page:
    raise SystemExit("page.html must not contain ''' or a backslash: both have a special meaning in Groovy strings")
script = (root / 'src/cell_review.template.groovy').read_text(encoding='utf-8')
(root / 'cell_review.groovy').write_text(script.replace('@@HTML@@', page), encoding='utf-8')
print('Wrote cell_review.groovy')
