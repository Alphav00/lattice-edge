## Standing Gate Rule

> Bug found on Pixel -> failing test added first, fix second, same PR. No test, no merge. CI green on the frozen head plus Chi's Pixel screenshots remain required for merge.

## Checklist

- [ ] Failing regression test added before fix (for Pixel-found bugs)
- [ ] Exact base/head SHAs and `file:line` receipts included
- [ ] CI green on the frozen head
- [ ] Chi's Pixel screenshots attached (when UI/device behavior is touched)
- [ ] No new Gradle dependency, Room schema change, or gate weakening outside scope
