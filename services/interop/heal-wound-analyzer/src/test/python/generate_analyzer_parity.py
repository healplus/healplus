"""Records stage-by-stage outputs of the Python ClinicalWoundAnalyzer for AnalyzerParityTest.

Images are synthetic (no patient data). Every fixture runs on a fresh analyzer, because the
Python detector keeps a detection history across calls that the Java port intentionally drops.
The stages below call the analyzer's own methods in the order of ``analyze()`` without a manual
ROI, and the script asserts that the final percentages equal ``analyze()``.

Run from the repository root:

    python services/interop/heal-wound-analyzer/src/test/python/generate_analyzer_parity.py
"""

from __future__ import annotations

import json
import logging
import sys
from pathlib import Path

import cv2
import numpy as np

ROOT = Path(__file__).resolve().parents[6]
sys.path.insert(0, str(ROOT))
OUT = Path(__file__).resolve().parents[1] / "resources" / "analyzer-parity"

logging.disable(logging.CRITICAL)

from src.processing.clinical_wound_analyzer_core import ClinicalWoundAnalyzer  # noqa: E402

TISSUE_KEYS = ["necrosis", "slough", "granulation", "epithelialization"]


def _blob(h, w, cy, cx, radius, lobes, phase):
    yy, xx = np.mgrid[0:h, 0:w]
    angle = np.arctan2(yy - cy, xx - cx)
    r = radius * (1 + 0.18 * np.sin(lobes * angle + phase))
    return ((yy - cy) ** 2 + (xx - cx) ** 2) < r ** 2, xx


def wound(seed, *, size=(270, 360), skin=(120, 150, 200), mix=(0.5, 0.3, 0.2), background=None,
          gain=1.0, tint=(1.0, 1.0, 1.0), pink_rim=False, radius=78, noise=12.0, full_frame=False):
    rng = np.random.default_rng(seed)
    h, w = size
    img = np.empty((h, w, 3), np.float64)
    img[:] = skin
    img += rng.normal(0, 6, img.shape)
    if background is not None:
        img[:, : w // 4] = background
        img[:, : w // 4] += rng.normal(0, 3, (h, w // 4, 3))
    inside, xx = _blob(h, w, h // 2, w // 2 + 10, radius, 3, seed)
    if full_frame:
        inside = np.ones((h, w), bool)
    colors = [(60, 50, 190), (90, 200, 220), (25, 25, 32)]
    left, span = xx[inside].min(), max(int(np.ptp(xx[inside])), 1)
    band = (xx - left) / span
    edges = np.cumsum(mix)
    for i, color in enumerate(colors):
        lo = 0.0 if i == 0 else edges[i - 1]
        hi = edges[i] if i < 2 else 2.0
        img[inside & (band >= lo) & (band < hi)] = color
    if pink_rim:
        outer, _ = _blob(h, w, h // 2, w // 2 + 10, radius, 3, seed)
        inner, _ = _blob(h, w, h // 2, w // 2 + 10, radius * 0.82, 3, seed)
        img[outer & ~inner] = (200, 190, 245)
    img[inside] += rng.normal(0, noise, (int(inside.sum()), 3))
    img *= np.array(tint)[None, None, :]
    img *= gain
    return cv2.GaussianBlur(np.clip(img, 0, 255).astype(np.uint8), (3, 3), 0.8)


def fixtures():
    return {
        "mixed_light_skin": wound(1),
        "granulation_dominant": wound(2, mix=(0.8, 0.15, 0.05)),
        "necrosis_dark_skin": wound(3, skin=(45, 60, 85), mix=(0.2, 0.3, 0.5)),
        "blue_drape_background": wound(4, background=(170, 110, 40)),
        "underexposed": wound(5, gain=0.45),
        "warm_light": wound(6, tint=(0.62, 0.9, 1.15)),
        "pink_rim_epithelialization": wound(7, mix=(0.7, 0.2, 0.1), pink_rim=True),
        "full_frame_close_up": wound(8, full_frame=True, mix=(0.6, 0.3, 0.1)),
        "large_resized": wound(9),
        "overexposed": wound(10, skin=(225, 235, 250), gain=1.25),
        "vignette_uneven_light": vignette(wound(11)),
        "specular_highlights": specular(wound(12)),
        "black_camera_background": black_border(wound(13, radius=95)),
        "flat_gray_rejected": np.full((240, 320, 3), 128, np.uint8),
    }


def vignette(img):
    h, w = img.shape[:2]
    yy, xx = np.mgrid[0:h, 0:w]
    falloff = 1.0 - 0.75 * np.clip(xx / w, 0, 1)
    return np.clip(img * falloff[..., None], 0, 255).astype(np.uint8)


def specular(img):
    out = img.copy()
    for cy, cx in [(110, 170), (150, 210), (125, 240)]:
        cv2.circle(out, (cx, cy), 9, (252, 252, 252), -1)
    return out


def black_border(img):
    out = img.copy()
    out[:, :60] = 2
    out[:30, :] = 3
    return out


def png(path: Path, image: np.ndarray) -> None:
    ok, data = cv2.imencode(".png", image, [cv2.IMWRITE_PNG_COMPRESSION, 9])
    assert ok
    path.write_bytes(data.tobytes())


# Fixtures stored small and upscaled with nearest neighbour, which is identical across OpenCV
# versions, to exercise the 1024 px resize without committing a large image.
UPSCALE = {"large_resized": (1200, 900)}


def run(name: str, source: np.ndarray) -> dict:
    a = ClinicalWoundAnalyzer()
    record: dict = {"name": name, "input": f"{name}.png"}
    png(OUT / f"{name}.png", source)
    original = source
    if name in UPSCALE:
        record["upscale_nearest"] = list(UPSCALE[name])
        original = cv2.resize(source, UPSCALE[name], interpolation=cv2.INTER_NEAREST)

    image = original.copy()
    if not a._validate_wound_image(image):
        record["valid"] = False
        assert not ClinicalWoundAnalyzer().analyze(original).is_valid_wound
        return record
    record["valid"] = True

    h, w = image.shape[:2]
    if max(h, w) > 1024:
        scale = 1024 / max(h, w)
        image = cv2.resize(image, (int(w * scale), int(h * scale)))
    record["analysis_size"] = [image.shape[1], image.shape[0]]

    lighting = a.image_enhancer.analyze_lighting(image)
    record["lighting"] = {
        "mean_brightness": lighting.mean_brightness,
        "uniformity_score": lighting.uniformity_score,
        "contrast_ratio": lighting.contrast_ratio,
        "color_temperature_k": lighting.color_temperature_k,
        "corrections": list(lighting.corrections_needed),
    }
    if lighting.corrections_needed:
        image, _ = a.image_enhancer.auto_correct(image, lighting)
    record["enhanced_channel_means"] = [float(v) for v in image.reshape(-1, 3).mean(axis=0)]

    detections = a.detector.detect(image)
    record["detections"] = [
        {"bbox": [int(v) for v in d.bbox], "confidence": float(d.confidence)} for d in detections
    ]
    wound_mask = a._create_wound_roi_mask(image, detections)
    png(OUT / f"{name}.roi.png", wound_mask)

    wound_mask = a._exclude_surgical_background(image, wound_mask)
    background = a._create_background_mask_spatial(image, wound_mask)
    clean = cv2.bitwise_and(wound_mask, cv2.bitwise_not(background))
    if np.sum(clean > 0) > 0.05 * np.sum(wound_mask > 0):
        wound_mask = clean
    png(OUT / f"{name}.wound.png", wound_mask)
    record["wound_area_px"] = int(np.sum(wound_mask > 0))

    peripheral, core, outer = a._create_zone_masks(wound_mask)
    record["zones"] = {
        "peripheral": int(np.sum(peripheral > 0)),
        "core": int(np.sum(core > 0)),
        "outer_ring": int(np.sum(outer > 0)),
    }
    skin = a._estimate_skin_tone(image, wound_mask)
    record["skin_tone"] = {"L": skin[0], "a": skin[1], "b": skin[2], "fitzpatrick": skin[3]}

    pcts, seg_map, _ = a._segment_clinical_v3(image, wound_mask, peripheral, core, outer)
    record["tissue_percentages"] = {key: pcts[key] for key in TISSUE_KEYS}
    record["adaptive_thresholds"] = a._last_tissue_analysis_trace.get("adaptive_thresholds", {})
    png(OUT / f"{name}.segmentation.png", seg_map)

    report = ClinicalWoundAnalyzer().analyze(original)
    assert report.is_valid_wound
    expected = {t.name: t.percentage for t in report.tissues}
    staged = [pcts[key] for key in TISSUE_KEYS]
    assert np.allclose(sorted(expected.values()), sorted(staged)), (name, expected, staged)
    record["report_tissues"] = [{"name": t.name, "percentage": t.percentage} for t in report.tissues]
    return record


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    records = [run(name, image) for name, image in fixtures().items()]
    meta = {"opencv": cv2.__version__, "numpy": np.__version__, "cases": records}
    (OUT / "cases.json").write_text(json.dumps(meta, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    for r in records:
        tissues = r.get("tissue_percentages", {})
        print(f"{r['name']:30} valid={r['valid']} dets={len(r.get('detections', []))} "
              f"area={r.get('wound_area_px')} corr={r.get('lighting', {}).get('corrections')} "
              f"fitz={r.get('skin_tone', {}).get('fitzpatrick')} "
              + " ".join(f"{k[:4]}={v:.1f}" for k, v in tissues.items()))


if __name__ == "__main__":
    main()
