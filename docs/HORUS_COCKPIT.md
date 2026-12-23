# Horus cockpit

The Candy Cockpit userscript (v3.4.0) does its Horus work from a browser tab. This screen does the same jobs natively in Lattice Edge. Open it from the **Horus** tab in the dock (debug builds only: release builds gate that tab and route behind `BuildConfig.DEBUG`; the cockpit code still compiles into the release APK).

| Tab | What it does | Talks to |
|---|---|---|
| Telemetry | Reads `/.well-known/horus.json`, fetches epoch `{seq}.json` and `.sig`, checks the bytes match and the signature verifies under golden K1 or K2. Then reads the signed `_horus.pathofphi.com` TXT record, verifies its Ed25519 signature, and compares its `h` with the chart bytes. Shows FRESH, STALE (now >= exp), DANGER (light FR), UNVERIFIED or UNREACHABLE. Polls once a minute while open. | `GET horus.pathofphi.com`, DoH `cloudflare-dns.com` |
| Sign | Signs a free-text note with this phone's agent key. Output is a `HORUS-SIGNED-NOTE v1` block with `sha256_12`, `byte_count` and `sig`. | nothing |
| Upload | Turns the latest reading into a sighting and posts it, signed, after a confirm dialog. | `POST /api/horus/sighting` |
| Skills | Reads `/skills.json`, requires its detached `/skills.json.sig` to verify under golden K1/K2, and refuses when the beacon is stale, the light is FR, or the range is not `node`, `mesh` or `18M`. Then downloads manifest and bundle, checks each against the sha256 in its URL, requires the manifest's `zip.sha256` to equal the bundle hash, rejects Unix symlink entries from the zip central directory, caps the bundle at 64 MiB and checks every file inside it against the manifest's byte count and sha256. Keeps nothing unless all match. Each attempt that passes the gates writes an `InstallTrace/v1` record under `files/horus-skills/traces/`: it opens before the bundle write, closes with a pass or fail verdict, and stays open if the attempt halts. | `GET horus.pathofphi.com` |
| Key | Shows this phone's public key and fingerprint, and the pinned golden public keys. | nothing |

## Keys

- **Golden K1/K2** stay on bld-golden. The app holds only their public halves (`HorusTrust.GOLDEN_PUBKEYS`), used to verify charts. Those values are `not_verified` until compared with `/opt/bld-golden/horus/K1.pub` and `K2.pub`.
- **Device key**: Ed25519, made by Tink on first use, keyset sealed by an Android Keystore master key (`horus_agent_master_key`). It never leaves the phone and is never a golden key.
- No Cloudflare Access token or other secret is used by the cockpit. Uploads are authorised by signature alone, exactly as the Worker's `sighting()` checks them.

## One-time setup (Chi, on the Horus side)

1. Open the cockpit, **Key** tab, copy the public key.
2. Pick an agent name matching `[A-Za-z0-9_-]{1,32}`, and write the public key to the HORUS KV namespace as `agent:<name>`.
3. Enter the same agent name and a node label on the **Upload** tab.

Until step 2 is done, uploads answer `401 unknown_agent`. The app never writes KV.

## Deploy order for signed skills

The live chart says `range=read`. The client permits installs only for `node`, `mesh` or `18M`, so installs still fail after the Worker deploy and the index signature. Run these steps in order:

1. Sign and publish a chart with `character.range` set to `node` (or `mesh`/`18M`). Do not use `read`.
2. Publish the signed `_horus.pathofphi.com` TXT record for that chart. Its `seq`, `exp`, `light`, `range` and `h` must match the chart; the client refuses a mismatch.
3. Deploy the Horus Worker from `Alphav00/horus#14` so `GET /skills.json.sig` exists.
4. On bld-golden, run `HORUS_SIGN_WITH=K1 python3 sign_skills_index.py`. This writes only `skills:sig`.
5. Check that `/skills.json.sig` returns 200 and that the cockpit shows FRESH with a matching DNS beacon.

Until steps 1 and 2 are done, the phone refuses every install with `range 'read' does not permit install`, even after the Worker deploy and the index signature.

## Not yet covered

- The TXT check uses Cloudflare DNS over HTTPS. A network that blocks `cloudflare-dns.com` shows UNVERIFIED and blocks installs.
- Skill bundles are stored under `files/horus-skills/` but not unpacked or run.
- Live skill installs fail closed until the chart is republished with `range=node` or higher, its signed TXT record is published, `Alphav00/horus#14` is deployed and the index is signed on bld-golden.
- `HorusTrust.GOLDEN_PUBKEYS` is still `not_verified`. The host files (`/opt/bld-golden/horus/K1.pub`, `K2.pub`) were not available to compare.
- `references/graph-contract.yaml` and `references/sources.md` are not in this repository. The frozen-rule wording (symlink handling) cannot be checked against them.

Code: `core/.../horus/` (pure unit tests on the JVM) and `app/.../horus/`, `ui/CockpitScreen.kt`.
