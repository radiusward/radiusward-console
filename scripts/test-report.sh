#!/usr/bin/env bash
# Copyright 2026 The radiusward Authors
# SPDX-License-Identifier: Apache-2.0
#
# Builds the published test report: an Allure 3 report of the JUnit XML in <results>, with the history of the last 30
# runs, and badge.json for the README's badge. CI publishes <site> to GitHub Pages after each push to main. Locally:
#
#   ./mvnw verify; scripts/test-report.sh target/surefire-reports target/test-report
#   (cd target/test-report && python3 -m http.server 8000)     # then open http://localhost:8000
#
# Environment: SITE_URL (the published site, for its history; empty: start without), REPORT_COMMIT and REPORT_RUN_URL
# (shown in the report), ALLURE (the version of its command line).
set -euo pipefail

results=${1:?usage: scripts/test-report.sh <results> <site>}
site=${2:?usage: scripts/test-report.sh <results> <site>}
root=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

mkdir "$work/xml"
find "$results" -type f -name 'TEST-*.xml' -exec cp {} "$work/xml/" \;
if [[ -z "$(ls "$work/xml")" ]]; then
  echo "no test results in $results" >&2
  exit 1
fi

if [[ -n "${SITE_URL:-}" ]]; then
  # only a site without a history starts a new one: any other failure must not throw the old one away
  status=$(curl -sSL --proto '=https' --retry 3 -o "$work/history.jsonl" -w '%{http_code}' "$SITE_URL/history.jsonl")
  case $status in
    200) ;;
    404) rm -f "$work/history.jsonl"; echo "nothing published yet: the history starts here" ;;
    *) echo "the published history answers $status" >&2; exit 1 ;;
  esac
fi

REPORT_OUTPUT="$work/report" REPORT_HISTORY="$work/history.jsonl" \
  npx -y "allure@${ALLURE:-3.33.0}" generate "$work/xml" -c "$root/scripts/allurerc.mjs"
cp "$work/history.jsonl" "$work/report/history.jsonl"

python3 - "$work/report" <<'PY'
import json, os, sys

report = sys.argv[1]
stats = json.load(open(os.path.join(report, "summary.json")))["stats"]
passed = stats.get("passed", 0)
bad = stats.get("failed", 0) + stats.get("broken", 0)
skipped = stats.get("skipped", 0)
message = (f"{bad} failed, " if bad else "") + f"{passed} passed" + (f", {skipped} skipped" if skipped else "")
badge = {"schemaVersion": 1, "label": "tests", "message": message, "color": "red" if bad or not passed else "brightgreen"}
json.dump(badge, open(os.path.join(report, "badge.json"), "w"))
print("tests:", message)
PY

rm -rf "$site"
mkdir -p "$(dirname "$site")"
mv "$work/report" "$site"
