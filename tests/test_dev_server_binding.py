"""Local development servers must not expose clinical data or the debugger to the network."""

from __future__ import annotations

import inspect
import json
from pathlib import Path

import pytest

import heal_web_launcher
from packages.shared.runtime import (
    LOOPBACK_HOSTS,
    UnsafeDevServerBinding,
    checked_dev_server_binding,
    flask_dev_run_options,
)
from src.dashboard.clinical_dashboard import ClinicalDashboard


def test_flask_entrypoint_defaults_to_loopback_without_debug():
    assert flask_dev_run_options({}) == ("127.0.0.1", 5000, False)


def test_flask_env_development_alone_no_longer_enables_debug():
    host, _, debug = flask_dev_run_options({"FLASK_ENV": "development"})
    assert (host, debug) == ("127.0.0.1", False)


def test_debug_is_allowed_on_loopback():
    assert flask_dev_run_options({"FLASK_DEBUG": "1", "PORT": "5050"}) == ("127.0.0.1", 5050, True)


@pytest.mark.parametrize("host", ["0.0.0.0", "::", "192.168.0.10"])
def test_debug_refuses_network_binding(host):
    with pytest.raises(UnsafeDevServerBinding):
        flask_dev_run_options({"FLASK_DEBUG": "1", "HOST": host})


def test_network_binding_without_debug_is_an_explicit_opt_in():
    assert flask_dev_run_options({"HOST": "0.0.0.0"})[0] == "0.0.0.0"


def test_blank_host_falls_back_to_loopback():
    assert checked_dev_server_binding("  ", debug=True) == "127.0.0.1"


def test_legacy_dashboard_defaults_to_loopback_and_guards_debug(monkeypatch):
    assert inspect.signature(ClinicalDashboard.run).parameters["host"].default == "127.0.0.1"
    dashboard = ClinicalDashboard.__new__(ClinicalDashboard)
    dashboard.app = object()
    with pytest.raises(UnsafeDevServerBinding):
        dashboard.run(host="0.0.0.0", debug=True)


def _web_scripts() -> dict[str, str]:
    package_json = Path(__file__).resolve().parents[1] / "apps" / "heal_plus" / "web" / "package.json"
    return json.loads(package_json.read_text("utf-8"))["scripts"]


def _host_flags(command: list[str]) -> list[str]:
    return [command[index + 1] for index, arg in enumerate(command) if arg == "--host"]


@pytest.mark.parametrize("name", ["dev", "dev:apresentacao", "preview"])
def test_web_dev_scripts_listen_only_on_loopback(name):
    hosts = _host_flags(_web_scripts()[name].split())
    assert hosts == ["127.0.0.1"]


def test_launcher_keeps_auth_free_servers_on_loopback(monkeypatch):
    launched: list[tuple[list[str], dict[str, str]]] = []

    def fake_popen(command, **kwargs):
        launched.append((list(command), dict(kwargs["env"])))
        return object()

    monkeypatch.setattr(heal_web_launcher.subprocess, "Popen", fake_popen)
    heal_web_launcher._start_backend()
    heal_web_launcher._start_frontend()

    (backend_command, backend_env), (frontend_command, _) = launched
    assert backend_env["CLINICAL_API_REQUIRE_AUTH"] == "0"
    assert f"host='{heal_web_launcher.BACKEND_HOST}'" in backend_command[-1]
    assert heal_web_launcher.BACKEND_HOST in LOOPBACK_HOSTS

    # The frontend inherits the loopback host from the `dev` script; an extra
    # --host here would override it (or duplicate the flag).
    assert frontend_command[1:4] == ["run", "dev", "--"]
    assert _host_flags(frontend_command) == []
