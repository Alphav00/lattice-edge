#!/usr/bin/env bash
set -euo pipefail

# Deterministic cross-session helper for GitHub Actions status, log reads, and
# schema-gated workflow_dispatch calls (avoids shell-quoting bugs and empty
# `gh run view --log-failed` responses by falling back to the jobs API).

REPO="${LATTICE_REPO:-Alphav00/lattice-edge}"
GH_BIN="${GH_BIN:-gh}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VALIDATOR="${SCRIPT_DIR}/validate_dispatch_payload.py"
DRY_RUN=0

usage() {
  cat <<'EOF'
Usage:
  ci_dispatch.sh [--dry-run] status <branch|run-id>
  ci_dispatch.sh [--dry-run] logs <run-id> [--job <job-id>] [--failed-only]
  ci_dispatch.sh [--dry-run] dispatch <workflow.yml> [--ref <branch>] [--payload <file>] [--signed] [--field k=v]
EOF
}

require_cmd() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "MISSING_TOOL: $1" >&2
    exit 127
  fi
}

if [[ "${1:-}" == "--dry-run" ]]; then
  DRY_RUN=1
  shift
fi

CMD="${1:-}"
if [[ -z "$CMD" || "$CMD" == "-h" || "$CMD" == "--help" ]]; then
  usage
  exit 0
fi
shift

run_cmd() {
  if [[ "$DRY_RUN" -eq 1 ]]; then
    printf 'DRY_RUN:'
    printf ' %q' "$@"
    printf '\n'
    return 0
  fi
  "$@"
}

case "$CMD" in
  status)
    target="${1:-}"
    if [[ -z "$target" ]]; then
      echo "ERROR: status requires <branch|run-id>" >&2
      exit 2
    fi
    require_cmd "$GH_BIN"
    if [[ "$target" =~ ^[0-9]+$ ]]; then
      run_cmd "$GH_BIN" run view "$target" --repo "$REPO" \
        --json databaseId,workflowName,headSha,status,conclusion,url,jobs
    else
      run_cmd "$GH_BIN" run list --repo "$REPO" --branch "$target" --limit 5 \
        --json databaseId,workflowName,headSha,status,conclusion,url
    fi
    ;;

  logs)
    run_id="${1:-}"
    if [[ -z "$run_id" || ! "$run_id" =~ ^[0-9]+$ ]]; then
      echo "ERROR: logs requires numeric <run-id>" >&2
      exit 2
    fi
    shift
    job_id=""
    failed_only=0
    while [[ $# -gt 0 ]]; do
      case "$1" in
        --job)
          job_id="${2:-}"
          shift 2
          ;;
        --failed-only)
          failed_only=1
          shift
          ;;
        *)
          echo "ERROR: unknown option $1" >&2
          exit 2
          ;;
      esac
    done
    require_cmd "$GH_BIN"
    if [[ "$DRY_RUN" -eq 1 ]]; then
      if [[ -n "$job_id" ]]; then
        run_cmd "$GH_BIN" api "repos/${REPO}/actions/jobs/${job_id}/logs"
      else
        run_cmd "$GH_BIN" run view "$run_id" --repo "$REPO" --log-failed
      fi
      exit 0
    fi
    if [[ -n "$job_id" ]]; then
      "$GH_BIN" api "repos/${REPO}/actions/jobs/${job_id}/logs"
      exit 0
    fi
    log_flag="--log"
    if [[ "$failed_only" -eq 1 ]]; then
      log_flag="--log-failed"
    fi
    out="$("$GH_BIN" run view "$run_id" --repo "$REPO" "$log_flag" 2>&1 || true)"
    if [[ -n "$out" ]]; then
      printf '%s\n' "$out"
      exit 0
    fi
    # Fallback: resolve failed job IDs via REST API when run view log is empty.
    mapfile -t failed_jobs < <("$GH_BIN" api "repos/${REPO}/actions/runs/${run_id}/jobs" \
      --jq '.jobs[] | select(.conclusion == "failure") | .id')
    if [[ "${#failed_jobs[@]}" -eq 0 ]]; then
      echo "NO_LOGS_AVAILABLE: run=${run_id}" >&2
      exit 1
    fi
    for jid in "${failed_jobs[@]}"; do
      printf '=== JOB %s ===\n' "$jid"
      "$GH_BIN" api "repos/${REPO}/actions/jobs/${jid}/logs"
    done
    ;;

  dispatch)
    workflow="${1:-}"
    if [[ -z "$workflow" ]]; then
      echo "ERROR: dispatch requires <workflow.yml>" >&2
      exit 2
    fi
    shift
    ref="main"
    payload=""
    signed_flag=()
    fields=()
    while [[ $# -gt 0 ]]; do
      case "$1" in
        --ref)
          ref="${2:-}"
          shift 2
          ;;
        --payload)
          payload="${2:-}"
          shift 2
          ;;
        --signed)
          signed_flag=("--signed")
          shift
          ;;
        --field)
          fields+=("-f" "${2:-}")
          shift 2
          ;;
        *)
          echo "ERROR: unknown option $1" >&2
          exit 2
          ;;
      esac
    done
    # Pre-send JSON Schema validation gate: fail closed before any GitHub egress.
    if [[ -n "$payload" ]]; then
      require_cmd python3
      python3 "$VALIDATOR" --file "$payload" "${signed_flag[@]}"
    fi
    require_cmd "$GH_BIN"
    run_cmd "$GH_BIN" workflow run "$workflow" --repo "$REPO" --ref "$ref" "${fields[@]}"
    ;;

  *)
    echo "ERROR: unknown command ${CMD}" >&2
    usage >&2
    exit 2
    ;;
esac
