#!/usr/bin/env python3
"""Aufgabe: Generatorergebnisse und Roborazzi-Abdeckung unabhängig vergleichen.
Ein-/Ausgabe: Repository oder Testbericht -> Exitstatus mit fehlerhaften relativen Pfaden.
Nebenwirkungen: erzeugt ausschließlich temporäre Vergleichsdateien, liest den Testbericht.
Nicht zuständig: Baselines aufnehmen, Quelltexte ändern, Gerätetests oder Veröffentlichung.
"""
import argparse
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
MAIN = Path("app/src/main")
CODE = MAIN / "java/com/tequila/tumcalendarcontrol"
DRAW = MAIN / "res/drawable"
ZH = MAIN / "res/values-zh/strings.xml"
CATALOG = CODE / "i18n/MessageSources.kt"
TABLE = CODE / "widget/WidgetBackgroundTable.kt"


def message_templates(root):
    """Jede Übersetzung direkt prüfen, bevor Android fehlende Schlüssel durch Englisch ersetzt."""
    reference = None
    for folder in ("values-zh", "values", "values-de"):
        document = ET.parse(root / MAIN / "res" / folder / "strings.xml")
        entries = {}
        for node in document.findall("string"):
            key = node.get("name", "")
            if not key.startswith("msg_"):
                continue
            value = "".join(node.itertext()).strip().strip('"').strip()
            if key in entries or not re.fullmatch(r"msg_[0-9]{4}", key) or not value:
                sys.exit(f"Ungültiger oder doppelter Eintrag: {folder}/{key}")
            entries[key] = sorted(re.findall(r"\{[0-9]+\}", value))
        if not entries:
            sys.exit(f"Keine Vorlagen in {folder}")
        if reference is None:
            reference = entries
        elif entries != reference:
            delta = sorted(k for k in entries.keys() | reference.keys() if entries.get(k) != reference.get(k))
            sys.exit(f"Schlüssel oder Platzhalter abweichend: {folder}/" + ", ".join(delta))
    print(f"{len(reference)} Vorlagen in drei Sprachen geprüft.")


def generated(root):
    """In einer isolierten Verzeichnisstruktur beide Originalgeneratoren ausführen."""
    message_templates(root)
    with tempfile.TemporaryDirectory() as work:
        temp = Path(work)
        for directory in (Path("scripts"), ZH.parent, CATALOG.parent, TABLE.parent, DRAW):
            (temp / directory).mkdir(exist_ok=True, parents=True)
        shutil.copyfile(root / ZH, temp / ZH)
        for name in ("generate_message_catalog.py", "generate_widget_backgrounds.py"):
            script = Path("scripts") / name
            shutil.copyfile(root / script, temp / script)
            subprocess.run([sys.executable, "-B", str(temp / script)], cwd=temp, check=True)
        paths = {CATALOG, TABLE}
        for source in (root, temp):
            paths.update(p.relative_to(source) for p in (source / DRAW).glob("widget_bg_*.xml"))
        drift = [str(p) for p in sorted(paths) if not (root / p).is_file()
                 or not (temp / p).is_file() or (temp / p).read_bytes() != (root / p).read_bytes()]
        if drift:
            sys.exit("Generierte Dateien weichen ab: " + ", ".join(drift))
        print(f"{len(paths)} generierte Dateien stimmen überein.")


def screenshots(root):
    """Auch einen grünen Testlauf ohne wirklichen Bildvergleich zurückweisen."""
    report = root / "app/build/test-results/roborazzi/debug/results-summary.json"
    data = json.loads(report.read_text(encoding="utf-8"))
    expected = {p.resolve() for p in (root / "app/src/test/screenshots").rglob("*.png")}
    actual = {(root / "app" / row["golden_file_path"]).resolve()
              for row in data["results"] if row["type"] == "unchanged"}
    if not expected or actual != expected or len(data["results"]) != len(expected):
        sys.exit("Bildvergleich fehlt, ist unvollständig oder enthält Abweichungen.")
    print(f"{len(expected)} Baselines vollständig verglichen.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--screenshots", action="store_true")
    options = parser.parse_args()
    (screenshots if options.screenshots else generated)(ROOT)
