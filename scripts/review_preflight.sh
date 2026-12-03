#!/usr/bin/env bash
# review_preflight.sh — the checks that do not need a reviewer model.
#
# A review of this repository is not only an opinion. These checks are decided by the
# machine, they need no agent, and they are the part of a review that cannot be talked
# around. Run them before reading a diff and before trusting any review verdict.
#
# Usage: scripts/review_preflight.sh [--allow-skip-tests] [base-ref]   (default: origin/main)
#
# Exit code 0 means every check passed. Any failure prints the file and the line.

set -uo pipefail

ALLOW_SKIP_TESTS=0
BASE=""
for arg in "$@"; do
  case "$arg" in
    --allow-skip-tests) ALLOW_SKIP_TESTS=1 ;;
    *) BASE="$arg" ;;
  esac
done
BASE="${BASE:-origin/main}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT" || exit 2

fails=0
pass() { printf 'PASS  %s\n' "$1"; }
fail() { printf 'FAIL  %s\n' "$1"; fails=$((fails + 1)); }

printf 'lattice-edge review preflight\n'
printf 'base: %s\nhead: %s\n\n' "$BASE" "$(git rev-parse --short HEAD)"

# 1. The core JVM suite. Pure Kotlin, no Android SDK needed.
if [ -z "${JAVA_HOME:-}" ]; then
  for candidate in "$HOME"/work/toolchains/jdk-21* "$HOME"/.sdkman/candidates/java/21*; do
    if [ -x "$candidate/bin/java" ]; then JAVA_HOME="$candidate"; break; fi
  done
  if [ -n "${JAVA_HOME:-}" ]; then export JAVA_HOME; fi
fi
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  PATH="$JAVA_HOME/bin:$PATH"; export PATH
  if ./gradlew --no-daemon -PcoreOnly=true :core:test >/tmp/review_core_test.log 2>&1; then
    ran=$(python3 - <<'PY'
import glob, xml.etree.ElementTree as ET
t = f = 0
for p in glob.glob('core/build/test-results/test/*.xml'):
    r = ET.parse(p).getroot()
    t += int(r.get('tests')); f += int(r.get('failures')) + int(r.get('errors'))
print(f"{t} run, {f} failed")
PY
)
    pass ":core:test green ($ran)"
  else
    fail ":core:test failed (see /tmp/review_core_test.log)"
  fi
else
  if [ "$ALLOW_SKIP_TESTS" -eq 1 ]; then
    printf 'SKIP  :core:test (no JDK 21 found; --allow-skip-tests set)\n'
  else
    fail ":core:test skipped (no JDK 21 found; set JAVA_HOME to a JDK 21 or pass --allow-skip-tests)"
  fi
fi

# 2. Only the Apply handler may mint a diff approval.
callers=$(grep -rl '\.approve(' app/src/main/kotlin/dev/lattice/edge/ime 2>/dev/null | xargs -r -n1 basename | sort | tr '\n' ' ')
if [ "$callers" = "ImeController.kt " ]; then
  pass "only ImeController.kt calls .approve("
else
  fail "files calling .approve(: $callers"
fi

# 3. And it must be inside apply().
apply_body=$(awk 'BEGIN{f=0} /fun apply\(\)/{f=1;next} f&&/^    fun /{exit} f{print}' \
  app/src/main/kotlin/dev/lattice/edge/ime/ImeController.kt)
if printf '%s' "$apply_body" | grep -q '\.approve('; then
  pass ".approve( sits inside ImeController.apply()"
else
  fail ".approve( is not inside ImeController.apply()"
fi

# 4. The guarded packages never touch the key writer or the input connection.
hits=$(grep -rlE '\b(KeyWriter|InputConnection|currentInputConnection)\b' \
  app/src/main/kotlin/dev/lattice/edge/ime/ai \
  app/src/main/kotlin/dev/lattice/edge/ime/diff \
  app/src/main/kotlin/dev/lattice/edge/ime/library \
  app/src/main/kotlin/dev/lattice/edge/ime/views 2>/dev/null | tr '\n' ' ')
if [ -z "$hits" ]; then
  pass "guarded packages never name KeyWriter, InputConnection or currentInputConnection"
else
  fail "guarded packages name them: $hits"
fi

# 5. No unfinished markers in the files this change touches. The patterns are written in
#    two halves so that this file does not trip the static marker gate itself.
m1="TO""DO"; m2="FIX""ME"; m3="XX""X"
changed=$(git diff --name-only "$BASE"...HEAD -- '*.kt' '*.kts' 2>/dev/null)
if [ -z "$changed" ]; then
  pass "no changed Kotlin files found against $BASE (nothing to mark)"
else
  marked=$(echo "$changed" | xargs grep -nE "($m1|$m2|$m3)" 2>/dev/null)
  if [ -z "$marked" ]; then
    pass "no unfinished markers in the changed files"
  else
    fail "unfinished markers found: $marked"
  fi
fi

# 6. The privacy switches did not move. Each line below is compared with the base
#    commit: the rule must read the same before and after the change.
for probe in \
  "core/src/main/kotlin/dev/lattice/edge/ime/ImeRouterPolicy.kt:toolsEnabled = false" \
  "core/src/main/kotlin/dev/lattice/edge/ime/ImeRouterPolicy.kt:ephemeral = true" \
  "core/src/main/kotlin/dev/lattice/edge/ime/ImeRouterPolicy.kt:private = !cloudAllowed" \
  "core/src/main/kotlin/dev/lattice/edge/ime/ImeRouterPolicy.kt:if (!savedAllowsCloud) return false" \
  "core/src/main/kotlin/dev/lattice/edge/ime/SensitivityGate.kt:return Sensitivity.SENSITIVE" \
  "core/src/main/kotlin/dev/lattice/edge/ime/ApplyGuard.kt:fun approve(" \
  ; do
  file="${probe%%:*}"; needle="${probe#*:}"
  now=$(grep -cF "$needle" "$file" 2>/dev/null || echo 0)
  before=$(git show "$BASE:$file" 2>/dev/null | grep -cF "$needle" || echo 0)
  if [ "$now" = "$before" ]; then
    pass "$file keeps '$needle' ($now occurrence(s), same as $BASE)"
  else
    fail "$file changed '$needle': $before before, $now now"
  fi
done

printf '\n'
if [ "$fails" -eq 0 ]; then
  printf 'preflight: all checks passed\n'
  exit 0
fi
printf 'preflight: %s check(s) failed\n' "$fails"
exit 1
