"""Contract tests for the HAPI-backed ML worker (I-02/I-03) using in-memory fakes."""

from __future__ import annotations

import base64
import copy
import hashlib

import pytest

from src.analysis_intake import fhir_store_worker as w

IMAGE = b"\xff\xd8\xff\xe0fake-jpeg-bytes"
MASK = b"\x89PNG\r\n\x1a\nfake-png"
KEY = "wound-images/0b0f5a8e-3f1c-4a52-9d1a-2f6b0b2f1c11"


class FakeStore:
    base = "http://fhir.internal/fhir"

    def __init__(self):
        self.resources: dict[str, dict] = {}
        self.versions: dict[str, int] = {}
        self.transactions: list[dict] = []
        self.fail_transaction = False
        self.conflict_next_update = False

    def add(self, resource: dict):
        ref = f"{resource['resourceType']}/{resource['id']}"
        self.resources[ref] = copy.deepcopy(resource)
        self.versions[ref] = 1

    def search_tasks(self, status, count, last_updated_before=None):
        return [copy.deepcopy(r) for k, r in self.resources.items() if k.startswith("Task/") and r["status"] == status][:count]

    def read(self, resource_type, resource_id):
        ref = f"{resource_type}/{resource_id}"
        if ref not in self.resources:
            raise w.StoreError(404)
        return copy.deepcopy(self.resources[ref]), f'W/"{self.versions[ref]}"'

    def update(self, resource, etag):
        ref = f"{resource['resourceType']}/{resource['id']}"
        if self.conflict_next_update or etag != f'W/"{self.versions[ref]}"':
            self.conflict_next_update = False
            return False
        self.resources[ref] = copy.deepcopy(resource)
        self.versions[ref] += 1
        return True

    def transaction(self, bundle):
        if self.fail_transaction:
            raise w.StoreError(422)
        self.transactions.append(bundle)
        for entry in bundle["entry"]:
            if entry["request"]["method"] == "PUT":
                ref = entry["request"]["url"]
                assert entry["request"]["ifMatch"] == f'W/"{self.versions[ref]}"'
                self.resources[ref] = copy.deepcopy(entry["resource"])
                self.versions[ref] += 1
        return {"resourceType": "Bundle", "type": "transaction-response"}


class FakeObjects:
    def __init__(self):
        self.objects: dict[tuple[str, str], bytes] = {("heal-clinical-images", KEY): IMAGE}
        self.deleted: list[tuple[str, str]] = []

    def get(self, bucket, key):
        return self.objects[(bucket, key)]

    def put(self, bucket, key, content, content_type, sha256):
        assert hashlib.sha256(content).hexdigest() == sha256
        self.objects[(bucket, key)] = content

    def delete(self, bucket, key):
        self.deleted.append((bucket, key))
        self.objects.pop((bucket, key), None)


def analysis(_image, _task):
    return {
        "tissues": [{"name": "Granulação", "percentage": 62.5}, {"name": "Esfacelo", "percentage": 37.5}],
        "wound_area_px": 1234,
        "visuals": {"segmentation": {"data_url": "data:image/png;base64," + base64.b64encode(MASK).decode()}},
    }


@pytest.fixture
def setup():
    store, objects = FakeStore(), FakeObjects()
    store.add(
        {
            "resourceType": "Task",
            "id": "t1",
            "status": "ready",
            "intent": "order",
            "code": {"coding": [{"system": w.TASK_CODE_SYSTEM, "code": w.TASK_CODE}]},
            "for": {"reference": "Patient/p1"},
            "encounter": {"reference": "Encounter/e1"},
            "authoredOn": "2026-03-01T10:00:00-03:00",
            "input": [
                {
                    "type": {"coding": [{"system": w.TASK_CODE_SYSTEM, "code": w.INPUT_IMAGE}]},
                    "valueReference": {"reference": "Media/m1"},
                }
            ],
        }
    )
    store.add(
        {
            "resourceType": "Media",
            "id": "m1",
            "status": "completed",
            "extension": [{"url": w.SHA256_EXTENSION, "valueString": hashlib.sha256(IMAGE).hexdigest()}],
            "subject": {"reference": "Patient/p1"},
            "createdDateTime": "2026-03-01T10:00:00-03:00",
            "content": {"contentType": "image/jpeg", "url": f"urn:heal:object:heal-clinical-images:{KEY}"},
        }
    )
    return store, objects


def worker(store, objects, *, analyze=analysis, assess=lambda image: "accepted"):
    return w.FhirStoreWorker(
        store, objects, mask_bucket="heal-clinical-images", analyze=analyze, assess=assess, model_version="test-model-1"
    )


def by_type(bundle, resource_type):
    return [e for e in bundle["entry"] if e["resource"]["resourceType"] == resource_type]


def test_completes_task_with_preliminary_ml_results_in_one_transaction(setup):
    store, objects = setup

    assert worker(store, objects).run_once() is True

    bundle = store.transactions[0]
    assert bundle["type"] == "transaction"
    report = by_type(bundle, "DiagnosticReport")[0]["resource"]
    observation = by_type(bundle, "Observation")[0]["resource"]
    for resource in (report, observation):
        assert resource["status"] == "preliminary"
        assert {"system": w.ORIGIN_SYSTEM, "code": "ml"} in resource["meta"]["tag"]
        assert {"system": w.REVIEW_SYSTEM, "code": "pending"} in resource["meta"]["tag"]
        assert resource["subject"] == {"reference": "Patient/p1"}
    assert "revisão por profissional" in report["conclusion"]
    assert observation["derivedFrom"] == [{"reference": "Media/m1"}]
    assert [c["valueQuantity"]["value"] for c in observation["component"][:2]] == [62.5, 37.5]

    mask = by_type(bundle, "Media")[0]["resource"]
    bucket, key = w.parse_object_urn(mask["content"]["url"])
    assert objects.objects[(bucket, key)] == MASK
    assert mask["extension"][0]["valueString"] == hashlib.sha256(MASK).hexdigest()
    assert mask["partOf"] == [{"reference": "Media/m1"}]
    assert "data" not in mask["content"]

    provenance = by_type(bundle, "Provenance")[0]["resource"]
    assert provenance["agent"][0]["who"]["identifier"]["value"] == "test-model-1"
    assert len(provenance["target"]) == 3

    task = store.resources["Task/t1"]
    assert task["status"] == "completed"
    assert {o["type"]["coding"][0]["code"] for o in task["output"]} == {w.OUTPUT_REPORT, w.OUTPUT_MASK}


def test_integrity_mismatch_fails_task_without_writing_results(setup):
    store, objects = setup
    objects.objects[("heal-clinical-images", KEY)] = b"tampered"

    worker(store, objects).run_once()

    assert store.transactions == []
    assert store.resources["Task/t1"]["status"] == "failed"
    assert store.resources["Task/t1"]["statusReason"]["text"] == "image_integrity_failed"


def test_quality_rejection_rejects_task_before_analysis(setup):
    store, objects = setup
    calls = []

    worker(store, objects, analyze=lambda *a: calls.append(a), assess=lambda image: "rejected").run_once()

    assert calls == []
    assert store.resources["Task/t1"]["status"] == "rejected"
    assert store.resources["Task/t1"]["statusReason"]["text"] == "image_quality_rejected"


def test_lost_claim_leaves_task_to_the_other_worker(setup):
    store, objects = setup
    store.conflict_next_update = True

    assert worker(store, objects).run_once() is True
    assert store.transactions == []
    assert store.resources["Task/t1"]["status"] == "ready"


def test_store_failure_removes_masks_and_keeps_task_in_progress(setup):
    store, objects = setup
    store.fail_transaction = True

    worker(store, objects).run_once()

    assert len(objects.deleted) == 1
    assert store.resources["Task/t1"]["status"] == "in-progress"


def test_analyzer_exception_text_is_never_stored(setup):
    store, objects = setup

    def boom(*_):
        raise RuntimeError("Paciente Maria Silva")

    worker(store, objects, analyze=boom).run_once()

    assert store.resources["Task/t1"]["statusReason"]["text"] == "analysis_error"
    assert "Maria" not in str(store.resources["Task/t1"])


def test_stale_tasks_are_requeued_then_failed_after_max_attempts(setup):
    store, objects = setup
    task = store.resources["Task/t1"]
    task["status"] = "in-progress"
    task["businessStatus"] = {"coding": [{"system": w.ATTEMPT_SYSTEM, "code": "1"}]}

    assert worker(store, objects).requeue_stale() == 1
    assert store.resources["Task/t1"]["status"] == "ready"

    store.resources["Task/t1"]["status"] = "in-progress"
    store.resources["Task/t1"]["businessStatus"]["coding"][0]["code"] = "3"
    assert worker(store, objects).requeue_stale() == 0
    assert store.resources["Task/t1"]["status"] == "failed"


@pytest.mark.parametrize(
    "urn",
    [
        "https://evil.example/a.jpg",
        "urn:heal:object:heal-clinical-images:../../etc/passwd",
        "urn:heal:object:Bucket:wound-images/0b0f5a8e-3f1c-4a52-9d1a-2f6b0b2f1c11",
    ],
)
def test_rejects_image_locations_outside_the_contract(urn):
    with pytest.raises(w.TaskFailure):
        w.parse_object_urn(urn)
