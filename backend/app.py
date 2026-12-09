# -*- coding: utf-8 -*-
"""
Compatibilidade legada para o backend Flask.

O backend oficial agora vive em `apps/heal_plus/api/app.py`.
Este arquivo permanece apenas para evitar quebra de comandos antigos.
"""

import os

from apps.heal_plus.api.app import app, create_app
from packages.shared.runtime import flask_dev_run_options

__all__ = ["app", "create_app"]


if __name__ == "__main__":
    host, port, debug = flask_dev_run_options(os.environ)
    app.run(host=host, port=port, debug=debug)
