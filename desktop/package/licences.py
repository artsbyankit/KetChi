#!/usr/bin/env python3
"""Writes THIRD-PARTY-LICENSES.txt for the desktop app on all three systems. Run it after changing a library."""
import glob, os, re, subprocess
from collections import defaultdict

desktop = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
packages = set()
for target in ["aarch64-apple-darwin", "x86_64-apple-darwin", "x86_64-pc-windows-msvc", "x86_64-unknown-linux-gnu"]:
    tree = subprocess.run(["cargo", "tree", "--locked", "--target", target, "-e", "normal", "--prefix", "none", "-f", "{p}|{l}"],
                          cwd=desktop, capture_output=True, text=True, check=True).stdout
    packages.update(line.replace(" (*)", "") for line in tree.splitlines() if line)
texts, missing = defaultdict(set), []
for line in sorted(packages):
    package, licence = line.split("|")
    if package.startswith("ketchi-"):
        continue
    name, version = package.split()[:2]
    label = f"{name} {version[1:]} ({licence})"
    folders = glob.glob(os.path.expanduser(f"~/.cargo/registry/src/*/{name}-{version[1:]}"))
    # The fonts inside egui have licences of their own.
    files = sorted(f for d in folders for f in glob.glob(d + "/*") + glob.glob(d + "/fonts/*.txt") + glob.glob(d + "/LICENSES/*")
                   if (re.match(r"(?i)(licen[cs]e|copying|copyright|notice|unlicense)", os.path.basename(f)) or "/fonts/" in f
                       or "/LICENSES/" in f) and os.path.isfile(f))
    if not files:
        missing.append(label)
    for f in files:
        texts[open(f, encoding="utf-8", errors="replace").read().strip()].add(label)
with open(f"{desktop}/THIRD-PARTY-LICENSES.txt", "w", encoding="utf-8") as out:
    out.write("The licences of the software inside KetChi for macOS, Windows and Linux. The player engine, mpv, isn't inside: KetChi uses\n"
              "the one on the computer.\n")
    for text, users in sorted(texts.items(), key=lambda t: sorted(t[1])[0]):
        out.write(f"\n{'=' * 80}\nUsed by: {', '.join(sorted(users))}\n\n{text}\n")
    noto = open(f"{desktop}/fonts/OFL.txt", encoding="utf-8").read().strip()
    out.write(f"\n{'=' * 80}\nUsed by: Noto Color Emoji, by Google\n\n{noto}\n")
    apache = open(f"{desktop}/../docs/licences/apache.txt", encoding="utf-8").read().split("\n", 1)[1].strip()
    out.write(f"\n{'=' * 80}\nThe Apache License 2.0, for everything above and below that offers it\n\n{apache}\n")
    out.write(f"\n{'=' * 80}\nThese name their licence but come without its text: {', '.join(missing)}\n")
print(len(texts), "texts;", len(missing), "without one:", ", ".join(missing))
