import json, os, sys, time, hashlib

ROOT = r"C:\Users\chx27\Desktop\pictag\pc_models"
OUT = os.path.join(ROOT, "download_manifest.json")
STATUS = os.path.join(ROOT, "_status.json")
SKIP_DIRS = {".cache"}
BAD_SUFFIX = (".incomplete", ".part", ".tmp", ".lock")

def human(n):
    for u in ["B", "KB", "MB", "GB", "TB"]:
        if n < 1024:
            return f"{n:.2f}{u}"
        n /= 1024
    return f"{n:.2f}PB"

dirs = {}
files = []
problems = []
for base, dns, fns in os.walk(ROOT):
    dns[:] = [d for d in dns if d not in SKIP_DIRS]
    rel_base = os.path.relpath(base, ROOT)
    top = rel_base.split(os.sep)[0] if rel_base != "." else ""
    for fn in fns:
        p = os.path.join(base, fn)
        rel = os.path.relpath(p, ROOT)
        try:
            sz = os.path.getsize(p)
        except OSError:
            continue
        if fn.endswith(BAD_SUFFIX):
            problems.append({"path": rel, "size": sz, "reason": "residual-part"})
            continue
        if sz == 0:
            problems.append({"path": rel, "size": 0, "reason": "zero-byte"})
            continue
        files.append({"path": rel.replace("\\", "/"), "size": sz})
        dirs[top] = dirs.get(top, 0) + sz

files.sort(key=lambda x: x["path"])
manifest = {
    "generated_at": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
    "root": ROOT,
    "file_count": len(files),
    "total_bytes": sum(f["size"] for f in files),
    "total_human": human(sum(f["size"] for f in files)),
    "dir_summary": {k: {"bytes": v, "human": human(v)} for k, v in sorted(dirs.items())},
    "files": files,
    "problems": problems,
}
with open(OUT, "w", encoding="utf-8") as f:
    json.dump(manifest, f, ensure_ascii=False, indent=2)

print("total files:", len(files), human(manifest["total_bytes"]))
for k, v in manifest["dir_summary"].items():
    print(f"{k:28s} {v['human']:>10s}")
print("problems:", len(problems))
for p in problems[:20]:
    print("  ", p["reason"], p["path"], p["size"])
