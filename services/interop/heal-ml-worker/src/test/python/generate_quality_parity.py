"""Generates the synthetic JPEG fixtures and the expected metrics used by QualityParityTest.

The Java quality gate must keep the accept/reject decisions of the Python heuristic in
``src/image_quality``. Run from the repository root after changing either side:

    python services/interop/heal-ml-worker/src/test/python/generate_quality_parity.py

Every image is synthetic (noise, shapes and gradients); no clinical image is used.
"""

from __future__ import annotations

import base64
import io
import json
import sys
from pathlib import Path

import cv2
import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[6]
sys.path.insert(0, str(ROOT))

from src.image_quality.assessment import assess_image  # noqa: E402
from src.image_quality.decoder import decode_attachment  # noqa: E402

OUT = Path(__file__).resolve().parents[1] / "resources" / "quality-parity"


def textured(width: int, height: int, seed: int) -> np.ndarray:
    rng = np.random.default_rng(seed)
    base = np.zeros((height, width, 3), np.float32)
    base[:] = (150, 110, 95)
    for _ in range(40):
        center = (int(rng.integers(0, width)), int(rng.integers(0, height)))
        axes = (int(rng.integers(10, width // 6)), int(rng.integers(10, height // 6)))
        color = tuple(float(c) for c in rng.integers(40, 220, 3))
        cv2.ellipse(base, center, axes, float(rng.integers(0, 180)), 0, 360, color, -1)
    grain = cv2.GaussianBlur(rng.normal(0, 30, (height, width)).astype(np.float32), (0, 0), 0.7)[:, :, None]
    return np.clip(base + grain, 0, 255).astype(np.uint8)


def blur(rgb: np.ndarray, sigma: float) -> np.ndarray:
    return cv2.GaussianBlur(rgb, (0, 0), sigma)


def cases() -> dict[str, tuple[Image.Image, dict]]:
    tex = textured(800, 600, 7)
    uneven = tex.astype(np.float32) * np.linspace(0.15, 1.25, 800, dtype=np.float32)[None, :, None]
    glare = tex.copy()
    cv2.ellipse(glare, (400, 300), (150, 90), 0, 0, 360, (255, 255, 255), -1)
    rotated = Image.fromarray(textured(800, 600, 11))
    exif = Image.Exif()
    exif[0x0112] = 6  # Rotate 90° clockwise to display: stored landscape, shown portrait.
    return {
        "textured": (Image.fromarray(tex), {}),
        "blurred": (Image.fromarray(blur(tex, 4.0)), {}),
        "near_blur_threshold": (Image.fromarray(blur(tex, 0.9)), {}),
        "borderline_focus": (Image.fromarray(blur(tex, 0.75)), {}),
        "dark": (Image.fromarray((tex * 0.18).astype(np.uint8)), {}),
        "overexposed": (Image.fromarray(np.clip(tex.astype(np.int16) + 130, 0, 255).astype(np.uint8)), {}),
        "low_contrast": (Image.fromarray((128 + (tex.astype(np.float32) - 128) * 0.08).astype(np.uint8)), {}),
        "glare": (Image.fromarray(glare), {}),
        "uneven_lighting": (Image.fromarray(np.clip(uneven, 0, 255).astype(np.uint8)), {}),
        "large_resized": (Image.fromarray(textured(1900, 1300, 3)), {}),
        "exif_rotated": (rotated, {"exif": exif.tobytes()}),
        "grayscale": (Image.fromarray(tex).convert("L"), {}),
        "low_resolution": (Image.fromarray(textured(560, 420, 5)), {}),
    }


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    expected = {}
    for name, (image, options) in cases().items():
        buffer = io.BytesIO()
        image.save(buffer, format="JPEG", quality=88, **options)
        raw = buffer.getvalue()
        (OUT / f"{name}.jpg").write_bytes(raw)
        decoded = decode_attachment({"contentType": "image/jpeg", "data": base64.b64encode(raw).decode("ascii")})
        assessment = assess_image(decoded)
        expected[name] = {
            "status": assessment.status,
            "findings": sorted(f.code for f in assessment.findings),
            "metrics": assessment.metrics,
        }
    (OUT / "expected.json").write_text(json.dumps(expected, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    for name, item in expected.items():
        print(f"{name:18} {item['status']:13} {','.join(item['findings'])}")


if __name__ == "__main__":
    main()
