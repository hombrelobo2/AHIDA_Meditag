#!/usr/bin/env python3
"""Actualiza los archivos de traducción (formato gettext, como Flask-Babel).

    python3 i18n/actualizar.py

1. Lee los textos en castellano de app/src/main/res/values/strings.xml.
2. Genera i18n/messages.pot (la plantilla, con las notas para el traductor).
3. Actualiza i18n/eu.po e i18n/en.po:
   - añade los textos nuevos (vacíos, para traducir);
   - conserva las traducciones existentes;
   - si el texto en castellano ha cambiado, marca la traducción como «fuzzy»
     (a revisar). Mientras esté «fuzzy», la app muestra el texto en castellano.
   - quita los textos que ya no existen.

Para añadir un idioma: crea i18n/XX.po (copia de messages.pot), añade «XX» a
IDIOMAS más abajo, a app/src/main/res/xml/locales_config.xml y al selector (Lang.kt).

Solo usa la librería estándar de Python. Al compilar, Gradle convierte los .po
a values-XX/strings.xml automáticamente (ver app/build.gradle.kts).
"""
import datetime
import pathlib
import re
import xml.etree.ElementTree as ET

RAIZ = pathlib.Path(__file__).resolve().parent.parent
FUENTE = RAIZ / "app/src/main/res/values/strings.xml"
DIR = RAIZ / "i18n"
IDIOMAS = {"eu": "Euskara", "en": "English"}
# Nota que se pone al principio de cada .po (estado de la traducción)
ESTADO = {"eu": "BORRADOR: pendiente de revisión por una persona euskaldun."}


def desescapar_android(t: str) -> str:
    """Texto de strings.xml -> texto real."""
    out, i = [], 0
    while i < len(t):
        c = t[i]
        if c == "\\" and i + 1 < len(t):
            n = t[i + 1]
            out.append({"n": "\n", "t": "\t"}.get(n, n))
            i += 2
        else:
            out.append(c)
            i += 1
    return "".join(out)


def leer_fuente():
    """Lista de (clave, texto, nota) en el orden del archivo."""
    xml = FUENTE.read_text(encoding="utf-8")
    entradas, nota = [], None
    # Recorremos comentarios y <string> en orden para asociar cada nota a su texto
    for m in re.finditer(r"<!--(.*?)-->|<string\s+([^>]*)>(.*?)</string>", xml, re.S):
        if m.group(1) is not None:
            nota = " ".join(l.strip() for l in m.group(1).strip().splitlines())
            continue
        attrs, valor = m.group(2), m.group(3)
        clave = re.search(r'name="([^"]+)"', attrs).group(1)
        if 'translatable="false"' in attrs:
            nota = None
            continue
        texto = desescapar_android(ET.fromstring(f"<x>{valor}</x>").text or "")
        if nota and nota.startswith("="):
            nota = None  # los títulos de bloque (===== … =====) no son notas
        entradas.append((clave, texto, nota))
        nota = None
    return entradas


def po_cadena(t: str) -> str:
    t = t.replace("\\", "\\\\").replace('"', '\\"').replace("\t", "\\t")
    if "\n" in t:
        partes = t.split("\n")
        lineas = [p + "\\n" for p in partes[:-1]] + ([partes[-1]] if partes[-1] else [])
        return '""\n' + "\n".join(f'"{l}"' for l in lineas)
    return f'"{t}"'


def leer_po(ruta: pathlib.Path):
    """{clave: (msgid, msgstr, fuzzy)} de un .po existente."""
    if not ruta.exists():
        return {}
    res, cur, campo, fuzzy = {}, {}, None, False

    def cerrar():
        nonlocal cur, fuzzy
        if "msgctxt" in cur:
            res[cur["msgctxt"]] = (cur.get("msgid", ""), cur.get("msgstr", ""), fuzzy)
        cur, fuzzy = {}, False

    def des(s):
        return re.sub(r'\\(.)', lambda m: {"n": "\n", "t": "\t"}.get(m.group(1), m.group(1)), s)

    for linea in ruta.read_text(encoding="utf-8").splitlines():
        linea = linea.strip()
        if not linea:
            cerrar(); campo = None
        elif linea.startswith("#,") and "fuzzy" in linea:
            fuzzy = True
        elif linea.startswith("#"):
            continue
        else:
            m = re.match(r'(msgctxt|msgid|msgstr)\s+"(.*)"$', linea)
            if m:
                campo = m.group(1); cur[campo] = des(m.group(2))
            elif linea.startswith('"') and campo:
                cur[campo] += des(linea[1:-1])
    cerrar()
    return res


def escribir(ruta, idioma, nombre, entradas, previas):
    ahora = datetime.datetime.now().strftime("%Y-%m-%d %H:%M%z") or ""
    cab = [
        f"# Traducción de «MediTag» — {nombre or 'plantilla'}",
        "# Copyright (C) MediTag — Licencia GPL-3.0",
        "#",
        "# Para el traductor: rellena cada msgstr con la traducción del msgid.",
        "# - msgctxt es solo un identificador interno: no lo cambies.",
        "# - Mantén igual los marcadores %1$d, %1$s, %2$d… (se sustituyen por números o textos).",
        "# - Los emojis (💊, 🩺, 📌, ✔…) pueden quedarse igual.",
        "# - Si dejas un msgstr vacío, la app mostrará ese texto en castellano.",
        *([f"# - Estado: {ESTADO[idioma]}"] if idioma in ESTADO else []),
        "#",
        'msgid ""',
        'msgstr ""',
        '"Project-Id-Version: MediTag\\n"',
        f'"POT-Creation-Date: {ahora}\\n"',
        f'"Language: {idioma}\\n"' if idioma else '"Language: \\n"',
        '"MIME-Version: 1.0\\n"',
        '"Content-Type: text/plain; charset=UTF-8\\n"',
        '"Content-Transfer-Encoding: 8bit\\n"',
        "",
    ]
    cuerpo, faltan, revisar = [], 0, 0
    for clave, texto, nota in entradas:
        trad, fuzzy = "", False
        if clave in previas:
            msgid_prev, trad, fuzzy = previas[clave]
            if trad and msgid_prev != texto:
                fuzzy = True  # el castellano cambió: hay que revisar la traducción
        if nota:
            cuerpo.append(f"#. {nota}")
        cuerpo.append(f"#: app/src/main/res/values/strings.xml:{clave}")
        if fuzzy and trad and idioma:
            cuerpo.append("#, fuzzy")
            revisar += 1
        if not trad:
            faltan += 1
        cuerpo += [f"msgctxt {po_cadena(clave)}", f"msgid {po_cadena(texto)}",
                   f"msgstr {po_cadena(trad if idioma else '')}", ""]
    ruta.write_text("\n".join(cab + cuerpo), encoding="utf-8")
    return faltan, revisar


def main():
    entradas = leer_fuente()
    escribir(DIR / "messages.pot", "", "", entradas, {})
    print(f"messages.pot: {len(entradas)} textos")
    for cod, nombre in IDIOMAS.items():
        ruta = DIR / f"{cod}.po"
        faltan, revisar = escribir(ruta, cod, nombre, entradas, leer_po(ruta))
        print(f"{cod}.po: {len(entradas) - faltan} traducidos, {faltan} sin traducir, {revisar} a revisar (fuzzy)")


if __name__ == "__main__":
    main()
