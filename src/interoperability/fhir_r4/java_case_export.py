"""Client of the Java wound case export (services/interop, heal-internal-jobs).

The Java service is the reference implementation of the wound case contract. This module only
serializes the timeline the clinical core already authorized for the user and translates the
service's reason codes into the errors the clinical API already handles.
"""

from __future__ import annotations

import json
import os
import re
from collections.abc import Mapping
from datetime import date, datetime
from typing import Any
from urllib.error import HTTPError
from urllib.parse import quote, urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

_TOKEN = re.compile(r"[A-Za-z0-9_\-.~+/=]{32,512}")
_MAX_RESPONSE_BYTES = 64 * 1024 * 1024
_NAIVE_DATETIME = re.compile(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d{1,6})?)?")
_LOOKUP_REASONS = {
    "evaluation_missing": "fhir_export_requires_at_least_one_evaluation",
    "evaluation_not_in_case": "fhir_export_evaluation_not_found_for_case",
}


class JavaCaseExportUnavailable(RuntimeError):
    """The Java service did not answer usefully; the caller should retry later."""


class _NoRedirects(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def _with_offset(moment: datetime) -> str:
    # The database writes datetime.now() (process-local wall time without offset). FHIR R4
    # requires an offset whenever a time is present, and this process is the only party that
    # knows which zone that wall time was in.
    return (moment if moment.tzinfo else moment.astimezone()).isoformat()


def _timestamp(key: str, value: str) -> str:
    if not (key.endswith("_at") or key.endswith("_date")) or not _NAIVE_DATETIME.fullmatch(value):
        return value
    try:
        return _with_offset(datetime.fromisoformat(value))
    except ValueError:
        return value


def _jsonable(value: Any, key: str = "") -> Any:
    if hasattr(value, "to_dict"):
        value = value.to_dict()
    if isinstance(value, Mapping):
        return {str(name): _jsonable(item, str(name)) for name, item in value.items()}
    if isinstance(value, (list, tuple)):
        return [_jsonable(item) for item in value]
    if isinstance(value, datetime):
        return _with_offset(value)
    if isinstance(value, date):
        return value.isoformat()
    if isinstance(value, str):
        return _timestamp(key, value)
    if value is None or isinstance(value, (int, float, bool)):
        return value
    return str(value)


class JavaClinicalCaseExport:
    """Same interface as ``ClinicalCaseFHIRExportService.export_case``."""

    def __init__(self, base_url: str, token: str, *, timeout: float = 60.0):
        parts = urlsplit(base_url)
        if parts.scheme not in {"http", "https"} or not parts.hostname:
            raise ValueError("HEAL_CLINICAL_CASES_URL deve ser uma URL http(s) do serviço interno.")
        if parts.username or parts.password or parts.query or parts.fragment:
            raise ValueError("HEAL_CLINICAL_CASES_URL não pode conter credenciais, query ou fragmento.")
        if not _TOKEN.fullmatch(token or ""):
            raise ValueError("Configure HEAL_CLINICAL_CORE_TOKEN com o token de serviço clinical-core.")
        self._endpoint = base_url.rstrip("/") + "/internal/clinical-cases/fhir-export"
        self._authorization = f"Bearer {token}"
        self._timeout = timeout
        self._opener = build_opener(ProxyHandler({}), _NoRedirects())

    @classmethod
    def from_environment(cls) -> "JavaClinicalCaseExport | None":
        base_url = os.getenv("HEAL_CLINICAL_CASES_URL", "").strip()
        if not base_url:
            return None
        return cls(base_url, os.getenv("HEAL_CLINICAL_CORE_TOKEN", "").strip())

    def export_case(
        self,
        raw_timeline: Mapping[str, Any],
        *,
        evaluation_id: str | None = None,
        bundle_type: str = "collection",
    ) -> dict[str, Any]:
        query = {"bundleType": bundle_type}
        if evaluation_id:
            query["evaluationId"] = evaluation_id
        body = json.dumps(_jsonable(raw_timeline), ensure_ascii=False).encode("utf-8")
        request = Request(
            f"{self._endpoint}?{urlencode(query, quote_via=quote)}",
            data=body,
            headers={
                "Authorization": self._authorization,
                "Content-Type": "application/json",
                "Accept": "application/json",
            },
            method="POST",
        )
        try:
            with self._opener.open(request, timeout=self._timeout) as response:
                payload = response.read(_MAX_RESPONSE_BYTES + 1)
        except HTTPError as error:
            reason, detail = self._problem(error)
            error.close()
            if reason in _LOOKUP_REASONS:
                raise LookupError(_LOOKUP_REASONS[reason]) from None
            if error.code in {400, 413, 422}:
                raise ValueError(detail or reason or "fhir_export_invalid_request") from None
            raise JavaCaseExportUnavailable("fhir_export_service_unavailable") from None
        except OSError:
            raise JavaCaseExportUnavailable("fhir_export_service_unavailable") from None
        if len(payload) > _MAX_RESPONSE_BYTES:
            raise JavaCaseExportUnavailable("fhir_export_response_too_large")
        try:
            export = json.loads(payload)
            if export["bundle"]["resourceType"] != "Bundle":
                raise ValueError
        except (ValueError, TypeError, KeyError):
            raise JavaCaseExportUnavailable("fhir_export_invalid_response") from None
        return export

    @staticmethod
    def _problem(error: HTTPError) -> tuple[str | None, str | None]:
        try:
            problem = json.loads(error.read(64 * 1024))
            return str(problem.get("error") or "") or None, str(problem.get("detail") or "") or None
        except (ValueError, TypeError, AttributeError, OSError):
            return None, None


def build_case_export_service():
    """Java service when configured (reference contract); otherwise the legacy Python mapper."""

    java = JavaClinicalCaseExport.from_environment()
    if java is not None:
        return java
    from .case_export import ClinicalCaseFHIRExportService

    return ClinicalCaseFHIRExportService()
