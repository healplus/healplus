from __future__ import annotations

from pathlib import Path

import cv2
import numpy as np
import pytest
import torch
from PIL import Image

from src.processing.wound_segmentation_dl import (
    MODEL_ARCHITECTURE,
    SmallUNet,
    WoundSegmentationPredictor,
    clean_binary_mask,
    letterbox_pil,
    undo_letterbox,
)


def test_letterbox_preserves_geometry_and_restores_shape():
    image = Image.new("L", (80, 40), 255)
    prepared, metadata = letterbox_pil(
        image,
        64,
        resample=Image.Resampling.NEAREST,
        fill=0,
    )
    array = np.asarray(prepared)

    assert prepared.size == (64, 64)
    assert metadata.resized_width == 64
    assert metadata.resized_height == 32
    restored = undo_letterbox(array, metadata, interpolation=cv2.INTER_NEAREST)
    assert restored.shape == (40, 80)
    assert np.all(restored == 255)


def test_clean_binary_mask_removes_speckle_and_keeps_real_components():
    mask = np.zeros((100, 100), dtype=np.uint8)
    mask[10:30, 10:30] = 255
    mask[60:85, 65:90] = 255
    mask[50, 50] = 255

    cleaned = clean_binary_mask(mask, min_component_ratio=0.001)

    assert cleaned[50, 50] == 0
    assert cleaned[20, 20] == 255
    assert cleaned[70, 75] == 255


def test_predictor_requires_explicit_non_commercial_acceptance(tmp_path: Path):
    model = SmallUNet(base_channels=8)
    checkpoint = tmp_path / "model.pt"
    torch.save(
        {
            "model_state_dict": model.state_dict(),
            "architecture": MODEL_ARCHITECTURE,
            "base_channels": 8,
            "license_scope": "academic_research_non_commercial_only",
            "training_args": {"image_size": 32},
        },
        checkpoint,
    )

    with pytest.raises(PermissionError):
        WoundSegmentationPredictor(checkpoint)


def test_predictor_abstains_from_full_frame_untrained_mask(tmp_path: Path):
    model = SmallUNet(base_channels=8)
    for parameter in model.parameters():
        torch.nn.init.zeros_(parameter)
    checkpoint = tmp_path / "model.pt"
    torch.save(
        {
            "model_state_dict": model.state_dict(),
            "architecture": MODEL_ARCHITECTURE,
            "base_channels": 8,
            "license_scope": "academic_research_non_commercial_only",
            "training_args": {"image_size": 32},
            "decision_threshold": 0.5,
            "epoch": 1,
        },
        checkpoint,
    )
    predictor = WoundSegmentationPredictor(checkpoint, allow_non_commercial_research=True)

    prediction = predictor.predict(np.zeros((24, 48, 3), dtype=np.uint8))

    assert prediction.accepted is False
    assert prediction.reason == "predicted_wound_too_large"
    assert prediction.mask.shape == (24, 48)
    assert "mask" not in prediction.metadata()
