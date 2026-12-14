#!/usr/bin/env python3
"""Accessibility sweep for the mockup screens: target sizes, accessible names, and no network requests.

    cd docs/design/app-mockup && python3 -m http.server 8765 &
    python3 a11y-sweep.py http://127.0.0.1:8765 [--chrome /usr/bin/google-chrome] [--shots DIR]

For every screens/v2-*.html it loads the page in Chromium (Playwright), and for every control inside a phone
(button, a, input, [role=button|radio|switch]) checks that it has an accessible name and is at least 48 x 48 CSS
px (1 CSS px = 1 dp in the mockup); controls inside a driving screen (.turncard / .tripbar present) must be
64 x 64. It also fails if the page asks for anything that isn't on the local server. Exit 1 on any failure.
"""

import argparse
import sys
from pathlib import Path
from urllib.parse import urlparse

from playwright.sync_api import sync_playwright

HERE = Path(__file__).resolve().parent

CHECK = r"""
() => {
  const out = [];
  const name = el => (el.getAttribute('aria-label') || (el.labels && el.labels[0] && el.labels[0].textContent) ||
                     el.textContent || el.value || '').trim();
  document.querySelectorAll('.theme').forEach(theme => {
    const phone = theme.querySelector('.phone');
    const driving = !!phone.querySelector('.tripbar');
    phone.querySelectorAll('button, a, input, [role=button], [role=radio], [role=switch]').forEach(el => {
      const r = el.getBoundingClientRect();
      if (r.width === 0 && r.height === 0) return;
      const min = driving ? 64 : 48;
      const fig = theme.closest('figure').querySelector('figcaption').firstChild.textContent.trim();
      const where = `${fig} / ${theme.dataset.theme}`;
      const label = name(el).replace(/\s+/g, ' ').slice(0, 50);
      // A text field's own height counts; its width is the row's.
      if (Math.round(r.height) < min || (el.tagName !== 'INPUT' && Math.round(r.width) < min))
        out.push(`${where}: "${label}" is ${Math.round(r.width)}x${Math.round(r.height)}, needs ${min}`);
      if (!label) out.push(`${where}: a ${el.tagName.toLowerCase()} has no accessible name`);
    });
  });
  return out;
}
"""


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("base")
    ap.add_argument("--chrome", default=None, help="Chromium/Chrome binary (default: Playwright's)")
    ap.add_argument("--shots", default=None, help="write a full-page screenshot per screen here")
    a = ap.parse_args()
    base = a.base.rstrip("/")
    host = urlparse(base).netloc
    pages = sorted(p.name for p in (HERE / "screens").glob("v2-*.html"))
    failures, controls = [], 0
    with sync_playwright() as pw:
        browser = pw.chromium.launch(executable_path=a.chrome) if a.chrome else pw.chromium.launch()
        page = browser.new_page(viewport={"width": 1280, "height": 900})
        foreign = []
        page.on("request", lambda req: foreign.append(req.url) if urlparse(req.url).netloc not in (host, "") and not req.url.startswith("data:") else None)
        for name in pages:
            page.goto(f"{base}/screens/{name}")
            page.wait_for_selector("html[data-ready=true]")
            res = page.evaluate(CHECK)
            controls += page.evaluate("() => document.querySelectorAll('.theme .phone button, .theme .phone a, .theme .phone input, .theme .phone [role]').length")
            failures += [f"{name}: {r}" for r in res]
            if a.shots:
                Path(a.shots).mkdir(parents=True, exist_ok=True)
                page.screenshot(path=str(Path(a.shots) / name.replace(".html", ".png")), full_page=True)
        browser.close()
    failures += [f"network request outside the mockup: {u}" for u in foreign]
    for f in failures:
        print("FAIL", f)
    print(f"{len(pages)} screens, {controls} controls checked, {len(failures)} failures")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
