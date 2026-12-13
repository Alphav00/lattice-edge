#!/usr/bin/env bash
# Re-copies the chosen skills from https://github.com/android/skills (Apache-2.0)
# into .claude/skills/. Usage: scripts/sync-android-skills.sh [commit-or-branch]
# With no argument it re-copies the pinned commit; pass main or a newer commit to update.
set -euo pipefail
REF="${1:-3b5552aefa4cdf0fe5996a002ff4dea7f0e14fe9}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
git clone --quiet https://github.com/android/skills.git "$TMP/src"
git -C "$TMP/src" checkout --quiet "$REF"
SKILLS=(
  build-system/agp/agp-9-upgrade camera/camerax
  device-ai/appfunctions device-ai/litert/litert-lm device-ai/litert/litert-runtime
  device-ai/ml-kit-genai-decision device-ai/ml-kit-genai-embedding
  device-ai/ml-kit-genai-prompt-api device-ai/mlkit-agent-api devtools/android-cli
  jetpack-compose/jetpack-compose-performance performance/anr-audit-and-fix
  performance/r8-analyzer security/android-intent-security
  security/android-jni-security security/android-permissions-security
  system/edge-to-edge system/glance-appwidget-updates-and-memory
  system/glance-canonical-layouts testing/testing-setup
)
for s in "${SKILLS[@]}"; do
  [ -f "$TMP/src/$s/SKILL.md" ] || { echo "Missing upstream skill: $s (nothing changed)" >&2; exit 1; }
done
for s in "${SKILLS[@]}"; do
  name="$(basename "$s")"
  rm -rf "$ROOT/.claude/skills/$name"
  cp -r "$TMP/src/$s" "$ROOT/.claude/skills/$name"
done
cp "$TMP/src/LICENSE.txt" "$ROOT/.claude/skills/LICENSE-android-skills.txt"
echo "Copied ${#SKILLS[@]} skills from android/skills at $(git -C "$TMP/src" rev-parse HEAD)."
echo "Update the source commit in .claude/skills/README-android-skills.md."
