#!/usr/bin/env python3
"""Deterministic builder and XML validator for dist/xwiki-nodecode-<version>.xar."""

from pathlib import Path
import sys
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parent.parent
XAR_SRC = ROOT / "src" / "main" / "xar"
DIST = ROOT / "dist"


def main() -> int:
    pkg_path = XAR_SRC / "package.xml"
    if not pkg_path.exists():
        print("ERROR: missing src/main/xar/package.xml", file=sys.stderr)
        return 1

    pkg_tree = ET.parse(pkg_path)
    pkg_root = pkg_tree.getroot()
    ext_id = (pkg_root.findtext("infos/extensionId") or "").strip()
    version = (pkg_root.findtext("infos/version") or "").strip()
    if not ext_id or not version:
        print("ERROR: package.xml missing extensionId or version", file=sys.stderr)
        return 1

    artifact = ext_id.split(":")[-1]
    out_path = DIST / f"{artifact}-{version}.xar"
    DIST.mkdir(parents=True, exist_ok=True)

    refs = []
    files_to_pack = [("package.xml", pkg_path)]
    for file_el in pkg_root.findall("files/file"):
        ref = (file_el.text or "").strip()
        if not ref:
            print("ERROR: empty <file> entry in package.xml", file=sys.stderr)
            return 1
        rel = Path(*ref.split(".")).with_suffix(".xml")
        abs_path = XAR_SRC / rel
        if not abs_path.exists():
            print(f"ERROR: missing XAR doc {rel} for manifest ref {ref}", file=sys.stderr)
            return 1
        doc_root = ET.parse(abs_path).getroot()
        if doc_root.tag != "xwikidoc":
            print(f"ERROR: {rel} root tag is {doc_root.tag}, expected xwikidoc", file=sys.stderr)
            return 1
        if doc_root.attrib.get("reference") != ref:
            print(f"ERROR: {rel} reference mismatch: {doc_root.attrib.get('reference')} != {ref}", file=sys.stderr)
            return 1
        refs.append(ref)
        files_to_pack.append((rel.as_posix(), abs_path))

    # Ensure no stray XML files exist outside package.xml
    expected_set = {arc for arc, _ in files_to_pack}
    actual_set = {p.relative_to(XAR_SRC).as_posix() for p in XAR_SRC.rglob("*.xml")}
    extra = actual_set - expected_set
    if extra:
        print(f"ERROR: unlisted XML files under src/main/xar: {sorted(extra)}", file=sys.stderr)
        return 1

    with zipfile.ZipFile(out_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for arcname, src_path in files_to_pack:
            zi = zipfile.ZipInfo(arcname, date_time=(2026, 12, 7, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = 0o644 << 16
            zf.writestr(zi, src_path.read_bytes())

    print(f"Built {out_path} ({out_path.stat().st_size} bytes, {len(refs)} wiki pages)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
