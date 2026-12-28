#!/bin/sh
# Runs the 50 invented invoices against real Gemini (about 5 minutes at 10 requests per minute).
# Reads GEMINI_API_KEY from .env in the repo root and writes evaluation/results.md.
set -eu
cd "$(dirname "$0")/.."
set -a; . ./.env; set +a
cd worker-service
mvn -q test -Dtest=GeminiEvaluation -Deval=true
