#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DIST_DIR="$ROOT_DIR/dist"
APP_DIR="$DIST_DIR/DASH.app"
DMG_PATH="$DIST_DIR/DASH-3.0.1-arm64.dmg"

# 1. Ensure fresh release DASH.app exists
"$ROOT_DIR/scripts/build-app.sh"

echo "Bundling all Homebrew dynamic libraries into DASH.app/Contents/Frameworks..."
python3 - "$APP_DIR" <<'PY'
import os
import shutil
import subprocess
import sys
from collections import deque
from pathlib import Path

app_dir = Path(sys.argv[1]).resolve()
exe_path = app_dir / "Contents" / "MacOS" / "DASH"
fw_dir = app_dir / "Contents" / "Frameworks"
if fw_dir.exists():
    shutil.rmtree(fw_dir)
fw_dir.mkdir(parents=True, exist_ok=True)

def run(cmd):
    subprocess.run(cmd, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)

def otool_deps(binary_path: Path):
    out = subprocess.check_output(["otool", "-L", str(binary_path)], text=True)
    deps = []
    for line in out.splitlines()[1:]:
        line = line.strip()
        if not line:
            continue
        dep = line.split(" (", 1)[0].strip()
        deps.append(dep)
    return deps

def otool_rpaths(binary_path: Path):
    out = subprocess.check_output(["otool", "-l", str(binary_path)], text=True)
    rpaths = []
    lines = out.splitlines()
    for i, line in enumerate(lines):
        if "cmd LC_RPATH" in line:
            for j in range(i + 1, min(i + 5, len(lines))):
                s = lines[j].strip()
                if s.startswith("path "):
                    rpaths.append(s.split("path ", 1)[1].split(" (", 1)[0].strip())
                    break
    return rpaths

def is_external_dep(dep: str) -> bool:
    if dep.startswith("/System/") or dep.startswith("/usr/lib/"):
        return False
    if dep.startswith("@executable_path") or dep.startswith("@loader_path"):
        return False
    return True

def resolve_dep(dep: str, referencing_file: Path):
    if dep.startswith("@rpath/"):
        rel = dep[len("@rpath/"):]
        candidates = [
            Path("/opt/homebrew/lib") / rel,
            Path("/opt/homebrew/opt/mpv/lib") / rel,
            Path("/opt/homebrew/opt/libtorrent-rasterbar/lib") / rel,
            referencing_file.parent / rel,
        ]
        for c in candidates:
            if c.exists():
                return c.resolve()
        # Fallback search in /opt/homebrew/opt/*/lib
        for p in Path("/opt/homebrew/opt").glob(f"*/lib/{rel}"):
            if p.exists():
                return p.resolve()
        return None
    if dep.startswith("@loader_path/"):
        rel = dep[len("@loader_path/"):]
        c = (referencing_file.parent / rel).resolve()
        return c if c.exists() else None
    p = Path(dep)
    return p.resolve() if p.exists() else None

# Map canonical source path -> bundled filename in Contents/Frameworks/
bundled_by_real = {}
# Map bundled filename -> original source path (to resolve its own deps)
queue = deque()

# First inspect the main executable
def ensure_bundled(real_path: Path) -> str:
    if real_path in bundled_by_real:
        return bundled_by_real[real_path]
    name = real_path.name
    dest = fw_dir / name
    shutil.copy2(real_path, dest)
    os.chmod(dest, 0o755)
    bundled_by_real[real_path] = name
    queue.append((dest, real_path))
    return name

# Rewrite main executable
exe_changes = []
for dep in otool_deps(exe_path):
    if not is_external_dep(dep):
        continue
    real = resolve_dep(dep, exe_path)
    if real is None:
        print(f"Warning: could not resolve {dep} referenced by {exe_path}", file=sys.stderr)
        continue
    name = ensure_bundled(real)
    exe_changes.append((dep, f"@executable_path/../Frameworks/{name}"))

for old, new in exe_changes:
    run(["install_name_tool", "-change", old, new, str(exe_path)])

# Clean /opt/homebrew rpaths on main executable and ensure @executable_path/../Frameworks
existing_rpaths = otool_rpaths(exe_path)
for rp in existing_rpaths:
    if rp.startswith("/opt/homebrew"):
        run(["install_name_tool", "-delete_rpath", rp, str(exe_path)])
if "@executable_path/../Frameworks" not in existing_rpaths:
    run(["install_name_tool", "-add_rpath", "@executable_path/../Frameworks", str(exe_path)])

# BFS over all bundled dylibs
while queue:
    dest_path, orig_path = queue.popleft()
    run(["install_name_tool", "-id", f"@rpath/{dest_path.name}", str(dest_path)])
    for dep in otool_deps(dest_path):
        if dep.endswith(f"/{dest_path.name}") or dep == f"@rpath/{dest_path.name}":
            continue
        if not is_external_dep(dep):
            continue
        real = resolve_dep(dep, orig_path)
        if real is None:
            print(f"Warning: could not resolve {dep} referenced by {orig_path}", file=sys.stderr)
            continue
        dep_name = ensure_bundled(real)
        run(["install_name_tool", "-change", dep, f"@loader_path/{dep_name}", str(dest_path)])
    for rp in otool_rpaths(dest_path):
        if rp.startswith("/opt/homebrew"):
            run(["install_name_tool", "-delete_rpath", rp, str(dest_path)])

# Verify zero /opt/homebrew references remain anywhere in DASH.app
bad = []
for f in [exe_path] + sorted(fw_dir.glob("*.dylib")):
    for dep in otool_deps(f):
        if "/opt/homebrew" in dep:
            bad.append((f.name, dep))

if bad:
    print("ERROR: remaining /opt/homebrew references:", bad, file=sys.stderr)
    sys.exit(1)

print(f"Bundled {len(bundled_by_real)} dynamic libraries cleanly with zero /opt/homebrew references.")
PY

echo "Code-signing standalone DASH.app..."
# Sign every bundled dylib first, then the outer app bundle
for dylib in "$APP_DIR/Contents/Frameworks/"*.dylib; do
  codesign --force --sign - "$dylib"
done
codesign --force --deep --sign - "$APP_DIR"
codesign --verify --deep --strict "$APP_DIR"

echo "Creating macOS DMG installer at $DMG_PATH..."
STAGE_DIR="$DIST_DIR/dmg-stage"
rm -rf "$STAGE_DIR" "$DMG_PATH"
mkdir -p "$STAGE_DIR"
cp -R "$APP_DIR" "$STAGE_DIR/DASH.app"
ln -s /Applications "$STAGE_DIR/Applications"

hdiutil create \
  -volname "DASH" \
  -srcfolder "$STAGE_DIR" \
  -ov \
  -format UDZO \
  "$DMG_PATH"

rm -rf "$STAGE_DIR"
ls -lh "$DMG_PATH"
echo "Shareable DMG ready at: $DMG_PATH"
