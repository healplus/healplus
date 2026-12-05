"""Local transport to the Java FHIR intake mapper; patient resolution stays with the caller."""

from collections.abc import Callable
import json
import os
import re
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

from src.analysis_intake.fhir import ID, validate_resource
from src.image_quality.decoder import ImageInputError

_MAX_BUNDLE_BYTES = 30 * 1024 * 1024
_UNAVAILABLE = "Validação FHIR Java indisponível; tente novamente com a mesma Idempotency-Key."
_REJECTIONS = {
    400: "JSON inválido ou com propriedades duplicadas.",
    413: "O lote deve ter no máximo 28 MiB.",
    415: "Envie JPEG inline em Media.content.data, sem URL.",
    422: "Confira os recursos, as referências locais e a data de captura no lote FHIR R4.",
    429: "Recepção ocupada; tente novamente em instantes.",
}


class _NoRedirects(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class JavaFhirIntake:
    def __init__(self, port: int, token: str):
        if not 1 <= port <= 65535 or not re.fullmatch(r"[A-Za-z0-9_-]{32,128}", token):
            raise ValueError("Configure HEAL_FHIR_JAVA_PORT e HEAL_FHIR_JAVA_TOKEN para o serviço interno.")
        self._endpoint = f"http://127.0.0.1:{port}/internal/fhir-intake/prepare"
        self._authorization = f"Bearer {token}"
        self._opener = build_opener(ProxyHandler({}), _NoRedirects())

    @classmethod
    def from_environment(cls) -> "JavaFhirIntake | None":
        port = os.getenv("HEAL_FHIR_JAVA_PORT")
        token = os.getenv("HEAL_FHIR_JAVA_TOKEN", "")
        if port is None and not token:
            return None
        if not port or not re.fullmatch(r"[0-9]{1,5}", port):
            raise ValueError("Configure uma porta válida em HEAL_FHIR_JAVA_PORT para o serviço interno.")
        return cls(int(port), token)

    def prepare(self, raw: bytes, resolve_patient: Callable[[str], dict]) -> dict:
        request = Request(
            self._endpoint,
            data=raw,
            headers={
                "Authorization": self._authorization,
                "Content-Type": "application/fhir+json",
                "Accept": "application/fhir+json",
            },
        )
        try:
            with self._opener.open(request, timeout=30) as response:
                if response.status != 200 or response.headers.get_content_type() != "application/fhir+json":
                    raise ImageInputError(_UNAVAILABLE, 503)
                body = response.read(_MAX_BUNDLE_BYTES + 1)
        except HTTPError as error:
            error.close()
            if error.code in _REJECTIONS:
                raise ImageInputError(_REJECTIONS[error.code], error.code) from None
            raise ImageInputError(_UNAVAILABLE, 503) from None
        except OSError:
            raise ImageInputError(_UNAVAILABLE, 503) from None
        if len(body) > _MAX_BUNDLE_BYTES:
            raise ImageInputError(_UNAVAILABLE, 503)
        try:
            bundle = json.loads(body)
            if bundle["resourceType"] != "Bundle" or bundle["type"] != "collection" or len(bundle["entry"]) < 2:
                raise ValueError
            stub = bundle["entry"][0]["resource"]
            patient_id = stub["id"]
            if stub != {"resourceType": "Patient", "id": patient_id} or not ID.fullmatch(patient_id):
                raise ValueError
        except (ValueError, TypeError, KeyError, IndexError, RecursionError):
            raise ImageInputError(_UNAVAILABLE, 503) from None

        patient = resolve_patient(patient_id)
        if patient.get("resourceType") != "Patient" or patient.get("id") != patient_id:
            raise ImageInputError("Paciente indisponível para este usuário.", 404)
        validate_resource(patient)
        bundle["entry"][0]["resource"] = patient
        return bundle
