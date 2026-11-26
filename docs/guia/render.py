"""Genera el manual oficial: portada + guía en un solo PDF.

Uso:  python3 docs/guia/render.py      (requiere playwright y pypdf)
Salida: docs/MediTag-Guia-de-uso.pdf (la app lo abre desde «Acerca de»: no cambiar el nombre)
La versión se lee de app/build.gradle.kts (versionName).
Comprueba que en ninguna página el contenido se mete en el pie (.foot).
"""
import base64, datetime, pathlib, re, sys, tempfile
from playwright.sync_api import sync_playwright
from pypdf import PdfReader, PdfWriter

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent.parent
OUT = HERE.parent / "MediTag-Guia-de-uso.pdf"
MESES = "enero febrero marzo abril mayo junio julio agosto septiembre octubre noviembre diciembre".split()

version = re.search(r'versionName = "([^"]+)"', (ROOT / "app/build.gradle.kts").read_text()).group(1)
hoy = datetime.date.today()
fecha = f"{MESES[hoy.month - 1]} {hoy.year}"
svg = (HERE / "qr.svg").read_text()
svg = svg[svg.index("<svg"):]
# Logo de AHIDA incrustado en el HTML (portada, primera página y final de la guía)
logo = "data:image/jpeg;base64," + base64.b64encode((HERE / "ahida-logo.jpg").read_bytes()).decode()

def fill(name):
    html = (HERE / name).read_text().replace("__QR__", svg).replace("__LOGO__", logo).replace("__VERSION__", version).replace("__FECHA__", fecha)
    tmp = HERE / ("_build_" + name)
    tmp.write_text(html)
    return tmp

# Para cada página: cuánto sobra entre el contenido y el pie (en px; negativo = se mete en el pie)
CHECK = """() => [...document.querySelectorAll('section.page')].map((pg, i) => {
  const foot = pg.querySelector('.foot'); if (!foot) return [i + 1, 999];
  let bottom = 0;
  for (const el of pg.querySelectorAll('*')) {
    if (foot.contains(el) || el.closest('.foot')) continue;
    const r = el.getBoundingClientRect(); if (r.height) bottom = Math.max(bottom, r.bottom);
  }
  return [i + 1, Math.round(foot.getBoundingClientRect().top - bottom)];
})"""

with tempfile.TemporaryDirectory() as td, sync_playwright() as p:
    b = p.chromium.launch()
    page = b.new_page()
    page.set_viewport_size({"width": 794, "height": 1123})  # A4 a 96 ppp
    cover, guide = fill("portada.html"), fill("guia.html")
    page.goto(cover.as_uri()); page.wait_for_timeout(300)
    page.pdf(path=f"{td}/portada.pdf", width="210mm", height="297mm", print_background=True, scale=1,
             margin={"top": "0", "bottom": "0", "left": "0", "right": "0"})
    page.goto(guide.as_uri()); page.wait_for_timeout(300)
    gaps = page.evaluate(CHECK)
    page.pdf(path=f"{td}/guia.pdf", width="210mm", height="297mm", print_background=True,
             margin={"top": "0", "bottom": "0", "left": "0", "right": "0"})
    b.close()
    cover.unlink(); guide.unlink()
    w = PdfWriter()
    for f in ("portada.pdf", "guia.pdf"):
        for pg in PdfReader(f"{td}/{f}").pages:
            w.add_page(pg)
    w.add_metadata({"/Title": "MediTag · AHIDA · Guía de instalación y uso", "/Author": "AHIDA · code by Hombrelobo",
                    "/Subject": f"Versión {version}"})
    with open(OUT, "wb") as o:
        w.write(o)
print(f"{OUT} · versión {version} · {len(PdfReader(OUT).pages)} páginas")
bad = [g for g in gaps if g[1] < 2]
print("Margen sobre el pie (px) por página de la guía:", gaps)
if bad:
    print("ERROR: contenido encima del pie en las páginas", bad); sys.exit(1)
