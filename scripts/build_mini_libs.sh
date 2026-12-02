#!/usr/bin/env bash
# Builds assets/mini-libs/mini-libs.tar.gz and soft-coded mini-libs-manifest.json
# combining:
#   1) Debian bookworm arm64 glibc runtime (libc6, libgcc-s1, libstdc++6):
#      ld-linux-aarch64.so.1, libc.so.6, libm.so.6, libdl.so.2, libpthread.so.0,
#      librt.so.1, libresolv.so.2, libgcc_s.so.1, libstdc++.so.6, etc.
#   2) Termux $PREFIX/lib audio & core shared libraries:
#      libpulse.so.0, libasound.so.2 and all transitive non-bionic dependencies.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
PREFIX_DIR="${PREFIX:-/data/data/com.termux/files/usr}"
PREFIX_LIB="${PREFIX_DIR}/lib"
OUT_DIR="${1:-${REPO_ROOT}/client/android/app/src/main/assets/mini-libs}"
ARCHIVE_PATH="${OUT_DIR}/mini-libs.tar.gz"
MANIFEST_PATH="${OUT_DIR}/mini-libs-manifest.json"
DEBIAN_MIRROR="${DEBIAN_MIRROR:-https://deb.debian.org/debian}"
RELEASE_URL="${MINI_LIBS_RELEASE_URL:-https://github.com/hazure/AICP/releases/download/wine-arm64-hangover-11.16/mini-libs.tar.gz}"

mkdir -p "${OUT_DIR}"

python3 - "${PREFIX_LIB}" "${ARCHIVE_PATH}" "${MANIFEST_PATH}" "${DEBIAN_MIRROR}" "${RELEASE_URL}" <<'PY'
import collections
import gzip
import hashlib
import io
import json
import lzma
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.request

prefix_lib, archive_path, manifest_path, debian_mirror, release_url = sys.argv[1:6]

DEBIAN_PACKAGES = ("libc6", "libgcc-s1", "libstdc++6")

# Libraries to extract from Debian bookworm arm64 packages into lib/
GLIBC_KEEP_PREFIXES = (
    "ld-linux-aarch64.so",
    "libc.so",
    "libm.so",
    "libdl.so",
    "libpthread.so",
    "librt.so",
    "libresolv.so",
    "libutil.so",
    "libnss_",
    "libgcc_s.so",
    "libstdc++.so",
)

ANDROID_SYSTEM_LIBS = {
    "libc.so",
    "libm.so",
    "libdl.so",
    "liblog.so",
    "libandroid.so",
    "libOpenSLES.so",
    "libGLESv2.so",
    "libEGL.so",
    "libvulkan.so",
}

AUDIO_SEEDS = [
    ("libpulse.so.0", "libpulse.so.0", "audio"),
    ("libasound.so", "libasound.so.2", "audio"),
]

CORE_SEEDS = [
    ("libz.so.1", "libz.so.1", "core"),
    ("libfreetype.so", "libfreetype.so", "core"),
]

def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()

def read_needed(elf_path: str) -> list[str]:
    try:
        out = subprocess.check_output(
            ["readelf", "-d", elf_path],
            text=True,
            stderr=subprocess.DEVNULL,
        )
    except Exception:
        return []
    deps = []
    for line in out.splitlines():
        if "(NEEDED)" in line and "[" in line:
            deps.append(line.split("[", 1)[1].split("]", 1)[0])
    return deps

def find_termux_lib(name: str) -> str | None:
    for sub in ("", "pulseaudio"):
        candidate = os.path.join(prefix_lib, sub, name)
        if os.path.exists(candidate):
            return candidate
    return None

def http_get_bytes(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "AICL-mini-libs-builder/1.0"})
    with urllib.request.urlopen(req, timeout=60) as resp:
        return resp.read()

def resolve_debian_packages(mirror: str, wanted: tuple[str, ...]) -> dict[str, dict[str, str]]:
    idx_url = f"{mirror.rstrip('/')}/dists/bookworm/main/binary-arm64/Packages.gz"
    print(f"[INFO] Fetching Debian bookworm arm64 index: {idx_url}")
    raw_gz = http_get_bytes(idx_url)
    text = gzip.decompress(raw_gz).decode("utf-8", errors="replace")
    found: dict[str, dict[str, str]] = {}
    cur: dict[str, str] = {}
    for line in text.splitlines():
        if not line.strip():
            pkg = cur.get("Package")
            if pkg in wanted and pkg not in found:
                found[pkg] = dict(cur)
                if len(found) == len(wanted):
                    break
            cur = {}
            continue
        if ":" in line and not line[0].isspace():
            k, v = line.split(":", 1)
            cur[k.strip()] = v.strip()
    if cur:
        pkg = cur.get("Package")
        if pkg in wanted and pkg not in found:
            found[pkg] = dict(cur)
    missing = [p for p in wanted if p not in found]
    if missing:
        raise RuntimeError(f"Failed to locate Debian bookworm arm64 packages: {missing}")
    return found

def extract_deb_data_tar(deb_bytes: bytes, dest_dir: str) -> None:
    """Pure-Python Debian .deb (ar archive) data.tar.* extractor."""
    if not deb_bytes.startswith(b"!<arch>\n"):
        raise RuntimeError("Invalid .deb archive header")
    pos = 8
    data_name = None
    data_payload = None
    while pos + 60 <= len(deb_bytes):
        header = deb_bytes[pos : pos + 60]
        name = header[0:16].decode("ascii", errors="replace").strip().rstrip("/")
        size = int(header[48:58].decode("ascii").strip())
        pos += 60
        payload = deb_bytes[pos : pos + size]
        pos += size + (size % 2)
        if name.startswith("data.tar"):
            data_name = name
            data_payload = payload
            break
    if data_payload is None or data_name is None:
        raise RuntimeError("No data.tar.* member found in .deb")
    if data_name.endswith(".xz"):
        tar_bytes = lzma.decompress(data_payload)
    elif data_name.endswith(".gz"):
        tar_bytes = gzip.decompress(data_payload)
    elif data_name.endswith(".tar"):
        tar_bytes = data_payload
    else:
        raise RuntimeError(f"Unsupported .deb data member compression: {data_name}")

    with tarfile.open(fileobj=io.BytesIO(tar_bytes), mode="r:*") as tf:
        for m in tf.getmembers():
            rel = m.name.lstrip("./")
            if not rel or ".." in rel.split("/"):
                continue
            target = os.path.join(dest_dir, rel)
            if m.isdir():
                os.makedirs(target, exist_ok=True)
            elif m.isfile():
                os.makedirs(os.path.dirname(target), exist_ok=True)
                with tf.extractfile(m) as src_f, open(target, "wb") as dst_f:
                    shutil.copyfileobj(src_f, dst_f)
                os.chmod(target, 0o755)
            elif m.issym():
                os.makedirs(os.path.dirname(target), exist_ok=True)
                if os.path.lexists(target):
                    os.unlink(target)
                os.symlink(m.linkname, target)

stage_dir = tempfile.mkdtemp(prefix="aicl-mini-libs-")
deb_extract_dir = tempfile.mkdtemp(prefix="aicl-deb-glibc-")
try:
    lib_dir = os.path.join(stage_dir, "lib")
    pulse_dir = os.path.join(lib_dir, "pulseaudio")
    os.makedirs(pulse_dir, exist_ok=True)

    bundled_records = []
    visited = set()

    # 1. Fetch and extract Debian bookworm arm64 libc6, libgcc-s1, libstdc++6
    pkg_meta = resolve_debian_packages(debian_mirror, DEBIAN_PACKAGES)
    debian_sources = []
    for pkg_name in DEBIAN_PACKAGES:
        info = pkg_meta[pkg_name]
        deb_url = f"{debian_mirror.rstrip('/')}/{info['Filename']}"
        expected_sha = info.get("SHA256", "").strip().lower()
        print(f"[INFO] Downloading {pkg_name} ({info.get('Version', '?')}): {deb_url}")
        deb_bytes = http_get_bytes(deb_url)
        actual_sha = hashlib.sha256(deb_bytes).hexdigest().lower()
        if expected_sha and actual_sha != expected_sha:
            raise RuntimeError(f"SHA256 mismatch for {pkg_name}: expected {expected_sha}, got {actual_sha}")
        extract_deb_data_tar(deb_bytes, deb_extract_dir)
        debian_sources.append({
            "package": pkg_name,
            "version": info.get("Version", ""),
            "sha256": actual_sha,
        })

    # Collect matching glibc/gcc/stdc++ shared libraries from Debian arm64 multiarch dirs.
    deb_lib_dirs = [
        os.path.join(deb_extract_dir, "lib", "aarch64-linux-gnu"),
        os.path.join(deb_extract_dir, "usr", "lib", "aarch64-linux-gnu"),
        os.path.join(deb_extract_dir, "lib"),
    ]
    # First resolve all real files & SONAME aliases we care about
    soname_to_real: dict[str, str] = {}
    for d in deb_lib_dirs:
        if not os.path.isdir(d):
            continue
        for entry in sorted(os.listdir(d)):
            if not any(entry.startswith(p) for p in GLIBC_KEEP_PREFIXES):
                continue
            if entry.endswith(".a") or entry.endswith(".o") or entry.endswith(".py"):
                continue
            full = os.path.join(d, entry)
            # Follow symlinks manually inside deb_extract_dir so absolute symlinks stay rooted
            cur = full
            hops = 0
            while os.path.islink(cur) and hops < 10:
                link_target = os.readlink(cur)
                if os.path.isabs(link_target):
                    cur = os.path.join(deb_extract_dir, link_target.lstrip("/"))
                else:
                    cur = os.path.normpath(os.path.join(os.path.dirname(cur), link_target))
                hops += 1
            if os.path.isfile(cur):
                soname_to_real.setdefault(entry, cur)

    # Copy canonical SONAMEs (e.g. ld-linux-aarch64.so.1, libc.so.6, libm.so.6, libgcc_s.so.1, libstdc++.so.6)
    canonical_glibc_sonames = [
        "ld-linux-aarch64.so.1",
        "libc.so.6",
        "libm.so.6",
        "libdl.so.2",
        "libpthread.so.0",
        "librt.so.1",
        "libresolv.so.2",
        "libutil.so.1",
        "libnss_files.so.2",
        "libnss_dns.so.2",
        "libgcc_s.so.1",
        "libstdc++.so.6",
    ]
    for soname in canonical_glibc_sonames:
        real_src = soname_to_real.get(soname)
        if not real_src:
            continue
        dst_rel = os.path.join("lib", soname)
        dst_abs = os.path.join(stage_dir, dst_rel)
        shutil.copy2(real_src, dst_abs)
        os.chmod(dst_abs, 0o755)
        visited.add(soname)
        category = "linker" if soname == "ld-linux-aarch64.so.1" else "glibc"
        bundled_records.append({
            "soname": soname,
            "relativePath": dst_rel.replace(os.sep, "/"),
            "category": category,
            "sizeBytes": os.path.getsize(dst_abs),
            "sha256": sha256_file(dst_abs),
            "needed": read_needed(dst_abs),
        })

    # Verify mandatory glibc linker & core libraries are present.
    for mandatory in ("ld-linux-aarch64.so.1", "libc.so.6", "libm.so.6", "libgcc_s.so.1", "libstdc++.so.6"):
        if mandatory not in visited:
            raise RuntimeError(f"Mandatory Debian bookworm arm64 library missing: {mandatory}")

    # 2. Bundle Termux audio & core shared libraries + transitive dependencies
    queue = collections.deque(AUDIO_SEEDS + CORE_SEEDS)
    missing = []
    while queue:
        lookup_name, target_name, category = queue.popleft()
        if target_name in visited or lookup_name in ANDROID_SYSTEM_LIBS or target_name in ANDROID_SYSTEM_LIBS:
            continue
        src = find_termux_lib(lookup_name)
        if not src:
            missing.append(lookup_name)
            continue
        real_src = os.path.realpath(src)
        visited.add(target_name)

        dst_rel = os.path.join("lib", target_name)
        dst_abs = os.path.join(stage_dir, dst_rel)
        shutil.copy2(real_src, dst_abs)
        os.chmod(dst_abs, 0o755)

        needed = read_needed(real_src)
        bundled_records.append({
            "soname": target_name,
            "relativePath": dst_rel.replace(os.sep, "/"),
            "category": category,
            "sizeBytes": os.path.getsize(dst_abs),
            "sha256": sha256_file(dst_abs),
            "needed": [d for d in needed if d not in ANDROID_SYSTEM_LIBS],
        })

        if target_name == "libpulse.so.0":
            alias = os.path.join(lib_dir, "libpulse.so")
            if not os.path.exists(alias):
                os.symlink("libpulse.so.0", alias)
        elif target_name == "libasound.so.2":
            alias = os.path.join(lib_dir, "libasound.so")
            if not os.path.exists(alias):
                os.symlink("libasound.so.2", alias)
        elif target_name == "libz.so.1":
            alias = os.path.join(lib_dir, "libz.so")
            if not os.path.exists(alias):
                os.symlink("libz.so.1", alias)
        elif target_name.startswith("libpulsecommon-") and target_name.endswith(".so"):
            pulse_alias = os.path.join(pulse_dir, target_name)
            if not os.path.exists(pulse_alias):
                os.symlink(f"../{target_name}", pulse_alias)

        for dep in needed:
            if dep in ANDROID_SYSTEM_LIBS or dep in visited:
                continue
            queue.append((dep, dep, category))

    if missing:
        raise RuntimeError(f"Missing required Termux shared libraries: {missing}")

    # Create deterministic mini-libs.tar.gz atomically.
    tmp_archive = archive_path + ".tmp"
    with tarfile.open(tmp_archive, "w:gz") as tar:
        for root, dirs, files in os.walk(stage_dir):
            dirs.sort()
            files.sort()
            for name in dirs + files:
                full = os.path.join(root, name)
                rel = os.path.relpath(full, stage_dir).replace(os.sep, "/")
                tar.add(full, arcname=rel, recursive=False)
    os.replace(tmp_archive, archive_path)

    archive_sha256 = sha256_file(archive_path)
    archive_size = os.path.getsize(archive_path)

    guest_bind_mappings = [
        {"relativeSource": "lib/ld-linux-aarch64.so.1", "guestTarget": "/lib/ld-linux-aarch64.so.1", "category": "linker"},
        {"relativeSource": "lib/ld-linux-aarch64.so.1", "guestTarget": "/usr/lib/ld-linux-aarch64.so.1", "category": "linker"},
        {"relativeSource": "lib/libc.so.6", "guestTarget": "/lib/libc.so.6", "category": "glibc"},
        {"relativeSource": "lib/libc.so.6", "guestTarget": "/usr/lib/libc.so.6", "category": "glibc"},
        {"relativeSource": "lib/libm.so.6", "guestTarget": "/lib/libm.so.6", "category": "glibc"},
        {"relativeSource": "lib/libm.so.6", "guestTarget": "/usr/lib/libm.so.6", "category": "glibc"},
        {"relativeSource": "lib/libdl.so.2", "guestTarget": "/lib/libdl.so.2", "category": "glibc"},
        {"relativeSource": "lib/libdl.so.2", "guestTarget": "/usr/lib/libdl.so.2", "category": "glibc"},
        {"relativeSource": "lib/libpthread.so.0", "guestTarget": "/lib/libpthread.so.0", "category": "glibc"},
        {"relativeSource": "lib/libpthread.so.0", "guestTarget": "/usr/lib/libpthread.so.0", "category": "glibc"},
        {"relativeSource": "lib/librt.so.1", "guestTarget": "/lib/librt.so.1", "category": "glibc"},
        {"relativeSource": "lib/librt.so.1", "guestTarget": "/usr/lib/librt.so.1", "category": "glibc"},
        {"relativeSource": "lib/libresolv.so.2", "guestTarget": "/lib/libresolv.so.2", "category": "glibc"},
        {"relativeSource": "lib/libresolv.so.2", "guestTarget": "/usr/lib/libresolv.so.2", "category": "glibc"},
        {"relativeSource": "lib/libgcc_s.so.1", "guestTarget": "/lib/libgcc_s.so.1", "category": "glibc"},
        {"relativeSource": "lib/libgcc_s.so.1", "guestTarget": "/usr/lib/libgcc_s.so.1", "category": "glibc"},
        {"relativeSource": "lib/libstdc++.so.6", "guestTarget": "/lib/libstdc++.so.6", "category": "glibc"},
        {"relativeSource": "lib/libstdc++.so.6", "guestTarget": "/usr/lib/libstdc++.so.6", "category": "glibc"},
        {"relativeSource": "lib", "guestTarget": "/usr/lib/mini-libs", "category": "core"},
        {"relativeSource": "lib/libpulse.so.0", "guestTarget": "/usr/lib/libpulse.so.0", "category": "audio"},
        {"relativeSource": "lib/libasound.so.2", "guestTarget": "/usr/lib/libasound.so.2", "category": "audio"},
        {"relativeSource": "lib/pulseaudio", "guestTarget": "/usr/lib/pulseaudio", "category": "audio"},
    ]

    manifest = {
        "schemaVersion": 1,
        "archiveAssetPath": "mini-libs/mini-libs.tar.gz",
        "downloadUrl": release_url,
        "mirrors": [
            f"https://ghfast.top/{release_url}",
            f"https://gh-proxy.com/{release_url}",
        ],
        "archiveSha256": archive_sha256,
        "archiveSizeBytes": archive_size,
        "guestMiniLibsDir": "/usr/lib/mini-libs",
        "debianSources": debian_sources,
        "guestLibBindMappings": guest_bind_mappings,
        "libraries": sorted(bundled_records, key=lambda r: (r["category"], r["soname"])),
    }

    tmp_manifest = manifest_path + ".tmp"
    with open(tmp_manifest, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2, ensure_ascii=False)
        f.write("\n")
    os.replace(tmp_manifest, manifest_path)

    print(f"[OK] Built {archive_path} ({archive_size / 1024 / 1024:.2f} MB, bytes={archive_size}, sha256={archive_sha256})")
    print(f"[OK] Wrote {manifest_path} ({len(bundled_records)} libraries)")
finally:
    shutil.rmtree(stage_dir, ignore_errors=True)
    shutil.rmtree(deb_extract_dir, ignore_errors=True)
PY
