# Android skills (vendored)

These skill folders are copied unchanged from Google's official Android skills,
https://github.com/android/skills, Apache-2.0 (see LICENSE-android-skills.txt).

- Source commit: 3b5552aefa4cdf0fe5996a002ff4dea7f0e14fe9 (2026-12-08).
- Why copies and not the plugin: Anthropic-hosted Claude Code cloud sessions do not
  add marketplaces listed in a repo's .claude/settings.json, but they do load
  .claude/skills/ because it is part of the clone. Copies work for every session.
- Only the skills that fit this app are copied (on-device AI, LiteRT, ML Kit GenAI,
  Compose performance, Glance widgets, CameraX for the planned camera work, AGP 9,
  R8, ANR, security incl. JNI, edge-to-edge, testing, android CLI). Left out: cars,
  TV, Wear, XR, Play, identity, media cast, iOS migration, XML-to-Compose migration,
  ink, navigation-3, navigation-event, adaptive, and the profiler skill (it ships a
  native binary).
- Two skills tell an agent to install tools from the network: android-cli pipes an
  install script from dl.google.com into bash, and r8-analyzer runs pip install
  protobuf. Ask Chi before running either in a shared or cloud session.
- To refresh, run scripts/sync-android-skills.sh <commit> (default: the pinned commit
  above) and review the diff in a PR.
- Do not edit these files here: change them upstream or in the sync script.
