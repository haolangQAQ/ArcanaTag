"""Export a fixed, single-image FP32 graph and compare it with upstream inference.

Tested with Python 3.12, CPU PyTorch 2.5.1, torchvision 0.20.1, transformers
4.49.0, safetensors 0.8.0, Pillow 13.0.0, NumPy 2.5.4, onnx 1.23.2 and
onnxruntime 1.22.0. Run without arguments for the pinned upstream download.
Pass --source DIR to work entirely offline with the three original files.
"""

import argparse
import copy
import hashlib
import shutil
import tempfile
import urllib.request
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import torch
from PIL import Image
from transformers import AutoImageProcessor, AutoModelForImageClassification


REVISION = "15f61cddc0a1a2a9176f018fb6838ef92c8163cc"
SOURCE = f"https://huggingface.co/viddexa/nsfw-detection-2-mini/resolve/{REVISION}/"
FILES = {
    "model.safetensors": "b77f531d1d90bc8268f6ec18bd6dee7b2ba19277f53267f17cfebc12626f49a4",
    "config.json": "3248bae9dae0230a7bac5878322b637dc26dd427cf17b8224aaeeb8fc9c62903",
    "preprocessor_config.json": "249d72557e900bad1ce5ed790e3aa628cbbe96484ee6ec67991a03d29609b392",
}
LABELS = ["safe", "hentai", "porn", "sexy", "drawing"]
MODEL = Path(__file__).resolve().parents[1] / "app/src/main/assets/models/viddexa-nsfw-mini.onnx"
SIZE = 380


def sha256(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


class Classifier(torch.nn.Module):
    def __init__(self, network, processor):
        super().__init__()
        self.network = network
        self.register_buffer("mean", torch.tensor(processor.image_mean).view(1, 3, 1, 1))
        self.register_buffer("std", torch.tensor(processor.image_std).view(1, 3, 1, 1))

    def normalize(self, image):
        # EfficientNetImageProcessor applies a second division for include_top.
        return ((image / 255.0 - self.mean) / self.std) / self.std

    def forward(self, image):
        logits = self.network(pixel_values=self.normalize(image), return_dict=False)[0]
        return torch.softmax(logits, dim=-1)


def samples():
    for color in (0, 127, 255):
        yield f"flat-{color}", np.full((SIZE, SIZE, 3), color, dtype=np.uint8)
    y, x = np.indices((299, 537))
    yield "pattern", np.stack((x, y, x ^ y), axis=-1).astype(np.uint8)
    rng = np.random.default_rng(1234)
    for h, w in ((490, 260), (256, 512), (380, 380)):
        yield f"noise-{h}x{w}", rng.integers(0, 256, (h, w, 3), dtype=np.uint8)


@torch.no_grad()
def export(folder, output):
    torch.set_num_threads(4)
    processor = AutoImageProcessor.from_pretrained(folder, local_files_only=True, use_fast=False)
    network, info = AutoModelForImageClassification.from_pretrained(
        folder, use_safetensors=True, local_files_only=True, output_loading_info=True,
    )
    if any(info.values()) or network.config.id2label != dict(enumerate(LABELS)):
        raise RuntimeError(f"Unexpected weights or categories {info}")
    network.eval()
    # Transformers uses AvgPool2d(1792, ceil_mode=True) on a 12x12 feature
    # map. ONNX's padded denominator changes the logits drastically. Use the
    # equivalent global mean and keep the upstream model untouched for tests.
    converted = copy.deepcopy(network)
    converted.efficientnet.pooler = torch.nn.AdaptiveAvgPool2d((1, 1))
    classifier = Classifier(converted, processor).eval()
    torch.onnx.export(
        classifier, torch.zeros(1, 3, SIZE, SIZE), str(output),
        input_names=["image"], output_names=["probabilities"], opset_version=17,
        dynamo=False, do_constant_folding=True,
    )
    onnx.checker.check_model(str(output))
    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    session = ort.InferenceSession(str(output), options, providers=["CPUExecutionProvider"])
    if session.get_inputs()[0].shape != [1, 3, SIZE, SIZE] or session.get_outputs()[0].shape != [1, 5]:
        raise RuntimeError("Unexpected graph shape")
    for name, sample in samples():
        image = Image.fromarray(sample)
        reference = processor(images=image, return_tensors="pt").pixel_values
        resized = image.resize((SIZE, SIZE), Image.Resampling.NEAREST)
        raw = np.asarray(resized, dtype=np.float32).transpose(2, 0, 1)[None].copy()
        normalized = classifier.normalize(torch.from_numpy(raw))
        torch.testing.assert_close(normalized, reference, rtol=0, atol=1e-6)
        expected = network(pixel_values=reference).logits.softmax(-1).numpy()
        actual = session.run(["probabilities"], {"image": raw})[0]
        if not np.isfinite(actual).all() or actual.argmax() != expected.argmax():
            raise RuntimeError(f"Invalid output for {name}, expected {expected}, got {actual}")
        np.testing.assert_allclose(actual, expected, atol=2e-5, rtol=0)
        print(name, "max_abs_err", float(np.max(np.abs(expected - actual))), actual[0])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path)
    parser.add_argument("--output", type=Path, default=MODEL)
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as download:
        folder = args.source or Path(download)
        for name, digest in FILES.items():
            target = folder / name
            if args.source is None:
                with urllib.request.urlopen(SOURCE + name, timeout=120) as stream, target.open("wb") as out:
                    shutil.copyfileobj(stream, out)
            if sha256(target) != digest:
                raise RuntimeError(f"Upstream checksum mismatch for {name}")
        with tempfile.TemporaryDirectory(dir=args.output.parent) as temp:
            model = Path(temp) / args.output.name
            export(folder, model)
            print(model.name, model.stat().st_size, sha256(model))
            model.replace(args.output)


if __name__ == "__main__":
    main()
