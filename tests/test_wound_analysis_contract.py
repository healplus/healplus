"""The wound analysis contract: schema, shared example and the places that must agree on versions."""

from __future__ import annotations

import copy
import json
import re
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator

from packages.clinical_domain.workflow import AI_RESULT_CONTRACT_VERSION, DEFAULT_MODEL_VERSION

ROOT = Path(__file__).resolve().parents[1]
SCHEMA = json.loads((ROOT / "contracts/heal_plus/wound-analysis-result.schema.json").read_text(encoding="utf-8"))
EXAMPLE = json.loads(
    (ROOT / "contracts/heal_plus/examples/wound-analysis-result.example.json").read_text(encoding="utf-8")
)
JAVA_CONTRACT = (
    ROOT / "services/interop/heal-clinical-api/src/main/java/br/org/redisus/heal/clinical/wound/WoundAnalysisContract.java"
).read_text(encoding="utf-8")
VALIDATOR = Draft202012Validator(SCHEMA, format_checker=Draft202012Validator.FORMAT_CHECKER)


def _errors(document: dict) -> list[str]:
    return [error.message for error in VALIDATOR.iter_errors(document)]


def test_schema_is_valid_and_example_conforms() -> None:
    Draft202012Validator.check_schema(SCHEMA)
    assert _errors(EXAMPLE) == []


def test_versions_have_a_single_value_across_schema_python_and_java() -> None:
    java_contract = re.search(r'CONTRACT_VERSION = "([^"]+)"', JAVA_CONTRACT)
    java_model = re.search(r'MODEL_VERSION = "([^"]+)"', JAVA_CONTRACT)
    assert java_contract and java_model
    assert SCHEMA["properties"]["contract_version"]["const"] == AI_RESULT_CONTRACT_VERSION == java_contract.group(1)
    assert EXAMPLE["model_version"] == DEFAULT_MODEL_VERSION == java_model.group(1)


def _mutated(path: list[str], value: object) -> dict:
    document = copy.deepcopy(EXAMPLE)
    target = document
    for key in path[:-1]:
        target = target[key]
    target[path[-1]] = value
    return document


@pytest.mark.parametrize(
    ("path", "value"),
    [
        (["safety", "decision_support_only"], False),
        (["safety", "clinician_review_required"], False),
        (["interpretation", "requires_expert_review"], False),
        (["inference", "needs_expert_review"], False),
        (["execution", "degraded"], False),
        (["execution", "fallback_reason_codes"], []),
        (["contract_version"], "2.0"),
        (["resource_type"], "analysis"),
        (["inference", "confidence"], 1.4),
        (["inference", "wound_area_cm2"], -1.0),
        (["inference", "wound_area_status"], "guessed"),
        (["interpretation", "risk_level"], "unknown"),
        (["tissues", 0, "percentage"], 140),
        (["metadata", "image_sha256"], "xyz"),
        (["visuals", "detection", "data_url"], "http://example.test/image.png"),
        (["rejection_reason"], "not empty for a valid wound"),
    ],
)
def test_the_contract_refuses_results_that_hide_fallback_or_review(path: list[str], value: object) -> None:
    assert _errors(_mutated(path, value)), f"{path} = {value!r} should have been refused"


def test_a_missing_required_field_is_refused() -> None:
    for field in ("execution", "safety", "inference", "interpretation", "visuals", "contract_version"):
        document = copy.deepcopy(EXAMPLE)
        del document[field]
        assert _errors(document), field


def test_a_rejected_image_carries_a_reason_and_no_tissues() -> None:
    document = copy.deepcopy(EXAMPLE)
    document["is_valid_wound"] = False
    document["rejection_reason"] = "Input Inválido — imagem vazia ou malformada."
    document["tissues"] = []
    document["border_analysis"] = None
    for visual in ("detection", "segmentation", "combined"):
        document["visuals"][visual] = None
    assert _errors(document) == []
    document["rejection_reason"] = ""
    assert _errors(document)


def test_unknown_additive_fields_do_not_break_consumers() -> None:
    document = copy.deepcopy(EXAMPLE)
    document["future_optional_field"] = {"anything": True}
    assert _errors(document) == []
