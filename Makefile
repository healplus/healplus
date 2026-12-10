# Heal+ developer shortcuts. The runtime is Java (services/interop) and the web app (apps/heal_plus/web);
# Python remains only as offline ML training tooling (see ml/README.md and requirements-ml.txt).
PYTHON ?= python
MVN ?= mvn

.PHONY: gates pilot-gate java-test web-install web-lint web-test web-build ml-install ml-lint ml-test artifact-check

gates:
	node --test "scripts/gates/*.test.mjs"

pilot-gate:
	node scripts/gates/validate-pilot-gate.mjs docs/operations/release-evidence/pilot-readiness-2026-07-27.json

java-test:
	cd services/interop && $(MVN) -B verify

web-install:
	cd apps/heal_plus/web && npm ci

web-lint:
	cd apps/heal_plus/web && npm run lint

web-test:
	cd apps/heal_plus/web && npm test

web-build:
	cd apps/heal_plus/web && npm run build

ml-install:
	$(PYTHON) -m pip install -r requirements-ml.txt pytest ruff

ml-lint:
	$(PYTHON) -m ruff check src ml scripts tests retrain.py

ml-test:
	$(PYTHON) -m pytest tests -q

artifact-check:
	git ls-files dataset models runs tmp_images '*.pt' '*.pth' '*.keras' '*.h5' '*.ckpt' '*.onnx' '*.tflite' '*.task' '*.db' '*.sqlite' '*.sqlite3' '*.docx' '*.mp4'
