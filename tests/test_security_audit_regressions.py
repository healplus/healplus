"""Regressions for the security audit of the Python clinical backend (synthetic data only)."""

from __future__ import annotations

import logging
import re
import sys
import types

import pytest

SYNTHETIC_KEY = "AIzaSyntheticKeyThatMustNeverBeLogged0000"


@pytest.fixture
def secured_app(tmp_path, monkeypatch):
    monkeypatch.setenv("REDISUS_DB_PATH", str(tmp_path / "audit.db"))
    monkeypatch.setenv("CLINICAL_API_REQUIRE_AUTH", "1")

    from apps.heal_plus.api.app import create_app

    app = create_app()
    app.config["TESTING"] = True
    roles = {"nurse-token": "nurse", "plain-token": None}

    def verifier(token):
        user = {"uid": f"user-{token}"}
        if roles.get(token):
            user["role"] = roles[token]
        return user

    app.config["REDISUS_AUTH_VERIFIER"] = verifier
    return app


def _auth(token):
    return {"Authorization": f"Bearer {token}"}


def test_pdf_generation_requires_a_clinical_role(secured_app):
    latex = {"latex_code": r"\documentclass{article}\begin{document}\write18{id}\end{document}"}
    with secured_app.test_client() as client:
        denied = client.post("/api/v1/generate-pdf", json=latex, headers=_auth("plain-token"))
        allowed = client.post("/api/v1/generate-pdf", json=latex, headers=_auth("nurse-token"))

    assert denied.status_code == 403
    # A clinical role reaches validation, which still blocks the command.
    assert allowed.status_code == 400


def test_patient_list_does_not_leak_internal_errors(secured_app, monkeypatch):
    database = secured_app.extensions["redisus_db"]

    def failing_list():
        raise RuntimeError("sqlite path C:/clinic/redisus.db and patient Maria Sintetica")

    monkeypatch.setattr(database, "list_patients", failing_list)
    with secured_app.test_client() as client:
        unauthenticated = client.get("/api/v1/patients")
        failed = client.get("/api/v1/patients", headers=_auth("nurse-token"))

    assert unauthenticated.status_code == 401
    assert failed.status_code == 503
    assert failed.get_json() == {"patients": [], "error": "patients_unavailable"}
    assert "Maria" not in failed.get_data(as_text=True)


def test_gemini_failures_never_log_the_key_or_provider_message(monkeypatch, caplog):
    from apps.heal_plus.api.routes import integration

    fake = types.ModuleType("google.generativeai")

    def configure(api_key):
        raise RuntimeError(f"provider echoed prompt: ferida sacral, key={api_key}")

    fake.configure = configure
    google = types.ModuleType("google")
    google.generativeai = fake
    monkeypatch.setitem(sys.modules, "google", google)
    monkeypatch.setitem(sys.modules, "google.generativeai", fake)

    with caplog.at_level(logging.DEBUG):
        assert integration._call_gemini_with_key(SYNTHETIC_KEY, "prompt clínico", "sistema") is None

    logged = caplog.text
    assert "RuntimeError" in logged
    assert SYNTHETIC_KEY[:8] not in logged
    assert "ferida sacral" not in logged


@pytest.mark.parametrize("template_name", ["DASHBOARD_HTML", "PATIENTS_HTML", "ALERTS_HTML"])
def test_legacy_dashboard_templates_escape_untrusted_values(template_name):
    from src.dashboard import clinical_dashboard

    template = getattr(clinical_dashboard, template_name)
    assert "function escapeHtml(value)" in template
    assert "String(value ?? '')" in template

    # Patient, alert and queue fields must never be interpolated raw into HTML or CSS classes.
    raw = re.findall(r"\$\{\s*(?:p|a|item|event|summary)\.[^}]*\}", template)
    # Only ternaries that emit fixed literals (e.g. `selected`, `sim`/`não`) may stay raw.
    literal_ternary = re.compile(r"\?\s*'[^']*'\s*:\s*'[^']*'\s*\}$")
    assert [expr for expr in raw if not literal_ternary.search(expr)] == []
    assert "sev-${a.severity}" not in template
    assert "badge-${p.metadata" not in template
