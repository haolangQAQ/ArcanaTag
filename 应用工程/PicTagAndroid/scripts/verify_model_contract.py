"""Validate model_io_contract.json against the bundled assets (directory or APK).

Pure standard library; no onnxruntime needed. Exits non-zero on any drift:
  * model listed in the contract but missing on disk / in APK
  * SHA-256 or size mismatch
  * bundled .onnx not registered in the contract
  * vocabulary entry mismatch

Usage:
  python scripts/verify_model_contract.py                      # check assets dir
  python scripts/verify_model_contract.py --apk app-release.apk
"""
import argparse
import hashlib
import json
import os
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS_REL = "app/src/main/assets/models"
PREFIX = "assets/models/"


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def check(contract, read_bytes, list_onnx, size_of):
    errors = []
    models = contract.get("models", {})
    for name, entry in models.items():
        try:
            data = read_bytes(name)
        except KeyError:
            errors.append(f"contract lists missing model: {name}")
            continue
        if len(data) != entry.get("size_bytes"):
            errors.append(f"size mismatch: {name} ({len(data)} != {entry.get('size_bytes')})")
        if sha256_bytes(data) != str(entry.get("sha256", "")).lower():
            errors.append(f"sha256 mismatch: {name}")
    bundled = set(list_onnx())
    for name in sorted(bundled - set(models)):
        errors.append(f"bundled ONNX missing from contract: {name}")
    for name, entry in contract.get("vocabularies", {}).items():
        try:
            data = read_bytes(name)
        except KeyError:
            errors.append(f"contract lists missing vocabulary: {name}")
            continue
        if len(data) != entry.get("size_bytes"):
            errors.append(f"vocabulary size mismatch: {name}")
        if sha256_bytes(data) != str(entry.get("sha256", "")).lower():
            errors.append(f"vocabulary sha256 mismatch: {name}")
    return errors, len(models), len(bundled)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk")
    ap.add_argument("--assets", default=os.path.join(ROOT, ASSETS_REL))
    args = ap.parse_args()

    if args.apk:
        z = zipfile.ZipFile(args.apk)
        contract = json.loads(z.read(PREFIX + "model_io_contract.json").decode("utf-8"))
        names = set(z.namelist())

        def read_bytes(name):
            path = PREFIX + name
            if path not in names:
                raise KeyError(name)
            return z.read(path)

        def list_onnx():
            return [n[len(PREFIX):] for n in names
                    if n.startswith(PREFIX) and n.endswith(".onnx") and "/" not in n[len(PREFIX):]]
        size_of = lambda n: z.getinfo(PREFIX + n).file_size
    else:
        contract_path = os.path.join(args.assets, "model_io_contract.json")
        contract = json.load(open(contract_path, encoding="utf-8"))

        def read_bytes(name):
            path = os.path.join(args.assets, name)
            if not os.path.isfile(path):
                raise KeyError(name)
            with open(path, "rb") as f:
                return f.read()

        def list_onnx():
            return [n for n in os.listdir(args.assets) if n.endswith(".onnx")]
        size_of = lambda n: os.path.getsize(os.path.join(args.assets, n))

    errors, n_models, n_bundled = check(contract, read_bytes, list_onnx, size_of)
    if errors:
        print("FAIL")
        for e in errors:
            print(" -", e)
        sys.exit(1)
    print(f"OK schema={contract.get('schema_version')} models={n_models} bundledOnnx={n_bundled}")


if __name__ == "__main__":
    main()
