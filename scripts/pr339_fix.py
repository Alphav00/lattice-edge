import pathlib, sys

p = pathlib.Path("app/src/main/kotlin/dev/lattice/edge/data/SettingsRepository.kt")
t = p.read_text()
anchor = "            avatarOverlay = this[K.avatarOverlay] ?: d.avatarOverlay,\n"
add = (
    "            avatarRoam = roamOn,\n"
    "            avatarRoamTrail = if (roamOn) RoamTrail.decode(this[K.avatarRoamTrail]).encode() else \"\",\n"
)
if "avatarRoam = roamOn," in t:
    print("already patched")
    sys.exit(0)
if t.count(anchor) != 1:
    print("anchor count", t.count(anchor))
    sys.exit(1)
p.write_text(t.replace(anchor, anchor + add))
print("patched")
