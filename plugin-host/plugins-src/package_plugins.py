import hashlib
import json
import os
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PLUGINS_SRC = os.path.join(ROOT, "plugins-src")
ASSETS_DIR = os.path.join(ROOT, "src", "main", "assets", "plugins")
CATALOG_PATH = os.path.join(ASSETS_DIR, "catalog.json")
FIXED_ZIP_TIME = (2000, 1, 1, 0, 0, 0)

PLUGIN_NAMES = ["webdav", "subsonic", "jellyfin"]


def build_tep(name: str) -> tuple[dict, str]:
    src_dir = os.path.join(PLUGINS_SRC, name)
    manifest_path = os.path.join(src_dir, "plugin.json")
    js_path = os.path.join(src_dir, "android.js")
    with open(manifest_path, "r", encoding="utf-8") as f:
        manifest = json.load(f)
    out_path = os.path.join(ASSETS_DIR, f"{name}.tep")
    with zipfile.ZipFile(out_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        for fname, fpath in [("plugin.json", manifest_path), ("android.js", js_path)]:
            info = zipfile.ZipInfo(fname, date_time=FIXED_ZIP_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            with open(fpath, "rb") as src:
                zf.writestr(info, src.read())
    with open(out_path, "rb") as f:
        sha256 = hashlib.sha256(f.read()).hexdigest()
    return manifest, sha256


def main():
    with open(CATALOG_PATH, "r", encoding="utf-8") as f:
        catalog = json.load(f)

    existing = [p for p in catalog["plugins"] if p["id"] == "com.twilightecho.provider.ncm"]
    bundled = list(existing)

    for name in PLUGIN_NAMES:
        manifest, sha256 = build_tep(name)
        entry = dict(manifest)
        entry["sourceUrl"] = f"asset:{name}.tep"
        entry["checksumSha256"] = sha256
        bundled.append(entry)
        print(f"Built {name}.tep sha256={sha256}")

    catalog["plugins"] = bundled
    with open(CATALOG_PATH, "w", encoding="utf-8", newline="\n") as f:
        json.dump(catalog, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(f"Updated {CATALOG_PATH} with {len(bundled)} entries.")


if __name__ == "__main__":
    main()
