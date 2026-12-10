"""The canonical clinical case: schema, shared example and the synthetic fixture of the FHIR mapper."""

from __future__ import annotations

import copy
import json
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator

ROOT = Path(__file__).resolve().parents[1]
SCHEMA = json.loads((ROOT / "contracts/clinical/clinical-case.schema.json").read_text(encoding="utf-8"))
EXAMPLE = json.loads((ROOT / "contracts/clinical/examples/clinical-case.example.json").read_text(encoding="utf-8"))
JAVA_FIXTURE = json.loads(
    (ROOT / "services/interop/heal-clinical-mapping/src/test/resources/fixtures/venous-ulcer-case.json").read_text(
        encoding="utf-8"
    )
)
VALIDATOR = Draft202012Validator(SCHEMA, format_checker=Draft202012Validator.FORMAT_CHECKER)


def _errors(document: dict) -> list[str]:
    return [error.message for error in VALIDATOR.iter_errors(document)]


def _with(path: list[str], value: object) -> dict:
    document = copy.deepcopy(EXAMPLE)
    target = document
    for key in path[:-1]:
        target = target[key]
    target[path[-1]] = value
    return document


def test_schema_is_valid_and_the_example_conforms() -> None:
    Draft202012Validator.check_schema(SCHEMA)
    assert _errors(EXAMPLE) == []


def test_example_is_the_fixture_of_the_fhir_mapper() -> None:
    """One synthetic case feeds the contract, the FHIR export tests and the Python examples."""
    without_version = {key: value for key, value in EXAMPLE.items() if key != "contract_version"}
    assert without_version == JAVA_FIXTURE


@pytest.mark.parametrize(
    ("path", "value"),
    [
        (["evaluation", "pain_score"], 11),
        (["evaluation", "pain_score"], -1),
        (["evaluation", "pain_score"], 5.5),
        (["evaluation", "pain_score"], ""),
        (["evaluation", "wound_area_cm2"], -0.1),
        (["evaluation", "depth_mm"], "2,5"),
        (["evaluation", "push_score"], 18),
        (["evaluation", "bwat_score"], 12),
        (["evaluation", "health_score"], 101),
        (["evaluation", "wound_type"], "ulcera"),
        (["evaluation", "evaluation_date"], "2026-04-19 14:30"),
        (["evaluation", "evaluation_date"], "19/04/2026"),
        (["evaluation", "wound_location"], ""),
        (["evaluation", "tissue_composition"], {"granulation": 120}),
        (["evaluation", "images"], [{"content_type": "image/gif"}]),
        (["patient", "birth_date"], ""),
        (["patient", "birth_date"], "14/08/1954"),
        (["patient", "cpf"], "123"),
        (["patient", "name"], ""),
        (["patient", "gender"], "F"),
        (["contract_version"], "2.0"),
        (["care_plan", "status"], "unknown"),
        (["inference_result", "model_version"], ""),
    ],
)
def test_invalid_or_empty_values_are_refused_not_defaulted(path: list[str], value: object) -> None:
    assert _errors(_with(path, value)), f"{path} = {value!r} should have been refused"


def test_unknown_patient_fields_are_refused_to_keep_the_data_minimal() -> None:
    document = _with(["patient", "mother_name"], "Synthetic")
    assert _errors(document)
    document = _with(["evaluation", "professional"], "client supplied")
    assert _errors(document)


@pytest.mark.parametrize("section", ["patient", "evaluation"])
def test_required_sections_cannot_be_missing(section: str) -> None:
    document = copy.deepcopy(EXAMPLE)
    del document[section]
    assert _errors(document)


def test_absent_optional_measurements_are_accepted_without_defaults() -> None:
    document = copy.deepcopy(EXAMPLE)
    for field in ("wound_area_cm2", "depth_mm", "pain_score", "push_score", "bwat_score", "health_score"):
        del document["evaluation"][field]
    for field in ("cpf", "cns", "phone", "address", "birth_date"):
        document["patient"].pop(field, None)
    del document["care_plan"]
    del document["inference_result"]
    assert _errors(document) == []
