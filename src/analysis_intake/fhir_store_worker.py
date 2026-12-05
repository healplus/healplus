"""ML worker for the HAPI FHIR store (I-02/I-03).

Run with ``python -m src.analysis_intake.fhir_store_worker``. The worker reads ready analysis
Tasks from the internal FHIR server with the ``ml-platform`` service token, fetches the images
from private object storage, verifies their SHA-256, checks quality, runs the canonical analyzer
and writes **preliminary** results only:

* the segmentation mask as a ``Media`` stored in object storage;
* a ``DiagnosticReport`` and an ``Observation`` tagged ``origin=ml`` and ``review=pending``;
* a ``Provenance`` linking outputs to the source images and the model version;
* the Task completed with its outputs, in the same transaction.

The FHIR server rejects any attempt by this role to finalize a result or to read Patient data.
Logs carry Task ids and reason codes only, never clinical content or exception text.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import logging
import os
import re
import time
import uuid
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any, Callable, Protocol

import requests

LOG = logging.getLogger("heal.ml_worker")

CANONICAL = "https://heal.redisus.org.br/fhir"
TASK_CODE_SYSTEM = f"{CANONICAL}/CodeSystem/heal-task-code"
TASK_CODE = "heal-wound-image-analysis"
INPUT_IMAGE = "wound-image"
OUTPUT_REPORT = "analysis-report"
OUTPUT_MASK = "segmentation-mask"
ORIGIN_SYSTEM = f"{CANONICAL}/CodeSystem/heal-result-origin"
REVIEW_SYSTEM = f"{CANONICAL}/CodeSystem/heal-review-status"
SHA256_EXTENSION = f"{CANONICAL}/StructureDefinition/heal-sha256"
STORED_IMAGE_PROFILE = f"{CANONICAL}/StructureDefinition/heal-stored-image"
MODEL_SYSTEM = f"{CANONICAL}/NamingSystem/ml-model"
ATTEMPT_SYSTEM = f"{CANONICAL}/CodeSystem/heal-task-attempt"
UCUM = "http://unitsofmeasure.org"

_URN = re.compile(r"^urn:heal:object:([a-z0-9][a-z0-9.-]{1,61}[a-z0-9]):([a-z0-9-]{1,32}/[0-9a-f-]{36})$")
_SHA256 = re.compile(r"^[0-9a-f]{64}$")
_ID = re.compile(r"^[A-Za-z0-9.-]{1,64}$")
_DATA_URL = re.compile(r"^data:image/png;base64,([A-Za-z0-9+/=]+)$")

PRELIMINARY_NOTICE = (
    "Resultado preliminar gerado por algoritmo de apoio à decisão. Não constitui diagnóstico e "
    "requer revisão por profissional habilitado antes de qualquer uso clínico."
)


class StoreError(RuntimeError):
    """FHIR store failure; carries the HTTP status only."""

    def __init__(self, status: int):
        super().__init__(f"FHIR store returned HTTP {status}")
        self.status = status


class TaskFailure(Exception):
    """Ends a Task without retry; ``reason`` is a stable code safe to log and store."""

    def __init__(self, reason: str, *, rejected: bool = False):
        super().__init__(reason)
        self.reason = reason
        self.rejected = rejected


class FhirStore(Protocol):
    base: str

    def search_tasks(self, status: str, count: int, last_updated_before: str | None = None) -> list[dict]: ...
    def read(self, resource_type: str, resource_id: str) -> tuple[dict, str]: ...
    def update(self, resource: dict, etag: str) -> bool: ...
    def transaction(self, bundle: dict) -> dict: ...


class ObjectStore(Protocol):
    def get(self, bucket: str, key: str) -> bytes: ...
    def put(self, bucket: str, key: str, content: bytes, content_type: str, sha256: str) -> None: ...
    def delete(self, bucket: str, key: str) -> None: ...


class HttpFhirStore:
    """Internal FHIR client authenticated with the ml-platform service token."""

    def __init__(self, base_url: str, token: str, *, timeout: float = 30.0, session: requests.Session | None = None):
        if not base_url or not token:
            raise ValueError("FHIR base URL and ML service token are required")
        self.base = base_url.rstrip("/")
        self.session = session or requests.Session()
        self.session.headers.update(
            {
                "Authorization": f"Bearer {token}",
                "Accept": "application/fhir+json",
                "Content-Type": "application/fhir+json",
            }
        )
        self.timeout = timeout

    def search_tasks(self, status: str, count: int, last_updated_before: str | None = None) -> list[dict]:
        params = {"status": status, "code": f"{TASK_CODE_SYSTEM}|{TASK_CODE}", "_count": str(count), "_sort": "_lastUpdated"}
        if last_updated_before:
            params["_lastUpdated"] = f"lt{last_updated_before}"
        bundle = self._json("GET", f"{self.base}/Task", params=params)
        return [entry["resource"] for entry in bundle.get("entry", []) if entry.get("resource", {}).get("resourceType") == "Task"]

    def read(self, resource_type: str, resource_id: str) -> tuple[dict, str]:
        response = self._send("GET", f"{self.base}/{resource_type}/{resource_id}")
        return response.json(), response.headers.get("ETag", "")

    def update(self, resource: dict, etag: str) -> bool:
        response = self.session.request(
            "PUT",
            f"{self.base}/{resource['resourceType']}/{resource['id']}",
            json=resource,
            headers={"If-Match": etag},
            timeout=self.timeout,
            allow_redirects=False,
        )
        if response.status_code in (409, 412):
            return False
        if response.status_code not in (200, 201):
            raise StoreError(response.status_code)
        return True

    def transaction(self, bundle: dict) -> dict:
        return self._json("POST", self.base, json=bundle)

    def _json(self, method: str, url: str, **kwargs: Any) -> dict:
        return self._send(method, url, **kwargs).json()

    def _send(self, method: str, url: str, **kwargs: Any) -> requests.Response:
        response = self.session.request(method, url, timeout=self.timeout, allow_redirects=False, **kwargs)
        if response.status_code not in (200, 201):
            raise StoreError(response.status_code)
        return response


class S3ObjectStore:
    """S3-compatible private storage; boto3 is imported only where the worker actually runs."""

    def __init__(self, endpoint: str | None, region: str, *, path_style: bool = True):
        import boto3  # noqa: PLC0415 - optional dependency of the worker image
        from botocore.config import Config  # noqa: PLC0415

        self.client = boto3.client(
            "s3",
            endpoint_url=endpoint or None,
            region_name=region,
            config=Config(s3={"addressing_style": "path" if path_style else "auto"}, retries={"max_attempts": 3}),
        )

    def get(self, bucket: str, key: str) -> bytes:
        return self.client.get_object(Bucket=bucket, Key=key)["Body"].read()

    def put(self, bucket: str, key: str, content: bytes, content_type: str, sha256: str) -> None:
        self.client.put_object(Bucket=bucket, Key=key, Body=content, ContentType=content_type, Metadata={"sha256": sha256})

    def delete(self, bucket: str, key: str) -> None:
        self.client.delete_object(Bucket=bucket, Key=key)


@dataclass(frozen=True)
class SourceImage:
    media_id: str
    content: bytes
    content_type: str
    sha256: str
    created: str


def parse_object_urn(urn: str) -> tuple[str, str]:
    match = _URN.fullmatch(urn or "")
    if not match:
        raise TaskFailure("invalid_image_location")
    return match.group(1), match.group(2)


def _now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def _ml_meta() -> dict:
    return {
        "tag": [
            {"system": ORIGIN_SYSTEM, "code": "ml"},
            {"system": REVIEW_SYSTEM, "code": "pending"},
        ]
    }


def _reference_id(reference: str, expected_type: str) -> str:
    prefix = f"{expected_type}/"
    if not isinstance(reference, str) or not reference.startswith(prefix) or not _ID.fullmatch(reference[len(prefix):]):
        raise TaskFailure("invalid_reference")
    return reference[len(prefix):]


def _attempt(task: dict) -> int:
    for coding in task.get("businessStatus", {}).get("coding", []):
        if coding.get("system") == ATTEMPT_SYSTEM and str(coding.get("code", "")).isdigit():
            return int(coding["code"])
    return 0


def _with_status(task: dict, status: str, *, reason: str | None = None, attempt: int | None = None) -> dict:
    updated = dict(task)
    updated["status"] = status
    updated["lastModified"] = _now()
    if attempt is not None:
        updated["businessStatus"] = {"coding": [{"system": ATTEMPT_SYSTEM, "code": str(attempt)}]}
    if reason:
        updated["statusReason"] = {"text": reason}
    else:
        updated.pop("statusReason", None)
    return updated


def mask_png(result: dict) -> bytes | None:
    visual = (result.get("visuals") or {}).get("segmentation") or {}
    match = _DATA_URL.fullmatch(visual.get("data_url") or "")
    return base64.b64decode(match.group(1), validate=True) if match else None


def build_result_bundle(
    task: dict,
    task_etag: str,
    images: list[SourceImage],
    analyses: list[dict],
    masks: list[tuple[str, str, bytes, str] | None],
    *,
    model_version: str,
    store_base: str,
) -> dict:
    """Transaction that writes the preliminary outputs and completes the Task atomically.

    ``masks`` holds, per image, ``(bucket, key, png_bytes, sha256)`` or ``None``.
    """

    patient = task["for"]["reference"]
    encounter = task.get("encounter")
    now = _now()
    entries: list[dict] = []
    outputs: list[dict] = []
    targets: list[dict] = []

    report_url = f"urn:uuid:{uuid.uuid4()}"
    observation_urls: list[str] = []
    media_links: list[dict] = []

    for image, analysis, mask in zip(images, analyses, masks, strict=True):
        if mask is not None:
            bucket, key, png, digest = mask
            mask_url = f"urn:uuid:{uuid.uuid4()}"
            mask_media = {
                "resourceType": "Media",
                "meta": {"profile": [STORED_IMAGE_PROFILE], **_ml_meta()},
                "extension": [{"url": SHA256_EXTENSION, "valueString": digest}],
                "status": "completed",
                "partOf": [{"reference": f"Media/{image.media_id}"}],
                "subject": {"reference": patient},
                "createdDateTime": image.created,
                "content": {
                    "contentType": "image/png",
                    "url": f"urn:heal:object:{bucket}:{key}",
                    "size": len(png),
                    "hash": base64.b64encode(hashlib.sha1(png).digest()).decode("ascii"),
                    "title": "Mapa de segmentação (preliminar)",
                },
            }
            if encounter:
                mask_media["encounter"] = encounter
            entries.append({"fullUrl": mask_url, "resource": mask_media, "request": {"method": "POST", "url": "Media"}})
            outputs.append(
                {
                    "type": {"coding": [{"system": TASK_CODE_SYSTEM, "code": OUTPUT_MASK}]},
                    "valueReference": {"reference": mask_url},
                }
            )
            media_links.append({"comment": "Mapa de segmentação", "link": {"reference": mask_url}})
            targets.append({"reference": mask_url})

        observation_url = f"urn:uuid:{uuid.uuid4()}"
        components = [
            {
                "code": {"text": f"Tecido: {tissue['name']}"},
                "valueQuantity": {"value": round(float(tissue["percentage"]), 2), "unit": "%", "system": UCUM, "code": "%"},
            }
            for tissue in analysis.get("tissues", [])
        ]
        components.append(
            {
                "code": {"text": "Área segmentada em pixels (sem escala física)"},
                "valueInteger": int(analysis.get("wound_area_px", 0)),
            }
        )
        observation = {
            "resourceType": "Observation",
            "meta": _ml_meta(),
            "status": "preliminary",
            "code": {"text": "Composição tecidual da ferida estimada por algoritmo"},
            "subject": {"reference": patient},
            "effectiveDateTime": image.created,
            "issued": now,
            "derivedFrom": [{"reference": f"Media/{image.media_id}"}],
            "component": components,
            "note": [{"text": PRELIMINARY_NOTICE}],
        }
        if encounter:
            observation["encounter"] = encounter
        entries.append({"fullUrl": observation_url, "resource": observation, "request": {"method": "POST", "url": "Observation"}})
        observation_urls.append(observation_url)
        targets.append({"reference": observation_url})

    report = {
        "resourceType": "DiagnosticReport",
        "meta": _ml_meta(),
        "status": "preliminary",
        "code": {"coding": [{"system": TASK_CODE_SYSTEM, "code": OUTPUT_REPORT}], "text": "Análise automatizada de imagem de ferida"},
        "subject": {"reference": patient},
        "effectiveDateTime": images[0].created,
        "issued": now,
        "result": [{"reference": url} for url in observation_urls],
        "media": [{"link": {"reference": f"Media/{image.media_id}"}} for image in images] + media_links,
        "conclusion": PRELIMINARY_NOTICE,
    }
    if encounter:
        report["encounter"] = encounter
    entries.append({"fullUrl": report_url, "resource": report, "request": {"method": "POST", "url": "DiagnosticReport"}})
    targets.append({"reference": report_url})
    outputs.insert(
        0,
        {
            "type": {"coding": [{"system": TASK_CODE_SYSTEM, "code": OUTPUT_REPORT}]},
            "valueReference": {"reference": report_url},
        },
    )

    provenance = {
        "resourceType": "Provenance",
        "target": targets,
        "recorded": now,
        "activity": {"coding": [{"system": "http://terminology.hl7.org/CodeSystem/v3-DataOperation", "code": "CREATE"}]},
        "agent": [
            {
                "type": {
                    "coding": [{"system": "http://terminology.hl7.org/CodeSystem/provenance-participant-type", "code": "performer"}]
                },
                "who": {"identifier": {"system": MODEL_SYSTEM, "value": model_version}, "display": "Heal+ ML"},
            }
        ],
        "entity": [{"role": "source", "what": {"reference": f"Media/{image.media_id}"}} for image in images]
        + [{"role": "source", "what": {"reference": f"Task/{task['id']}"}}],
    }
    entries.append({"fullUrl": f"urn:uuid:{uuid.uuid4()}", "resource": provenance, "request": {"method": "POST", "url": "Provenance"}})

    completed = _with_status(task, "completed")
    completed["output"] = outputs
    entries.append(
        {
            "fullUrl": f"{store_base.rstrip('/')}/Task/{task['id']}",
            "resource": completed,
            "request": {"method": "PUT", "url": f"Task/{task['id']}", "ifMatch": task_etag},
        }
    )
    return {"resourceType": "Bundle", "type": "transaction", "entry": entries}


class FhirStoreWorker:
    def __init__(
        self,
        store: FhirStore,
        objects: ObjectStore,
        *,
        mask_bucket: str,
        analyze: Callable[[SourceImage, dict], dict],
        assess: Callable[[SourceImage], str],
        model_version: str,
        max_attempts: int = 3,
        stale_after_seconds: int = 900,
    ):
        self.store = store
        self.objects = objects
        self.mask_bucket = mask_bucket
        self.analyze = analyze
        self.assess = assess
        self.model_version = model_version
        self.max_attempts = max_attempts
        self.stale_after_seconds = stale_after_seconds

    def requeue_stale(self) -> int:
        """Tasks left in progress by a crashed worker go back to ready (or fail after max attempts)."""

        cutoff = datetime.fromtimestamp(time.time() - self.stale_after_seconds, timezone.utc)
        requeued = 0
        for task in self.store.search_tasks("in-progress", 20, cutoff.isoformat(timespec="seconds").replace("+00:00", "Z")):
            current, etag = self.store.read("Task", task["id"])
            if current.get("status") != "in-progress":
                continue
            if _attempt(current) >= self.max_attempts:
                self.store.update(_with_status(current, "failed", reason="max_attempts_exceeded"), etag)
            elif self.store.update(_with_status(current, "ready"), etag):
                requeued += 1
        return requeued

    def run_once(self) -> bool:
        tasks = self.store.search_tasks("ready", 1)
        if not tasks:
            return False
        task, etag = self.store.read("Task", tasks[0]["id"])
        if task.get("status") != "ready":
            return True
        claimed = _with_status(task, "in-progress", attempt=_attempt(task) + 1)
        if not self.store.update(claimed, etag):
            return True  # Another worker claimed it first.
        task, etag = self.store.read("Task", task["id"])
        written: list[tuple[str, str]] = []
        try:
            images = self._images(task)
            for image in images:
                if self.assess(image) == "rejected":
                    raise TaskFailure("image_quality_rejected", rejected=True)
            analyses = [self.analyze(image, task) for image in images]
            masks: list[tuple[str, str, bytes, str] | None] = []
            for analysis in analyses:
                png = mask_png(analysis)
                if png is None:
                    masks.append(None)
                    continue
                key = f"segmentation-masks/{uuid.uuid4()}"
                digest = hashlib.sha256(png).hexdigest()
                self.objects.put(self.mask_bucket, key, png, "image/png", digest)
                written.append((self.mask_bucket, key))
                masks.append((self.mask_bucket, key, png, digest))
            bundle = build_result_bundle(
                task, etag, images, analyses, masks, model_version=self.model_version, store_base=self.store.base
            )
            self.store.transaction(bundle)
            LOG.info("Task %s completed with preliminary results", task["id"])
        except TaskFailure as failure:
            self._cleanup(written)
            self._finish(task["id"], "rejected" if failure.rejected else "failed", failure.reason)
        except StoreError as error:
            self._cleanup(written)
            # Leave the Task in progress: requeue_stale retries it after the lease expires.
            LOG.warning("Task %s not completed: FHIR store HTTP %s", task["id"], error.status)
        except Exception:  # noqa: BLE001 - never log analyzer exceptions, they may embed clinical data
            self._cleanup(written)
            self._finish(task["id"], "failed", "analysis_error")
        return True

    def _images(self, task: dict) -> list[SourceImage]:
        images: list[SourceImage] = []
        for item in task.get("input", []):
            codes = {c.get("code") for c in item.get("type", {}).get("coding", []) if c.get("system") == TASK_CODE_SYSTEM}
            if INPUT_IMAGE not in codes:
                continue
            media_id = _reference_id(item.get("valueReference", {}).get("reference"), "Media")
            media, _ = self.store.read("Media", media_id)
            digest = next(
                (ext.get("valueString") for ext in media.get("extension", []) if ext.get("url") == SHA256_EXTENSION), None
            )
            if not digest or not _SHA256.fullmatch(digest):
                raise TaskFailure("image_digest_missing")
            content = media.get("content", {})
            bucket, key = parse_object_urn(content.get("url"))
            payload = self.objects.get(bucket, key)
            if hashlib.sha256(payload).hexdigest() != digest:
                raise TaskFailure("image_integrity_failed")
            images.append(
                SourceImage(media_id, payload, content.get("contentType", ""), digest, media.get("createdDateTime", _now()))
            )
        if not images:
            raise TaskFailure("no_images")
        return images

    def _finish(self, task_id: str, status: str, reason: str) -> None:
        try:
            current, etag = self.store.read("Task", task_id)
            self.store.update(_with_status(current, status, reason=reason), etag)
            LOG.info("Task %s %s (%s)", task_id, status, reason)
        except StoreError as error:
            LOG.warning("Task %s status not updated: FHIR store HTTP %s", task_id, error.status)

    def _cleanup(self, written: list[tuple[str, str]]) -> None:
        for bucket, key in written:
            try:
                self.objects.delete(bucket, key)
            except Exception:  # noqa: BLE001 - orphan masks are unreachable without a Media
                LOG.warning("Orphan mask object left for cleanup")


def default_assess(image: SourceImage) -> str:
    from src.image_quality.assessment import assess_image  # noqa: PLC0415
    from src.image_quality.decoder import decode_attachment  # noqa: PLC0415

    decoded = decode_attachment({"contentType": image.content_type, "data": base64.b64encode(image.content).decode("ascii")})
    return assess_image(decoded).status


def default_analyze() -> Callable[[SourceImage, dict], dict]:
    from .worker import HealAnalyzer  # noqa: PLC0415

    analyzer = HealAnalyzer()

    def analyze(image: SourceImage, task: dict) -> dict:
        record = {"id": task["id"], "patient_ref": task["for"]["reference"]}
        return analyzer(
            {"content_type": image.content_type, "content": image.content, "sha256": image.sha256}, record
        )

    return analyze


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--once", action="store_true", help="Process at most one Task and exit")
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
    worker = FhirStoreWorker(
        HttpFhirStore(os.environ.get("HEAL_FHIR_INTERNAL_BASE_URL", ""), os.environ.get("HEAL_ML_SERVICE_TOKEN", "")),
        S3ObjectStore(
            os.environ.get("HEAL_STORAGE_ENDPOINT"),
            os.environ.get("HEAL_STORAGE_REGION", "us-east-1"),
            path_style=os.environ.get("HEAL_STORAGE_PATH_STYLE", "true").lower() == "true",
        ),
        mask_bucket=os.environ.get("HEAL_STORAGE_BUCKET", "heal-clinical-images"),
        analyze=default_analyze(),
        assess=default_assess,
        model_version=os.environ.get("HEAL_ML_MODEL_VERSION", "heal-canonical-analyzer"),
    )
    while True:
        try:
            worker.requeue_stale()
            processed = worker.run_once()
        except (StoreError, requests.RequestException):
            if args.once:
                raise SystemExit("FHIR store unavailable") from None
            processed = False
        if args.once:
            return
        if not processed:
            time.sleep(2)


if __name__ == "__main__":
    main()
