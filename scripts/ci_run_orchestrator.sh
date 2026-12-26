#!/usr/bin/env bash
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
# Wrapper around scripts/ci_run_orchestrator.py for running pre-built Android instrumented tests
# through Android Test Orchestrator with clearPackageData=true and strict failure verification.
set -euo pipefail
exec python3 "$(dirname "${BASH_SOURCE[0]}")/ci_run_orchestrator.py" "$@"
