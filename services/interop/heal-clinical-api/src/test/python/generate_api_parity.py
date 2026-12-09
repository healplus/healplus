"""Records the Flask API answers that ApiParityTest replays against the Java clinical API.

Each case pairs a request with a scenario (caller, Supabase state, model answer). The Flask app
runs with fakes for the token verifier, Supabase and Gemini, so no network or real data is used.
Run from the repository root after changing either implementation:

    python services/interop/heal-clinical-api/src/test/python/generate_api_parity.py
"""

from __future__ import annotations

import json
import os
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[6]
sys.path.insert(0, str(ROOT))
OUT = Path(__file__).resolve().parents[1] / "resources" / "api-parity" / "cases.json"

LATEX_OK = r"\documentclass{article}\begin{document}Relatório sintético\end{document}"

USERS = {
    "clinician": {"uid": "user-clinician", "roles": ["nurse"]},
    "plain": {"uid": "user-plain"},
}


def scenario(**overrides):
    base = {
        "user": "clinician",
        "model_configured": False,
        "model_answer": None,
        "supabase_fail": False,
        "conversation_exists": False,
        "history": [],
        "conversations": [],
        "deleted": [],
    }
    base.update(overrides)
    return base


def case(name, method, path, *, body=None, content_type="application/json", **overrides):
    raw = body if isinstance(body, str) or body is None else json.dumps(body, ensure_ascii=False)
    return {"name": name, "method": method, "path": path, "body": raw, "content_type": content_type,
            "scenario": scenario(**overrides)}


CASES = [
    case("analysis_requires_token", "POST", "/api/v1/ai-analysis", body={"prompt": "x"}, user=None),
    case("analysis_rejects_invalid_token", "POST", "/api/v1/ai-analysis", body={"prompt": "x"}, user="invalid"),
    case("analysis_requires_json", "POST", "/api/v1/ai-analysis", body="prompt", content_type="text/plain"),
    case("analysis_rejects_malformed_json", "POST", "/api/v1/ai-analysis", body="{not json"),
    case("analysis_rejects_array", "POST", "/api/v1/ai-analysis", body=[1, 2]),
    case("analysis_rejects_extra_fields", "POST", "/api/v1/ai-analysis", body={"prompt": "x", "system": "y"}),
    case("analysis_rejects_blank_prompt", "POST", "/api/v1/ai-analysis", body={"prompt": "   "}),
    case("analysis_rejects_missing_prompt", "POST", "/api/v1/ai-analysis", body={}),
    case("analysis_rejects_long_prompt", "POST", "/api/v1/ai-analysis", body={"prompt": "a" * 16001}),
    case("analysis_answers", "POST", "/api/v1/ai-analysis", body={"prompt": "Avaliação sintética"},
         model_configured=True, model_answer="Parecer sintético para revisão profissional."),
    case("analysis_unavailable", "POST", "/api/v1/ai-analysis", body={"prompt": "Avaliação sintética"},
         model_configured=True, model_answer=None),
    case("chat_rules_without_model", "POST", "/api/v1/ai-chat",
         body={"message": "Como avaliar uma ferida?", "conversation_id": "conv-sintetica-1"}),
    case("chat_model_answer", "POST", "/api/v1/ai-chat",
         body={"message": "Oi", "conversation_id": "conv-sintetica-1"},
         model_configured=True, model_answer="Resposta sintética do modelo.", conversation_exists=True,
         history=[{"role": "assistant", "content": "Anterior", "timestamp": "2026-01-01T00:00:00+00:00"}]),
    case("chat_model_failure_falls_back_to_rules", "POST", "/api/v1/ai-chat",
         body={"message": "Preciso de um relatorio", "conversation_id": "conv-sintetica-1"},
         model_configured=True, model_answer=None),
    case("chat_rejects_long_message", "POST", "/api/v1/ai-chat", body={"message": "a" * 4001}),
    case("chat_rejects_extra_context", "POST", "/api/v1/ai-chat",
         body={"message": "Oi", "context": {"unit": "x"}}),
    case("chat_supabase_unavailable", "POST", "/api/v1/ai-chat",
         body={"message": "Oi", "conversation_id": "conv-sintetica-1"}, supabase_fail=True),
    case("history_lists_conversations", "GET", "/api/v1/ai-chat/history",
         conversations=[{"id": "conv-sintetica-1", "last_message": "Oi", "updated_at": "2026-01-01T00:00:00+00:00",
                         "message_count": 2}]),
    case("history_unavailable", "GET", "/api/v1/ai-chat/history", supabase_fail=True),
    case("history_conversation_not_found", "GET", "/api/v1/ai-chat/history/conv-sintetica-2"),
    case("history_conversation_messages", "GET", "/api/v1/ai-chat/history/conv-sintetica-1",
         conversation_exists=True,
         history=[{"id": 1, "role": "user", "content": "Oi", "timestamp": "2026-01-01T00:00:00+00:00"}]),
    case("delete_conversation_not_found", "DELETE", "/api/v1/ai-chat/history/conv-sintetica-2"),
    case("delete_conversation", "DELETE", "/api/v1/ai-chat/history/conv-sintetica-1",
         deleted=[{"id": "conv-sintetica-1"}]),
    case("pdf_requires_clinical_role", "POST", "/api/v1/generate-pdf", body={"latex_code": LATEX_OK}, user="plain"),
    case("pdf_requires_json", "POST", "/api/v1/generate-pdf", body="x", content_type="text/plain"),
    case("pdf_rejects_extra_fields", "POST", "/api/v1/generate-pdf", body={"latex_code": LATEX_OK, "x": 1}),
    case("pdf_requires_latex", "POST", "/api/v1/generate-pdf", body={"latex_code": "  "}),
    case("pdf_rejects_forbidden_command", "POST", "/api/v1/generate-pdf",
         body={"latex_code": r"\documentclass{article}\begin{document}\input{/etc/passwd}\end{document}"}),
    case("pdf_rejects_remote_image", "POST", "/api/v1/generate-pdf",
         body={"latex_code": r"\documentclass{article}\begin{document}\includegraphics{https://x/a.png}\end{document}"}),
    case("pdf_rejects_oversized_source", "POST", "/api/v1/generate-pdf", body={"latex_code": "a" * 1_500_001}),
    case("logout_revokes_sessions", "POST", "/api/v1/auth/logout", body=None, content_type=None),
    case("logout_requires_token", "POST", "/api/v1/auth/logout", body=None, content_type=None, user=None),
    case("unknown_route", "GET", "/api/v1/does-not-exist"),
]


class FakeSupabase:
    def __init__(self, state):
        self.state = state

    def _guard(self):
        from backend.supabase_client import SupabaseUnavailable

        if self.state["supabase_fail"]:
            raise SupabaseUnavailable("Supabase request failed")

    def select(self, table, **params):
        self._guard()
        if table == "ai_conversations":
            if params.get("id"):
                return [{"id": params["id"][3:]}] if self.state["conversation_exists"] else []
            return self.state["conversations"]
        if table == "ai_messages":
            return self.state["history"]
        return []

    def rpc(self, name, payload):
        self._guard()
        return None

    def call(self, method, path, **kwargs):
        self._guard()
        return self.state["deleted"]


def main() -> None:
    tmp = tempfile.mkdtemp(prefix="heal-parity-")
    os.environ["REDISUS_DB_PATH"] = str(Path(tmp) / "parity.db")
    os.environ["CLINICAL_API_REQUIRE_AUTH"] = "1"
    from apps.heal_plus.api.app import create_app
    from apps.heal_plus.api.routes import integration
    from packages.shared import security

    app = create_app()
    app.config["TESTING"] = True
    results = []
    for item in CASES:
        state = item["scenario"]
        security._RATE_LIMIT_STATE.clear()

        def verifier(token, state=state):
            if state["user"] not in USERS:
                raise ValueError("invalid")
            return dict(USERS[state["user"]])

        app.config["REDISUS_AUTH_VERIFIER"] = verifier
        app.config["REDISUS_AUTH_REVOKER"] = lambda uid: None
        integration.request_client = lambda state=state: FakeSupabase(state)
        integration._init_gemini = lambda state=state: object() if state["model_configured"] else None
        integration._generate_best_response = (
            lambda prompt, system_instruction, is_json=False, state=state: state["model_answer"]
        )
        headers = {} if state["user"] is None else {"Authorization": "Bearer synthetic-token"}
        if item["content_type"]:
            headers["Content-Type"] = item["content_type"]
        data = item["body"].encode("utf-8") if item["body"] is not None else None
        with app.test_client() as client:
            response = client.open(item["path"], method=item["method"], data=data, headers=headers)
        body = response.get_json(silent=True)
        results.append({
            **item,
            "expected": {
                "status": response.status_code,
                "content_type": (response.mimetype or None),
                "cache_control": response.headers.get("Cache-Control"),
                "retry_after": response.headers.get("Retry-After"),
                "json": body,
            },
        })
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(results, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    for result in results:
        print(f"{result['name']:42} {result['expected']['status']}")


if __name__ == "__main__":
    main()
