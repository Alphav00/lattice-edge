#!/usr/bin/env bash
# Capture the on-device crash signal for Gemma (LiteRT-LM) runs, issue #33 / CHI-80.
# Run on a machine with adb and the Pixel connected:  bash scripts/capture-gemma-crash.sh GPU
# Then reproduce the hang/crash in the app (Settings > backend = the one you passed).
# Press Ctrl+C after the crash; the script then pulls tombstones and the crash buffer.
# Output folder: gemma-crash-<backend>-<UTC time>/  (logcat.txt, crash.txt, meminfo.txt, tombstones/)
set -euo pipefail

BACKEND="${1:-GPU}"
PKG="dev.lattice.edge"
OUT="gemma-crash-${BACKEND}-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$OUT/tombstones"

adb get-state >/dev/null   # fails here if no device is connected
adb shell getprop ro.product.model > "$OUT/device.txt"
adb shell getprop ro.build.fingerprint >> "$OUT/device.txt"
adb logcat -c

echo "Recording to $OUT/logcat.txt. Reproduce the $BACKEND crash now, then press Ctrl+C."
# Tags: app + LiteRT-LM, native crash dumps, low-memory killer, OpenCL/GPU drivers.
trap 'true' INT
adb logcat -v threadtime \
  "$PKG:V" litert:V LiteRtLm:V tflite:V DEBUG:V libc:V \
  lowmemorykiller:V lmkd:V ActivityManager:I \
  OpenCL:V opencl:V Adreno:V mali:V GPU:V '*:E' > "$OUT/logcat.txt" || true
trap - INT

adb logcat -b crash -d > "$OUT/crash.txt" || true
adb shell dumpsys meminfo "$PKG" > "$OUT/meminfo.txt" || true
# Tombstones need a debuggable build or root; bugreport is the fallback that always works.
adb pull /data/tombstones "$OUT/tombstones" >/dev/null 2>&1 \
  || echo "No tombstone access; run: adb bugreport $OUT/bugreport.zip" | tee "$OUT/tombstones/README.txt"

echo "Signal summary:"
grep -hE "Fatal signal|SIGSEGV|SIGABRT|lowmemorykiller|lmkd.*kill|CL_OUT_OF|watchdog" \
  "$OUT/logcat.txt" "$OUT/crash.txt" | head -20 || echo "(no crash signal matched)"
echo "Done: $OUT"
