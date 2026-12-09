"""Client of the Java wound case export: error translation, no redirects, no secrets in errors."""

from __future__ import annotations

import json
import threading
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest

from src.interoperability.fhir_r4.java_case_export import (
    JavaCaseExportUnavailable,
    JavaClinicalCaseExport,
    build_case_export_service,
)

TOKEN = "clinical-core-token-0123456789abcdefghij"


class _Stub:
    def __init__(self):
        self.status = 200
        self.body: dict = {}
        self.headers: dict = {}
        self.requests: list[dict] = []


@pytest.fixture()
def stub():
    state = _Stub()

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):  # noqa: N802 - http.server API
            length = int(self.headers.get("Content-Length") or 0)
            state.requests.append(
                {
                    "path": self.path,
                    "authorization": self.headers.get("Authorization"),
                    "body": json.loads(self.rfile.read(length) or b"{}"),
                }
            )
            payload = json.dumps(state.body).encode()
            self.send_response(state.status)
            for key, value in state.headers.items():
                self.send_header(key, value)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    state.url = f"http://127.0.0.1:{server.server_address[1]}"
    yield state
    server.shutdown()


def test_sends_timeline_and_returns_export(stub):
    stub.body = {"contract_version": "2026-12-09", "bundle": {"resourceType": "Bundle", "type": "collection"}}
    client = JavaClinicalCaseExport(stub.url, TOKEN)
    captured = datetime(2026, 11, 15, 10, 0, tzinfo=timezone(timedelta(hours=-3)))

    export = client.export_case(
        {"lesion": {"id": "lesion-1"}, "evaluations": [{"id": "e 1", "evaluation_date": captured}]},
        evaluation_id="e 1",
        bundle_type="transaction",
    )

    assert export["contract_version"] == "2026-12-09"
    request = stub.requests[0]
    assert request["path"] == "/internal/clinical-cases/fhir-export?bundleType=transaction&evaluationId=e%201"
    assert request["authorization"] == f"Bearer {TOKEN}"
    assert request["body"]["evaluations"][0]["evaluation_date"] == "2026-11-15T10:00:00-03:00"


def test_naive_stored_timestamps_get_the_process_offset(stub):
    stub.body = {"bundle": {"resourceType": "Bundle"}}
    stored = "2026-12-09T03:13:12.173649"
    expected = datetime.fromisoformat(stored).astimezone().isoformat()

    JavaClinicalCaseExport(stub.url, TOKEN).export_case(
        {
            "lesion": {"opened_at": stored},
            "evaluations": [
                {
                    "created_at": stored,
                    "evaluation_date": "2026-04-19",
                    "clinical_description": stored,
                    "inference_result": {"generated_at": "2026-12-09T03:13:12-03:00"},
                }
            ],
        }
    )

    sent = stub.requests[0]["body"]
    evaluation = sent["evaluations"][0]
    assert sent["lesion"]["opened_at"] == expected
    assert evaluation["created_at"] == expected
    assert evaluation["evaluation_date"] == "2026-04-19"
    assert evaluation["clinical_description"] == stored, "free text is never rewritten"
    assert evaluation["inference_result"]["generated_at"] == "2026-12-09T03:13:12-03:00"


@pytest.mark.parametrize(
    ("reason", "expected"),
    [
        ("evaluation_missing", "fhir_export_requires_at_least_one_evaluation"),
        ("evaluation_not_in_case", "fhir_export_evaluation_not_found_for_case"),
    ],
)
def test_lookup_reasons_keep_the_route_contract(stub, reason, expected):
    stub.status = 422
    stub.body = {"error": reason, "detail": "..."}

    with pytest.raises(LookupError, match=expected):
        JavaClinicalCaseExport(stub.url, TOKEN).export_case({"lesion": {}})


def test_invalid_input_becomes_value_error_with_service_detail(stub):
    stub.status = 422
    stub.body = {"error": "datetime_without_offset", "detail": "O campo evaluation_date precisa informar o fuso horário."}

    with pytest.raises(ValueError, match="fuso"):
        JavaClinicalCaseExport(stub.url, TOKEN).export_case({"lesion": {}})


@pytest.mark.parametrize("status", [401, 500, 503])
def test_service_failures_are_unavailable_without_echoing_the_token(stub, status):
    stub.status = status
    stub.body = {"error": "x"}

    with pytest.raises(JavaCaseExportUnavailable) as raised:
        JavaClinicalCaseExport(stub.url, TOKEN).export_case({"lesion": {}})

    assert TOKEN not in str(raised.value)


def test_redirects_are_not_followed(stub):
    stub.status = 307
    stub.headers = {"Location": "https://attacker.invalid/steal"}

    with pytest.raises(JavaCaseExportUnavailable):
        JavaClinicalCaseExport(stub.url, TOKEN).export_case({"lesion": {}})

    assert len(stub.requests) == 1


def test_unreachable_service_is_unavailable():
    with pytest.raises(JavaCaseExportUnavailable):
        JavaClinicalCaseExport("http://127.0.0.1:9", TOKEN, timeout=2).export_case({"lesion": {}})


@pytest.mark.parametrize(
    ("url", "token"),
    [
        ("ftp://jobs.internal", TOKEN),
        ("http://user:pass@jobs.internal", TOKEN),
        ("http://jobs.internal?x=1", TOKEN),
        ("http://jobs.internal", "short"),
    ],
)
def test_configuration_is_validated(url, token):
    with pytest.raises(ValueError):
        JavaClinicalCaseExport(url, token)


def test_factory_uses_java_only_when_configured(monkeypatch):
    monkeypatch.delenv("HEAL_CLINICAL_CASES_URL", raising=False)
    from src.interoperability.fhir_r4.case_export import ClinicalCaseFHIRExportService

    assert isinstance(build_case_export_service(), ClinicalCaseFHIRExportService)

    monkeypatch.setenv("HEAL_CLINICAL_CASES_URL", "http://heal-internal-jobs:8090")
    monkeypatch.setenv("HEAL_CLINICAL_CORE_TOKEN", TOKEN)
    assert isinstance(build_case_export_service(), JavaClinicalCaseExport)

    monkeypatch.setenv("HEAL_CLINICAL_CORE_TOKEN", "")
    with pytest.raises(ValueError):
        build_case_export_service()
