#!/usr/bin/env python3
"""Writes THIRD-PARTY-LICENSES.txt: the licence texts of everything inside the app. Run it after changing a library."""
import glob, os, re, subprocess
from collections import defaultdict

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
cargo = os.path.expanduser("~/.cargo/bin/cargo")
tree = subprocess.run([cargo, "tree", "--locked", "-p", "ketchi-android", "--target", "aarch64-linux-android",
                       "-e", "normal", "--prefix", "none", "-f", "{p}|{l}"],
                      cwd=f"{root}/rust", capture_output=True, text=True, check=True).stdout
texts, missing = defaultdict(list), []
for line in sorted(set(tree.splitlines())):
    package, licence = line.split("|")
    if "ketchi-" in package:
        continue
    name, version = package.split()[:2]
    label = f"{name} {version[1:]} ({licence.replace(' (*)', '')})"
    folders = glob.glob(os.path.expanduser(f"~/.cargo/registry/src/*/{name}-{version[1:]}"))
    files = sorted(f for d in folders for f in glob.glob(d + "/*")
                   if re.match(r"(?i)(licen[cs]e|copying|notice|unlicense)", os.path.basename(f)) and os.path.isfile(f))
    if not files:
        missing.append(label)
    for f in files:
        texts[open(f, encoding="utf-8", errors="replace").read().strip()].append(label)
with open(f"{root}/THIRD-PARTY-LICENSES.txt", "w", encoding="utf-8") as out:
    out.write("The licences of the software inside KetChi. THIRD_PARTY.md has the short list.\n")
    for f in sorted(glob.glob(f"{root}/docs/licences/*.txt")):
        out.write(f"\n{'=' * 80}\n{open(f, encoding='utf-8').read().strip()}\n")
    for text, users in sorted(texts.items(), key=lambda t: t[1][0]):
        out.write(f"\n{'=' * 80}\nUsed by: {', '.join(sorted(set(users)))}\n\n{text}\n")
    out.write(f"\n{'=' * 80}\nThese name their licence but come without its text: {', '.join(missing)}\n")
print(len(texts), "texts;", len(missing), "without one")
