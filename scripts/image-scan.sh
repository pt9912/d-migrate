#!/usr/bin/env bash
# Trivy gegen die Container-Images: publiziert (Nightly) oder lokal gebaut (vor dem Release).
#
# Der Nightly prueft, was Anwender tatsaechlich ziehen — nicht den Arbeitsbaum. Zwischen zwei
# Releases altert das publizierte Image, ohne dass sich das Repo aendert; ein
# push-getriggertes Gate ist gegen diesen Fall prinzipiell blind
# (docs/planning/open/security-gates-not-in-ci.md).
#
# Zwei Laeufe je Image, mit Absicht verschieden:
#   1. Vollbericht ueber alle Schweregrade — beantwortet "was steckt gerade
#      drin", auch wenn nichts davon behebbar ist.
#   2. Entscheidungslauf: CRITICAL/HIGH, die einen Fix HABEN und nicht begruendet
#      in .trivyignore.yaml stehen.
# Ein Nightly, das an nicht behebbaren Basis-Image-CVEs rot wird, ist in zwei
# Wochen ein weggeklicktes Abzeichen und dann schlechter als nichts.
#
# BEIDE Laeufe fahren `--exit-code 0`, und das ist der Kern der Fehlerbehandlung:
# Trivy quittiert einen ECHTEN Fehler (Image nicht gefunden, Registry nicht
# erreichbar, DB-Download gescheitert) ebenfalls mit Exit 1 — nachgemessen. Mit
# `--exit-code 1` waere ein Netzausfall von einem Befund nicht zu unterscheiden,
# und das Gate meldete "behebbare CRITICAL/HIGH", wo in Wahrheit gar nicht
# geprueft wurde. Mit `--exit-code 0` heisst ein Nicht-Null-Exit eindeutig
# "Scan gescheitert"; ueber Befunde entscheidet die Auswertung des JSON.
#
# KEIN Docker-Socket: publizierte Images liest Trivy direkt aus der Registry, lokal
# gebaute (`IMAGE_SCAN_SOURCE=local`, `make image-scan-local`) aus einem Archiv, das
# `docker save` vorher schreibt. Das
# Security-Audit vom 2026-07-17 hat das Mounten von /var/run/docker.sock als
# Host-Root-Ausbruchspfad markiert; gebraucht wird er in keinem der beiden Faelle.
# Die Vuln-DB wird aus dem Netz geladen — hier gibt es bewusst kein
# `--network none` wie bei semgrep/a-check: Aktualitaet IST der Zweck.
#
# Exit-Codes: 0 = sauber, 1 = behebbare Befunde, 2 = Scan gescheitert.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TRIVY_IMAGE="${TRIVY_IMAGE:?TRIVY_IMAGE muss gesetzt sein (Pin steht in make/gate.mk)}"
IMAGE_SCAN_REFS="${IMAGE_SCAN_REFS:?IMAGE_SCAN_REFS muss gesetzt sein}"
# registry = publiziertes Image, local = Image aus dem lokalen Docker (vor dem Release).
IMAGE_SCAN_SOURCE="${IMAGE_SCAN_SOURCE:-registry}"
# Der Scan-Cache liegt BEWUSST ausserhalb des Quellbaums. Trivy laeuft im
# Container als root und legt dort Verzeichnisse mit Modus 0700 root an; lag der
# Cache unter `${ROOT}/.cache/trivy`, brach anschliessend jedes Werkzeug ab, das
# den Baum als non-root ablaeuft — a-check mit "permission denied", und in CI
# faellt das nie auf, weil ein frischer Checkout keinen Cache hat.
CACHE="${TRIVY_CACHE_DIR:-${XDG_CACHE_HOME:-${HOME}/.cache}/d-migrate-trivy}"
IGNOREFILE="${ROOT}/.trivyignore.yaml"

case "${IMAGE_SCAN_SOURCE}" in
  registry | local) ;;
  *)
    echo "IMAGE_SCAN_SOURCE muss 'registry' oder 'local' sein, nicht '${IMAGE_SCAN_SOURCE}'." >&2
    exit 2
    ;;
esac

mkdir -p "${CACHE}"

ARCHIVE_DIR="$(mktemp -d)"
trap 'rm -rf "${ARCHIVE_DIR}"' EXIT

run_trivy() {
  docker run --rm \
    -v "${CACHE}:/root/.cache/trivy" \
    -v "${IGNOREFILE}:/work/.trivyignore.yaml:ro" \
    -v "${ARCHIVE_DIR}:/scan:ro" \
    "${TRIVY_IMAGE}" image --no-progress --scanners vuln \
    --ignorefile /work/.trivyignore.yaml --exit-code 0 "$@"
}

findings=0
errored=0

for ref in ${IMAGE_SCAN_REFS}; do
  echo "=============================================================="
  echo "== Vollbericht (${IMAGE_SCAN_SOURCE}): ${ref}"
  echo "=============================================================="
  target=("${ref}")
  if [ "${IMAGE_SCAN_SOURCE}" = "local" ]; then
    if ! docker save -o "${ARCHIVE_DIR}/image.tar" "${ref}"; then
      echo "::error title=Image-Scan::Export von ${ref} ist GESCHEITERT (Image lokal nicht gebaut?)."
      errored=1
      continue
    fi
    target=(--input /scan/image.tar)
  fi

  if ! run_trivy --severity CRITICAL,HIGH,MEDIUM,LOW --format table "${target[@]}"; then
    echo "::error title=Image-Scan::Scan von ${ref} ist GESCHEITERT (nicht: Befunde gefunden)."
    errored=1
    continue
  fi

  echo
  echo "--------------------------------------------------------------"
  echo "-- Handlungspflichtig (CRITICAL/HIGH mit verfuegbarem Fix): ${ref}"
  echo "--------------------------------------------------------------"
  if ! json="$(run_trivy --severity CRITICAL,HIGH --ignore-unfixed --format json "${target[@]}")"; then
    echo "::error title=Image-Scan::Entscheidungslauf fuer ${ref} ist GESCHEITERT."
    errored=1
    continue
  fi

  # Auswertung getrennt vom Scan: so entscheidet der INHALT, nicht der Exit-Code.
  count="$(printf '%s' "${json}" | python3 -c '
import json, sys
try:
    d = json.load(sys.stdin)
except Exception:
    print("PARSE_ERROR"); raise SystemExit(0)
n = 0
for r in d.get("Results") or []:
    for v in r.get("Vulnerabilities") or []:
        print("  %-9s %-34s %-16s -> fix %s  %s" % (
            v.get("Severity"), v.get("PkgName"), v.get("InstalledVersion"),
            v.get("FixedVersion", "-"), v.get("VulnerabilityID")), file=sys.stderr)
        n += 1
print(n)
')"

  if [ "${count}" = "PARSE_ERROR" ]; then
    echo "::error title=Image-Scan::Trivy-Ausgabe fuer ${ref} war kein gueltiges JSON."
    errored=1
  elif [ "${count}" = "0" ]; then
    echo "OK — keine behebbaren CRITICAL/HIGH in ${ref}."
  else
    echo "::error title=Image-Scan::${ref}: ${count} behebbare CRITICAL/HIGH-Befunde."
    findings=1
  fi
  echo
done

if [ "${errored}" = "1" ]; then
  exit 2
fi
exit "${findings}"
