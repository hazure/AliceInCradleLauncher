#!/usr/bin/env bash
# Builds pure Debian ARM64 glibc assets/mini-libs/mini-libs.tar.gz and soft-coded
# mini-libs-manifest.json (zero Termux Bionic binaries, zero openbox):
#   1) Debian ARM64 glibc + X11 + Vulkan loader + Xvfb packages:
#      libc6, libgcc-s1, libstdc++6, libfreetype6, libvulkan1, libx11-6, libxext6,
#      libxrender1, libxrandr2, libxfixes3, libxcb-dri3-0, libxcb-present0,
#      libxshmfence1, libdrm2, xvfb
#   2) Soft-coded Glibc KGSL Turnip Vulkan ICD (libvulkan_freedreno.so) + standard
#      share/vulkan/icd.d/freedreno_icd.aarch64.json
#   3) Automatic recursive readelf -d transitive shared library closure & audit.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
OUT_DIR="${1:-${REPO_ROOT}/client/android/app/src/main/assets/mini-libs}"
ARCHIVE_PATH="${OUT_DIR}/mini-libs.tar.gz"
MANIFEST_PATH="${OUT_DIR}/mini-libs-manifest.json"
DEBIAN_MIRROR="${DEBIAN_MIRROR:-https://deb.debian.org/debian}"
DEBIAN_SUITE="${DEBIAN_SUITE:-trixie}"
RELEASE_URL="${MINI_LIBS_RELEASE_URL:-https://github.com/hazure/AICP/releases/download/wine-arm64-hangover-11.16/mini-libs.tar.gz}"
TURNIP_VERSION="${TURNIP_VERSION:-turnip-27.0.0-devel-20261129-debian-trixie-arm64}"
TURNIP_URL="${TURNIP_URL:-https://github.com/lfdevs/mesa-for-android-container/releases/download/turnip-27.0.0-devel-20261129/turnip_27.0.0-devel-20261129_debian_trixie_arm64.tar.gz}"

mkdir -p "${OUT_DIR}"

python3 - "${ARCHIVE_PATH}" "${MANIFEST_PATH}" "${DEBIAN_MIRROR}" "${DEBIAN_SUITE}" "${RELEASE_URL}" "${TURNIP_VERSION}" "${TURNIP_URL}" <<'PY'
import collections
import gzip
import hashlib
import io
import json
import lzma
import os
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.request

archive_path, manifest_path, debian_mirror, debian_suite, release_url, turnip_version, turnip_url = sys.argv[1:8]

SEED_PACKAGES = [
    "libc6",
    "libgcc-s1",
    "libstdc++6",
    "libfreetype6",
    "libvulkan1",
    "libx11-6",
    "libxext6",
    "libxrender1",
    "libxrandr2",
    "libxfixes3",
    "libxcb-dri3-0",
    "libxcb-present0",
    "libxshmfence1",
    "libdrm2",
    "xvfb",
    "xkb-data",
    "x11-xkb-utils",
    "dash",
    "libgnutls30",
    "libfontconfig1",
    "libegl1",
    "mesa-vulkan-drivers",
    "libllvm19",
    "libxcb-sync1",
    # Direct Turnip KGSL runtime deps (resolved cleanly alongside readelf closure)
    "libwayland-client0",
    "libx11-xcb1",
    "libxcb-xfixes0",
    "libxcb-randr0",
    "libxcb-shm0",
    "libexpat1",
    "libzstd1",
]

# Debian SONAME -> package overrides for cases where package name differs slightly from SONAME.
SONAME_PKG_HINTS = {
    "libz.so.1": "zlib1g",
    "libbz2.so.1.0": "libbz2-1.0",
    "libpng16.so.16": "libpng16-16t64",
    "libbrotlidec.so.1": "libbrotli1",
    "libbrotlicommon.so.1": "libbrotli1",
    "libXau.so.6": "libxau6",
    "libXdmcp.so.6": "libxdmcp6",
    "libxcb.so.1": "libxcb1",
    "libxcb-dri3.so.0": "libxcb-dri3-0",
    "libxcb-present.so.0": "libxcb-present0",
    "libxcb-xfixes.so.0": "libxcb-xfixes0",
    "libxcb-randr.so.0": "libxcb-randr0",
    "libxcb-shm.so.0": "libxcb-shm0",
    "libX11.so.6": "libx11-6",
    "libX11-xcb.so.1": "libx11-xcb1",
    "libXext.so.6": "libxext6",
    "libXrender.so.1": "libxrender1",
    "libXrandr.so.2": "libxrandr2",
    "libXfixes.so.3": "libxfixes3",
    "libXfont2.so.2": "libxfont2",
    "libfontenc.so.1": "libfontenc1",
    "libpixman-1.so.0": "libpixman-1-0",
    "libbsd.so.0": "libbsd0",
    "libmd.so.0": "libmd0",
    "libgcrypt.so.20": "libgcrypt20",
    "libgpg-error.so.0": "libgpg-error0",
    "libnettle.so.8": "libnettle8t64",
    "libsha1.so.0": "libsha1-0",
    "libcrypto.so.3": "libssl3t64",
    "libunwind.so.8": "libunwind8",
    "libffi.so.8": "libffi8",
    "libGL.so.1": "libgl1",
    "libGLX.so.0": "libglx0",
    "libGLdispatch.so.0": "libglvnd0",
    "libglapi.so.0": "libglapi-mesa",
    "libaudit.so.1": "libaudit1",
    "libcap-ng.so.0": "libcap-ng0",
    "libdbus-1.so.3": "libdbus-1-3",
    "libsystemd.so.0": "libsystemd0",
    "liblzma.so.5": "liblzma5",
    "liblz4.so.1": "liblz4-1",
    "libcap.so.2": "libcap2",
    "libtirpc.so.3": "libtirpc3t64",
    "libgssapi_krb5.so.2": "libgssapi-krb5-2",
    "libkrb5.so.3": "libkrb5-3",
    "libk5crypto.so.3": "libk5crypto3",
    "libkrb5support.so.0": "libkrb5support0",
    "libcom_err.so.2": "libcom-err2",
    "libkeyutils.so.1": "libkeyutils1",
    "libselinux.so.1": "libselinux1",
    "libpcre2-8.so.0": "libpcre2-8-0",
    "libxcvt.so.0": "libxcvt0",
    "libgnutls.so.30": "libgnutls30t64",
    "libhogweed.so.6": "libhogweed6t64",
    "libgmp.so.10": "libgmp10",
    "libp11-kit.so.0": "libp11-kit0",
    "libidn2.so.0": "libidn2-0",
    "libunistring.so.5": "libunistring5",
    "libtasn1.so.6": "libtasn1-6",
    "libxkbfile.so.1": "libxkbfile1",
    "libfontconfig.so.1": "libfontconfig1",
    "libEGL.so.1": "libegl1",
    "libvulkan_lvp.so": "mesa-vulkan-drivers",
    "libxcb-sync.so.1": "libxcb-sync1",
    "libLLVM.so.19.1": "libllvm19",
    "libedit.so.2": "libedit2",
    "libtinfo.so.6": "libtinfo6",
    "libxml2.so.2": "libxml2",
    "libz3.so.4": "libz3-4",
    "libicuuc.so.76": "libicu76",
    "libicudata.so.76": "libicu76",
}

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

def http_get_bytes(url: str) -> bytes:
    last_err = None
    for attempt in range(4):
        try:
            return subprocess.check_output(
                ["curl", "-fsSL", "--retry", "3", "--retry-delay", "1", "--connect-timeout", "20", url],
                stderr=subprocess.PIPE,
            )
        except Exception as e:
            last_err = e
    raise RuntimeError(f"Failed downloading {url}: {last_err}")

def load_debian_index(mirror: str, suite: str) -> dict[str, dict[str, str]]:
    idx_url = f"{mirror.rstrip('/')}/dists/{suite}/main/binary-arm64/Packages.gz"
    print(f"[INFO] Fetching Debian {suite} arm64 index: {idx_url}")
    raw_gz = http_get_bytes(idx_url)
    text = gzip.decompress(raw_gz).decode("utf-8", errors="replace")
    packages: dict[str, dict[str, str]] = {}
    cur: dict[str, str] = {}
    for line in text.splitlines():
        if not line.strip():
            pkg = cur.get("Package")
            if pkg:
                packages[pkg] = dict(cur)
            cur = {}
            continue
        if ":" in line and not line[0].isspace():
            k, v = line.split(":", 1)
            cur[k.strip()] = v.strip()
    if cur and cur.get("Package"):
        packages[cur["Package"]] = dict(cur)
    print(f"[INFO] Loaded {len(packages)} packages from Debian {suite} arm64")
    return packages

def extract_deb_data_tar(deb_bytes: bytes, dest_dir: str) -> None:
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
        raise RuntimeError(f"Unsupported .deb data compression: {data_name}")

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

def resolve_symlink_rooted(path: str, root_dir: str) -> str | None:
    cur = path
    hops = 0
    while os.path.islink(cur) and hops < 12:
        link_target = os.readlink(cur)
        if os.path.isabs(link_target):
            cur = os.path.join(root_dir, link_target.lstrip("/"))
        else:
            cur = os.path.normpath(os.path.join(os.path.dirname(cur), link_target))
        hops += 1
    return cur if os.path.isfile(cur) else None

def guess_pkg_for_soname(soname: str, index: dict[str, dict[str, str]]) -> str | None:
    if soname in SONAME_PKG_HINTS:
        cand = SONAME_PKG_HINTS[soname]
        if cand in index:
            return cand
        if cand.endswith("t64") and cand[:-3] in index:
            return cand[:-3]
        if f"{cand}t64" in index:
            return f"{cand}t64"
    # Heuristic: libfoo.so.1 -> libfoo1 / libfoo-1 / libfoo1t64
    m = re.match(r"^([A-Za-z0-9_+-]+)\.so\.([0-9]+)$", soname)
    if m:
        base = m.group(1).lower().replace("_", "-")
        ver = m.group(2)
        for cand in (f"{base}{ver}", f"{base}{ver}t64", f"{base}-{ver}", f"{base}-{ver}t64", base):
            if cand in index:
                return cand
    return None

def collect_sonames_from_dir(root_dir: str) -> dict[str, str]:
    found: dict[str, str] = {}
    search_dirs = [
        os.path.join(root_dir, "lib", "aarch64-linux-gnu"),
        os.path.join(root_dir, "usr", "lib", "aarch64-linux-gnu"),
        os.path.join(root_dir, "lib"),
        os.path.join(root_dir, "usr", "lib"),
    ]
    for d in search_dirs:
        if not os.path.isdir(d):
            continue
        for entry in sorted(os.listdir(d)):
            if ".so" not in entry or entry.endswith((".a", ".o", ".py", ".la")):
                continue
            full = os.path.join(d, entry)
            real = resolve_symlink_rooted(full, root_dir)
            if real:
                found.setdefault(entry, real)
    return found

stage_dir = tempfile.mkdtemp(prefix="aicl-mini-libs-")
deb_extract_dir = tempfile.mkdtemp(prefix="aicl-deb-stage-")
turnip_dir = tempfile.mkdtemp(prefix="aicl-turnip-")
try:
    bin_dir = os.path.join(stage_dir, "bin")
    lib_dir = os.path.join(stage_dir, "lib")
    icd_dir = os.path.join(stage_dir, "share", "vulkan", "icd.d")
    os.makedirs(bin_dir, exist_ok=True)
    os.makedirs(lib_dir, exist_ok=True)
    os.makedirs(icd_dir, exist_ok=True)

    pkg_index = load_debian_index(debian_mirror, debian_suite)
    downloaded_pkgs: set[str] = set()
    debian_sources = []

    def fetch_and_extract_pkg(pkg_name: str) -> None:
        if pkg_name in downloaded_pkgs:
            return
        if pkg_name not in pkg_index:
            # Handle t64 transition fallback automatically
            if f"{pkg_name}t64" in pkg_index:
                pkg_name = f"{pkg_name}t64"
            elif pkg_name.endswith("t64") and pkg_name[:-3] in pkg_index:
                pkg_name = pkg_name[:-3]
            else:
                raise RuntimeError(f"Debian {debian_suite} arm64 package not found: {pkg_name}")
        if pkg_name in downloaded_pkgs:
            return
        info = pkg_index[pkg_name]
        deb_url = f"{debian_mirror.rstrip('/')}/{info['Filename']}"
        expected_sha = info.get("SHA256", "").strip().lower()
        print(f"[INFO] Downloading {pkg_name} ({info.get('Version', '?')})")
        deb_bytes = http_get_bytes(deb_url)
        actual_sha = hashlib.sha256(deb_bytes).hexdigest().lower()
        if expected_sha and actual_sha != expected_sha:
            raise RuntimeError(f"SHA256 mismatch for {pkg_name}: {actual_sha} != {expected_sha}")
        extract_deb_data_tar(deb_bytes, deb_extract_dir)
        downloaded_pkgs.add(pkg_name)
        debian_sources.append({
            "package": pkg_name,
            "version": info.get("Version", ""),
            "sha256": actual_sha,
        })

    # 1. Fetch all seed Debian ARM64 packages
    for seed in SEED_PACKAGES:
        fetch_and_extract_pkg(seed)

    # 2. Extract Xvfb, xkbcomp, /bin/sh (dash), and /usr/share/X11/xkb from Debian packages
    xvfb_candidates = [
        os.path.join(deb_extract_dir, "usr", "bin", "Xvfb"),
        os.path.join(deb_extract_dir, "bin", "Xvfb"),
    ]
    xvfb_src = next((p for p in xvfb_candidates if os.path.isfile(p)), None)
    if not xvfb_src:
        raise RuntimeError("Xvfb binary not found in extracted Debian xvfb package")
    xvfb_dst = os.path.join(bin_dir, "Xvfb")
    shutil.copy2(xvfb_src, xvfb_dst)
    os.chmod(xvfb_dst, 0o755)

    xkbcomp_candidates = [
        os.path.join(deb_extract_dir, "usr", "bin", "xkbcomp"),
        os.path.join(deb_extract_dir, "bin", "xkbcomp"),
    ]
    xkbcomp_src = next((p for p in xkbcomp_candidates if os.path.isfile(p)), None)
    if not xkbcomp_src:
        raise RuntimeError("xkbcomp binary not found in extracted Debian x11-xkb-utils package")
    xkbcomp_dst = os.path.join(bin_dir, "xkbcomp")
    shutil.copy2(xkbcomp_src, xkbcomp_dst)
    os.chmod(xkbcomp_dst, 0o755)

    dash_candidates = [
        os.path.join(deb_extract_dir, "usr", "bin", "dash"),
        os.path.join(deb_extract_dir, "bin", "dash"),
    ]
    dash_src = next((p for p in dash_candidates if os.path.isfile(p)), None)
    if not dash_src:
        raise RuntimeError("dash binary not found in extracted Debian dash package")
    sh_dst = os.path.join(bin_dir, "sh")
    shutil.copy2(dash_src, sh_dst)
    os.chmod(sh_dst, 0o755)

    xkb_data_src = os.path.join(deb_extract_dir, "usr", "share", "X11", "xkb")
    if not os.path.isdir(xkb_data_src):
        raise RuntimeError("/usr/share/X11/xkb directory not found in extracted Debian xkb-data package")
    xkb_data_dst = os.path.join(stage_dir, "share", "X11", "xkb")
    shutil.copytree(xkb_data_src, xkb_data_dst, symlinks=True)

    # 3. Fetch soft-coded Glibc KGSL Turnip driver (libvulkan_freedreno.so)
    print(f"[INFO] Downloading Glibc KGSL Turnip ({turnip_version}): {turnip_url}")
    turnip_bytes = http_get_bytes(turnip_url)
    turnip_sha256 = hashlib.sha256(turnip_bytes).hexdigest()
    with tarfile.open(fileobj=io.BytesIO(turnip_bytes), mode="r:*") as tf:
        for m in tf.getmembers():
            rel = m.name.lstrip("./")
            if not rel or ".." in rel.split("/"):
                continue
            if os.path.basename(rel) == "libvulkan_freedreno.so" and m.isfile():
                dst = os.path.join(turnip_dir, "libvulkan_freedreno.so")
                with tf.extractfile(m) as src_f, open(dst, "wb") as dst_f:
                    shutil.copyfileobj(src_f, dst_f)
                os.chmod(dst, 0o755)
                break
    turnip_so_src = os.path.join(turnip_dir, "libvulkan_freedreno.so")
    if not os.path.isfile(turnip_so_src):
        raise RuntimeError("libvulkan_freedreno.so not found in Turnip tarball")
    turnip_so_dst = os.path.join(lib_dir, "libvulkan_freedreno.so")
    shutil.copy2(turnip_so_src, turnip_so_dst)
    os.chmod(turnip_so_dst, 0o755)

    # Generate standard Vulkan ICD JSONs:
    #   1) Turnip KGSL (Qualcomm Adreno) -> /usr/lib/mini-libs/libvulkan_freedreno.so
    #   2) Mesa Lavapipe (universal CPU/Mali fallback) -> /usr/lib/mini-libs/libvulkan_lvp.so
    icd_json_path = os.path.join(icd_dir, "freedreno_icd.aarch64.json")
    with open(icd_json_path, "w", encoding="utf-8") as f:
        json.dump(
            {
                "file_format_version": "1.0.0",
                "ICD": {
                    "library_path": "/usr/lib/mini-libs/libvulkan_freedreno.so",
                    "api_version": "1.3.255",
                },
            },
            f,
            indent=4,
        )
        f.write("\n")

    lvp_icd_json_path = os.path.join(icd_dir, "lvp_icd.aarch64.json")
    with open(lvp_icd_json_path, "w", encoding="utf-8") as f:
        json.dump(
            {
                "file_format_version": "1.0.0",
                "ICD": {
                    "library_path": "/usr/lib/mini-libs/libvulkan_lvp.so",
                    "api_version": "1.3.255",
                },
            },
            f,
            indent=4,
        )
        f.write("\n")

    # 4. Seed initial SONAMEs required by Wine + X11 + Vulkan + Xvfb + Turnip, then run readelf -d closure
    seed_sonames = [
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
        "libfreetype.so.6",
        "libvulkan.so.1",
        "libX11.so.6",
        "libX11-xcb.so.1",
        "libXext.so.6",
        "libXrender.so.1",
        "libXrandr.so.2",
        "libXfixes.so.3",
        "libxcb-dri3.so.0",
        "libxcb-present.so.0",
        "libxshmfence.so.1",
        "libdrm.so.2",
        "libgnutls.so.30",
        "libfontconfig.so.1",
        "libEGL.so.1",
        "libvulkan_lvp.so",
    ]

    queue = collections.deque(seed_sonames)
    for dep in read_needed(xvfb_dst) + read_needed(xkbcomp_dst) + read_needed(sh_dst) + read_needed(turnip_so_dst):
        queue.append(dep)

    bundled_sonames: set[str] = {"libvulkan_freedreno.so"}
    bundled_records = [
        {
            "soname": "libvulkan_freedreno.so",
            "relativePath": "lib/libvulkan_freedreno.so",
            "category": "turnip",
            "sizeBytes": os.path.getsize(turnip_so_dst),
            "sha256": sha256_file(turnip_so_dst),
            "needed": read_needed(turnip_so_dst),
        }
    ]

    extracted_map = collect_sonames_from_dir(deb_extract_dir)
    unresolved = []

    while queue:
        soname = queue.popleft()
        if soname in bundled_sonames:
            continue
        real_src = extracted_map.get(soname)
        if not real_src:
            pkg_guess = guess_pkg_for_soname(soname, pkg_index)
            if pkg_guess:
                fetch_and_extract_pkg(pkg_guess)
                extracted_map = collect_sonames_from_dir(deb_extract_dir)
                real_src = extracted_map.get(soname)
        if not real_src:
            unresolved.append(soname)
            continue

        dst_rel = f"lib/{soname}"
        dst_abs = os.path.join(stage_dir, dst_rel)
        shutil.copy2(real_src, dst_abs)
        os.chmod(dst_abs, 0o755)
        bundled_sonames.add(soname)

        needed = read_needed(dst_abs)
        category = (
            "linker"
            if soname == "ld-linux-aarch64.so.1"
            else "glibc"
            if soname in ("libc.so.6", "libm.so.6", "libdl.so.2", "libpthread.so.0", "librt.so.1", "libresolv.so.2", "libutil.so.1", "libnss_files.so.2", "libnss_dns.so.2", "libgcc_s.so.1", "libstdc++.so.6")
            else "graphics"
        )
        bundled_records.append({
            "soname": soname,
            "relativePath": dst_rel,
            "category": category,
            "sizeBytes": os.path.getsize(dst_abs),
            "sha256": sha256_file(dst_abs),
            "needed": needed,
        })
        for dep in needed:
            if dep not in bundled_sonames:
                queue.append(dep)

    if unresolved:
        raise RuntimeError(f"Unresolved transitive shared library dependencies: {sorted(set(unresolved))}")

    # 5. Final strict readelf -d audit across bin/Xvfb, bin/xkbcomp, bin/sh and all lib/*.so*
    audit_missing = []
    for elf_path in [xvfb_dst, xkbcomp_dst, sh_dst] + [os.path.join(lib_dir, f) for f in sorted(os.listdir(lib_dir))]:
        if not os.path.isfile(elf_path):
            continue
        for dep in read_needed(elf_path):
            if dep not in bundled_sonames:
                audit_missing.append((os.path.basename(elf_path), dep))
    if audit_missing:
        raise RuntimeError(f"readelf -d audit failed; missing deps: {audit_missing}")

    # Create minimal valid /etc/fonts/fonts.conf so libfontconfig.so.1 initializes cleanly inside proot
    fonts_conf_dir = os.path.join(stage_dir, "etc", "fonts")
    os.makedirs(fonts_conf_dir, exist_ok=True)
    with open(os.path.join(fonts_conf_dir, "fonts.conf"), "w", encoding="utf-8") as f:
        f.write(
            '<?xml version="1.0"?>\n'
            '<!DOCTYPE fontconfig SYSTEM "urn:fontconfig:fonts.dtd">\n'
            "<fontconfig>\n"
            "  <dir>/usr/share/fonts</dir>\n"
            "  <dir>/system/fonts</dir>\n"
            "  <cachedir>/tmp/fontconfig</cachedir>\n"
            "</fontconfig>\n"
        )

    # Create deterministic mini-libs.tar.gz atomically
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
        {"relativeSource": "bin/Xvfb", "guestTarget": "/usr/bin/Xvfb", "category": "x11"},
        {"relativeSource": "bin/xkbcomp", "guestTarget": "/usr/bin/xkbcomp", "category": "x11"},
        {"relativeSource": "bin/sh", "guestTarget": "/bin/sh", "category": "x11"},
        {"relativeSource": "share/X11", "guestTarget": "/usr/share/X11", "category": "x11"},
        {"relativeSource": "etc/fonts/fonts.conf", "guestTarget": "/etc/fonts/fonts.conf", "category": "fonts"},
        {"relativeSource": "share/vulkan/icd.d/freedreno_icd.aarch64.json", "guestTarget": "/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json", "category": "vulkan"},
        {"relativeSource": "share/vulkan/icd.d/lvp_icd.aarch64.json", "guestTarget": "/usr/share/vulkan/icd.d/lvp_icd.aarch64.json", "category": "vulkan"},
    ]

    manifest = {
        "schemaVersion": 3,
        "miniLibsVersion": "r8h28-turnip-lvp-vulkan-trixie",
        "archiveAssetPath": "mini-libs/mini-libs.tar.gz",
        "downloadUrl": release_url,
        "mirrors": [
            f"https://ghfast.top/{release_url}",
            f"https://gh-proxy.com/{release_url}",
        ],
        "archiveSha256": archive_sha256,
        "archiveSizeBytes": archive_size,
        "guestMiniLibsDir": "/usr/lib/mini-libs",
        "guestVkIcdPath": "/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json",
        "guestXvfbBinPath": "/usr/bin/Xvfb",
        "debianSuite": debian_suite,
        "turnipSource": {
            "version": turnip_version,
            "url": turnip_url,
            "sha256": turnip_sha256,
            "icdJsonPath": "share/vulkan/icd.d/freedreno_icd.aarch64.json",
            "libraryPath": "/usr/lib/mini-libs/libvulkan_freedreno.so",
        },
        "debianSources": sorted(debian_sources, key=lambda s: s["package"]),
        "guestLibBindMappings": guest_bind_mappings,
        "libraries": sorted(bundled_records, key=lambda r: (r["category"], r["soname"])),
    }

    tmp_manifest = manifest_path + ".tmp"
    with open(tmp_manifest, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2, ensure_ascii=False)
        f.write("\n")
    os.replace(tmp_manifest, manifest_path)

    print(f"[OK] Built {archive_path} ({archive_size / 1024 / 1024:.2f} MB, bytes={archive_size}, sha256={archive_sha256})")
    print(f"[OK] Wrote {manifest_path} ({len(bundled_records)} libraries + bin/Xvfb + freedreno_icd.aarch64.json)")
    print("[OK] readelf -d transitive dependency audit: 0 missing shared libraries")
finally:
    shutil.rmtree(stage_dir, ignore_errors=True)
    shutil.rmtree(deb_extract_dir, ignore_errors=True)
    shutil.rmtree(turnip_dir, ignore_errors=True)
PY
