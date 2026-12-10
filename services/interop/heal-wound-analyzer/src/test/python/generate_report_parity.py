"""Records the complete Python analysis report for ReportParityTest.

Reuses the synthetic images of ``generate_analyzer_parity.py`` (no patient data) and adds manual
regions of interest. Every case runs on a fresh analyzer, because the Python detector keeps a
detection history across calls that the Java port intentionally drops.

Run from the repository root, after generate_analyzer_parity.py:

    python services/interop/heal-wound-analyzer/src/test/python/generate_report_parity.py
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
import generate_analyzer_parity as base  # noqa: E402

OUT = Path(__file__).resolve().parents[1] / "resources" / "report-parity"
SOURCE = base.OUT

AUTOMATIC = [
    "mixed_light_skin", "granulation_dominant", "necrosis_dark_skin", "blue_drape_background",
    "pink_rim_epithelialization", "full_frame_close_up", "large_resized", "specular_highlights",
    "jpeg_mixed_light_skin", "flat_gray_rejected",
]
OVERLAYS = {"mixed_light_skin", "manual_polygon_mixed", "manual_two_rois_granulation"}


def load(name: str) -> np.ndarray:
    """The image the Python API would hand to the analyzer for this fixture."""
    source = base.fixtures()[name]
    if name in base.JPEG:
        return base.pil_decode(base.jpeg_bytes(source))
    if name in base.UPSCALE:
        return cv2.resize(source, base.UPSCALE[name], interpolation=cv2.INTER_NEAREST)
    return source


def ellipse(shape, center, axes) -> np.ndarray:
    mask = np.zeros(shape[:2], np.uint8)
    cv2.ellipse(mask, center, axes, 0, 0, 360, 255, -1)
    return mask


MANUAL = {
    "manual_polygon_mixed": ("mixed_light_skin", [((190, 135), (88, 82))]),
    "manual_two_rois_granulation": ("granulation_dominant", [((150, 135), (45, 45)), ((240, 135), (45, 45))]),
    "manual_on_blue_drape": ("blue_drape_background", [((190, 135), (88, 82))]),
    "manual_large_resized": ("large_resized", [((630, 450), (290, 270))]),
    "manual_empty_selection": ("mixed_light_skin", []),
}


def tissue(t) -> dict:
    return {"name": t.name, "name_en": t.name_en, "percentage": t.percentage, "color_hex": t.color_hex,
            "description": t.description, "clinical_action": t.clinical_action}


def expected(report) -> dict:
    out = {
        "valid": bool(report.is_valid_wound),
        "rejection_reason": report.rejection_reason or "",
        "wound_area_px": int(report.wound_area_px or 0),
    }
    if not report.is_valid_wound:
        return out
    border = report.border_analysis
    out.update({
        "primary_tissue": report.primary_tissue,
        "primary_justification": report.primary_justification,
        "health_score": float(report.health_score),
        "tissues": [tissue(t) for t in report.tissues],
        "border_analysis": {"maceration": bool(border.maceration), "inflammation": bool(border.inflammation),
                            "regular_borders": bool(border.regular_borders), "description": border.description},
        "tissue_analysis_trace": report.tissue_analysis_trace,
        "roi": report.roi,
        "rois": report.rois or [],
        "wound_segmentation": report.wound_segmentation,
    })
    return out


def jpg(path: Path, image: np.ndarray) -> None:
    ok, data = cv2.imencode(".jpg", image, [int(cv2.IMWRITE_JPEG_QUALITY), 88])
    assert ok
    path.write_bytes(data.tobytes())


def run(name: str, fixture: str, regions: list | None) -> dict:
    analyzer = base.ClinicalWoundAnalyzer()
    image = load(fixture)
    record: dict = {"name": name, "fixture": fixture}
    kwargs = {}
    if regions is not None:
        masks = [ellipse(image.shape, c, a) for c, a in regions]
        metadata = [{"tool": "polygon", "confirmed": True, "version": "1"} for _ in regions]
        record["manual_masks"] = []
        for i, mask in enumerate(masks):
            base.png(OUT / f"{name}.roi{i}.png", mask)
            record["manual_masks"].append(f"{name}.roi{i}.png")
        record["roi_metadata_list"] = metadata
        summary = None
        if len(metadata) == 1:
            summary = dict(metadata[0])
        elif metadata:
            summary = {"confirmed": True, "selection_count": len(metadata), "source": "manual",
                       "tools": ["polygon"] * len(metadata), "version": "1"}
        record["roi_summary"] = summary
        combined = None
        if masks:
            combined = np.zeros_like(masks[0])
            for mask in masks:
                combined = cv2.bitwise_or(combined, mask)
        kwargs = dict(manual_roi_mask=combined, manual_roi_masks=masks, roi_metadata=summary,
                      roi_metadata_list=metadata)
    report = analyzer.analyze(image, **kwargs)
    record["expected"] = expected(report)
    if name in OVERLAYS and report.is_valid_wound:
        jpg(OUT / f"{name}.detection.jpg", report.detection_overlay)
        jpg(OUT / f"{name}.combined.jpg", report.tissue_overlay)
    return record


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    cases = [run(name, name, None) for name in AUTOMATIC]
    cases += [run(name, fixture, regions) for name, (fixture, regions) in MANUAL.items()]
    (OUT / "cases.json").write_text(json.dumps({"cases": cases}, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    for c in cases:
        e = c["expected"]
        print(f"{c['name']:30} valid={e['valid']} area={e['wound_area_px']} primary={e.get('primary_tissue')} "
              f"health={e.get('health_score')}")


if __name__ == "__main__":
    main()
