"""Shared runtime helpers for app entrypoints."""

from __future__ import annotations

import sys
from collections.abc import Mapping
from pathlib import Path

from dotenv import load_dotenv

PROJECT_ROOT = Path(__file__).resolve().parents[2]


def ensure_project_root_on_path() -> Path:
    root_str = str(PROJECT_ROOT)
    if root_str not in sys.path:
        sys.path.insert(0, root_str)
    return PROJECT_ROOT


def load_project_env() -> None:
    ensure_project_root_on_path()
    load_dotenv(PROJECT_ROOT / "backend" / ".env.local", override=True)
    load_dotenv(PROJECT_ROOT / "backend" / ".env", override=True)
    load_dotenv(PROJECT_ROOT / ".env", override=True)
    load_dotenv(PROJECT_ROOT / ".env.local", override=False)


LOOPBACK_HOSTS = frozenset({"127.0.0.1", "localhost", "::1"})
DEFAULT_DEV_HOST = "127.0.0.1"


class UnsafeDevServerBinding(RuntimeError):
    """Raised when a development server would expose its debugger to the network."""


def checked_dev_server_binding(host: str | None, debug: bool) -> str:
    """Return the bind host for a Flask development server.

    The Werkzeug debugger executes arbitrary Python from the browser, so it is
    only allowed on loopback. Binding to the network without debug stays possible
    for deliberate use, such as a container behind its own network boundary.
    """
    resolved = (host or DEFAULT_DEV_HOST).strip() or DEFAULT_DEV_HOST
    if debug and resolved not in LOOPBACK_HOSTS:
        raise UnsafeDevServerBinding("Modo debug só pode escutar em loopback (127.0.0.1, localhost ou ::1).")
    return resolved


def flask_dev_run_options(environ: Mapping[str, str]) -> tuple[str, int, bool]:
    """Local-only by default; debug (FLASK_DEBUG=1) and network binding (HOST) are opt-ins."""
    debug = environ.get("FLASK_DEBUG", "0").strip() == "1"
    host = checked_dev_server_binding(environ.get("HOST"), debug)
    port = int(environ.get("PORT", "5000"))
    return host, port, debug
