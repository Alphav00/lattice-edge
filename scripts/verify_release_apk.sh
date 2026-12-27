#!/usr/bin/env bash
# Deterministic release APK verifier (no LLM calls).
# Compares the APK asset in a GitHub release with the APK artifact produced by
# the android.yml workflow run for PINNED_SHA.
set -euo pipefail

REPO="${REPO:-Alphav00/lattice-edge}"
TAG="${TAG:-v1.0.3-pete-rc1}"
PINNED_SHA="${PINNED_SHA:-17a7998c56bf520487400b7728a7159f5ed3cc5d}"
RELEASE_ID="${RELEASE_ID:-}"
STRICT_MAIN=0
TOKEN="${GITHUB_TOKEN:-}"

usage() {
  cat <<'EOF'
Usage: verify_release_apk.sh [options]
  --strict-main     Exit 1 when origin/main differs from PINNED_SHA.
  --repo OWNER/REPO Default: Alphav00/lattice-edge
  --tag TAG         Default: v1.0.3-pete-rc1
  --pinned-sha SHA  Default: 17a7998c56bf520487400b7728a7159f5ed3cc5d
  --release-id ID   Use releases/{id} instead of matching TAG.
  -h, --help        Show this help.
Environment: REPO, TAG, PINNED_SHA, RELEASE_ID, GITHUB_TOKEN.
EOF
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --strict-main) STRICT_MAIN=1; shift ;;
    --repo|--tag|--pinned-sha|--release-id)
      if [ "$#" -lt 2 ] || [ -z "$2" ]; then
        echo "Missing value for $1" >&2
        usage >&2
        exit 2
      fi
      case "$1" in
        --repo) REPO="$2" ;;
        --tag) TAG="$2" ;;
        --pinned-sha) PINNED_SHA="$2" ;;
        --release-id) RELEASE_ID="$2" ;;
      esac
      shift 2
      ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; usage >&2; exit 2 ;;
  esac
done

for tool in bash curl jq sha256sum unzip; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "Missing required tool: $tool" >&2
    exit 1
  fi
done

API="https://api.github.com/repos/${REPO}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

auth_args=()
if [ -n "$TOKEN" ]; then
  auth_args=(-H "Authorization: Bearer ${TOKEN}")
fi

api_get() {
  curl -fsSL "${auth_args[@]}" \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    "$1"
}

# 1. Live main check.
LIVE_MAIN="$(api_get "${API}/git/ref/heads/main" | jq -r '.object.sha // empty')"
if [ -z "$LIVE_MAIN" ]; then
  echo "Could not resolve refs/heads/main for ${REPO}" >&2
  exit 1
fi
if [ "$LIVE_MAIN" != "$PINNED_SHA" ]; then
  STALE_MAIN="true"
  echo "WARNING: STALE_MAIN=${STALE_MAIN} (live main ${LIVE_MAIN} != pinned ${PINNED_SHA})" >&2
  if [ "$STRICT_MAIN" -eq 1 ]; then
    echo "STALE_MAIN=${STALE_MAIN}" >&2
    exit 1
  fi
else
  STALE_MAIN="false"
fi

# 2. Newest successful android.yml push run on main for PINNED_SHA.
RUNS_JSON="$(api_get "${API}/actions/runs?head_sha=${PINNED_SHA}&per_page=100")"
RUN_ID="$(printf '%s' "$RUNS_JSON" | jq -r '
  [ .workflow_runs[]?
    | select(.path == ".github/workflows/android.yml"
             and .event == "push"
             and .head_branch == "main"
             and .conclusion == "success") ]
  | sort_by(.created_at) | last | .id // empty')"
RUN_URL="$(printf '%s' "$RUNS_JSON" | jq -r --arg id "$RUN_ID" '
  [ .workflow_runs[]? | select((.id | tostring) == $id) ][0].html_url // empty')"
if [ -z "$RUN_ID" ]; then
  echo "No successful android.yml push run on main found for ${PINNED_SHA}" >&2
  exit 1
fi

# 3. Exactly one non-expired lattice-edge-debug-apk artifact for that run.
ARTIFACTS_JSON="$(api_get "${API}/actions/runs/${RUN_ID}/artifacts?per_page=100")"
ARTIFACT_IDS="$(printf '%s' "$ARTIFACTS_JSON" | jq -r '
  [ .artifacts[]?
    | select(.name == "lattice-edge-debug-apk" and (.expired | not)) ]
  | .[].id')"
ARTIFACT_COUNT="$(printf '%s\n' "$ARTIFACT_IDS" | sed '/^$/d' | wc -l | tr -d ' ')"
if [ "$ARTIFACT_COUNT" -ne 1 ]; then
  echo "Expected exactly 1 non-expired artifact named lattice-edge-debug-apk for run ${RUN_ID}, found ${ARTIFACT_COUNT}" >&2
  exit 1
fi
ARTIFACT_ID="$ARTIFACT_IDS"

curl -fsSL "${auth_args[@]}" \
  -H "Accept: application/vnd.github+json" \
  -H "X-GitHub-Api-Version: 2022-11-28" \
  -L \
  -o "${TMP}/artifact.zip" \
  "${API}/actions/artifacts/${ARTIFACT_ID}/zip"

mkdir -p "${TMP}/apk"
unzip -q "${TMP}/artifact.zip" -d "${TMP}/apk"
mapfile -t APK_FILES < <(find "${TMP}/apk" -type f -name '*.apk' | sort)
if [ "${#APK_FILES[@]}" -ne 1 ]; then
  echo "Expected exactly 1 .apk inside artifact ${ARTIFACT_ID}, found ${#APK_FILES[@]}" >&2
  exit 1
fi
ARTIFACT_APK="${APK_FILES[0]}"
APK_NAME="$(basename "$ARTIFACT_APK")"
ARTIFACT_BYTES="$(wc -c < "$ARTIFACT_APK" | tr -d ' ')"
ARTIFACT_SHA256="$(sha256sum "$ARTIFACT_APK" | awk '{print $1}')"

# 4. Find the release; works for draft releases.
if [ -n "$RELEASE_ID" ]; then
  RELEASE_JSON="$(api_get "${API}/releases/${RELEASE_ID}")"
else
  RELEASES_JSON="$(api_get "${API}/releases?per_page=100")"
  RELEASE_JSON="$(printf '%s' "$RELEASES_JSON" | jq -c --arg tag "$TAG" '
    [ .[]? | select(.tag_name == $tag or .name == $tag) ] | first // empty')"
  if [ -z "$RELEASE_JSON" ]; then
    echo "No release found with tag_name or name equal to ${TAG}" >&2
    exit 1
  fi
fi
RELEASE_URL="$(printf '%s' "$RELEASE_JSON" | jq -r --arg repo "$REPO" '.html_url // ("https://github.com/" + $repo + "/releases")')"

# 5. Find the asset by APK name in that release.
ASSET_JSON="$(printf '%s' "$RELEASE_JSON" | jq -c --arg name "$APK_NAME" '
  [ .assets[]? | select(.name == $name) ] | first // empty')"
if [ -z "$ASSET_JSON" ]; then
  echo "Release has no asset named ${APK_NAME}" >&2
  exit 1
fi
ASSET_ID="$(printf '%s' "$ASSET_JSON" | jq -r '.id')"
ASSET_SIZE="$(printf '%s' "$ASSET_JSON" | jq -r '.size')"
ASSET_URL="$(printf '%s' "$ASSET_JSON" | jq -r '.browser_download_url')"
ASSET_DIGEST="$(printf '%s' "$ASSET_JSON" | jq -r '.digest // empty')"
ASSET_UPDATED_AT="$(printf '%s' "$ASSET_JSON" | jq -r '.updated_at // empty')"

curl -fsSL "${auth_args[@]}" \
  -H "Accept: application/octet-stream" \
  -H "X-GitHub-Api-Version: 2022-11-28" \
  -L \
  -o "${TMP}/asset.apk" \
  "${API}/releases/assets/${ASSET_ID}"

ASSET_BYTES="$(wc -c < "${TMP}/asset.apk" | tr -d ' ')"
ASSET_SHA256="$(sha256sum "${TMP}/asset.apk" | awk '{print $1}')"

# 6. Hard verification.
if [ "$ASSET_SIZE" != "$ASSET_BYTES" ]; then
  echo "Asset size mismatch: release reports ${ASSET_SIZE} bytes, downloaded ${ASSET_BYTES}" >&2
  exit 1
fi
if [ "$ASSET_BYTES" != "$ARTIFACT_BYTES" ]; then
  echo "Size mismatch: release asset ${ASSET_BYTES} bytes != artifact ${ARTIFACT_BYTES} bytes" >&2
  exit 1
fi
if [ "$ASSET_SHA256" != "$ARTIFACT_SHA256" ]; then
  echo "SHA256 mismatch: release asset ${ASSET_SHA256} != artifact ${ARTIFACT_SHA256}" >&2
  exit 1
fi
if [ -z "$ASSET_DIGEST" ]; then
  echo "Release asset has no digest; cannot verify digest." >&2
  exit 1
fi
if [ "$ASSET_DIGEST" != "sha256:${ARTIFACT_SHA256}" ]; then
  echo "Release asset digest mismatch: ${ASSET_DIGEST} != sha256:${ARTIFACT_SHA256}" >&2
  exit 1
fi

VERIFIED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
PROOF="$(cat <<EOF
### Release APK verification

| Field | Value |
| --- | --- |
| PINNED_SHA | \`${PINNED_SHA}\` |
| STALE_MAIN | \`${STALE_MAIN}\` |
| Run URL | ${RUN_URL} |
| Artifact ID | \`${ARTIFACT_ID}\` |
| APK | \`${APK_NAME}\` |
| Asset URL | ${ASSET_URL} |
| Bytes | \`${ARTIFACT_BYTES}\` |
| SHA256 | \`${ARTIFACT_SHA256}\` |
| Release | ${RELEASE_URL} |
| Asset updated_at | \`${ASSET_UPDATED_AT}\` |
| Verified at (UTC) | \`${VERIFIED_AT}\` |
EOF
)"

printf '%s\n' "$PROOF"
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  printf '%s\n' "$PROOF" >> "$GITHUB_STEP_SUMMARY"
fi
