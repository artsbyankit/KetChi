#!/usr/bin/env python3
"""Writes public/licences.txt: the licence texts of everything in the web version. Run it after changing a library."""
import glob, os, re, subprocess
from collections import defaultdict

web = os.path.dirname(os.path.abspath(__file__))
root = os.path.dirname(web)
tree = subprocess.run(["cargo", "tree", "--locked", "--offline", "--target", "wasm32-unknown-unknown", "-e", "normal", "--prefix", "none", "-f", "{p}|{l}"],
                      cwd=f"{web}/rust", capture_output=True, text=True, check=True).stdout
texts, missing = defaultdict(set), set()
for line in sorted(set(tree.splitlines())):
    package, licence = line.replace(" (*)", "").split("|")
    if package.startswith("ketchi-"):
        continue
    name, version = package.split()[:2]
    label = f"{name} {version[1:]} ({licence})"
    folders = glob.glob(os.path.expanduser(f"~/.cargo/registry/src/*/{name}-{version[1:]}"))
    files = [f for d in folders for f in glob.glob(d + "/*") if os.path.isfile(f)
             and re.match(r"(?i)(licen[cs]e|copying|notice|unlicense)", os.path.basename(f))]
    if not files:
        missing.add(label)
    for f in files:
        texts[open(f, encoding="utf-8", errors="replace").read().strip()].add(label)
line = "=" * 80
with open(f"{web}/public/licences.txt", "w", encoding="utf-8") as out:
    out.write(f"KetChi for the web\n\n{open(f'{root}/LICENSE', encoding='utf-8').read().strip()}\n\n{line}\nThe licences of the software inside it\n")
    for text, users in sorted(texts.items(), key=lambda t: min(t[1])):
        out.write(f"\n{line}\nUsed by: {', '.join(sorted(users))}\n\n{text}\n")
    if missing:
        out.write(f"\n{line}\nThese name their licence but come without its text: {', '.join(sorted(missing))}\n")
print(len(texts), "texts; without one:", ", ".join(sorted(missing)) or "none")
