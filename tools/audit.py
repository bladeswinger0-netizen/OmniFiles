#!/usr/bin/env python3
"""OmniFiles project auditor: catches wiring mistakes that would otherwise only show up as a failed Gradle sync.

Checks: version-catalog references, unused catalog entries, settings vs folders, project dependency cycles,
packages matching folders, imports of other modules that are not declared as dependencies, plugin coverage
(Hilt/KSP, Compose, Serialization), and test dependencies. Exit code 1 if anything is wrong.
Run:  python3 tools/audit.py
"""
import re, sys, pathlib, collections

ROOT = pathlib.Path(__file__).resolve().parent.parent
problems, notes = [], []
def bad(msg): problems.append(msg)

# ---------------------------------------------------------------- catalog
toml = (ROOT / "gradle/libs.versions.toml").read_text()
sections = {}
cur = None
for line in toml.splitlines():
    m = re.match(r"\[(\w+)\]", line.strip())
    if m: cur = m.group(1); sections[cur] = []; continue
    if cur and "=" in line and not line.strip().startswith("#"): sections[cur].append(line.strip())
versions = {l.split("=")[0].strip() for l in sections.get("versions", [])}
libs = {l.split("=")[0].strip() for l in sections.get("libraries", [])}
plugins = {l.split("=")[0].strip() for l in sections.get("plugins", [])}
acc = lambda a: a.replace("-", ".").replace("_", ".")
lib_acc = {acc(a) for a in libs}; plug_acc = {acc(a) for a in plugins}

kts = list(ROOT.rglob("build.gradle.kts")) + [ROOT / "settings.gradle.kts"]
used_libs, used_plugins = set(), set()
for f in kts:
    t = f.read_text()
    for m in re.finditer(r"libs\.plugins\.([\w.]+)", t):
        used_plugins.add(m.group(1))
        if m.group(1) not in plug_acc: bad(f"{f.relative_to(ROOT)}: unknown plugin alias libs.plugins.{m.group(1)}")
    for m in re.finditer(r"libs\.(?!plugins\.|versions\.)([\w.]+)", t):
        name = m.group(1)
        # longest alias wins, so "adaptive" never shadows "adaptive.layout"
        hits = [a for a in lib_acc if name == a or name.startswith(a + ".")]
        hit = max(hits, key=len) if hits else None
        if hit: used_libs.add(hit)
        else: bad(f"{f.relative_to(ROOT)}: unknown library alias libs.{name}")
for a in sorted(lib_acc - used_libs): notes.append(f"unused library in catalog: {a}")
for a in sorted(plug_acc - used_plugins): notes.append(f"unused plugin in catalog: {a}")
ref_versions = set(re.findall(r'version\.ref\s*=\s*"(\w+)"', toml))
for v in sorted(versions - ref_versions): notes.append(f"unused version entry: {v}")
for v in sorted(ref_versions - versions): bad(f"version.ref to missing version: {v}")

# ---------------------------------------------------------------- modules
settings = (ROOT / "settings.gradle.kts").read_text()
included = set(re.findall(r'":([\w:]+)"', settings))
mods = {}
for f in ROOT.rglob("build.gradle.kts"):
    rel = f.parent.relative_to(ROOT)
    if str(rel) == ".": continue
    mods[":" + str(rel).replace("/", ":")] = f
for m in included:
    if ":" + m not in mods: bad(f"settings includes :{m} but it has no build.gradle.kts")
for m in mods:
    if m[1:] not in included: bad(f"{m} has a build file but is not in settings.gradle.kts")

deps = collections.defaultdict(set)
for m, f in mods.items():
    for d in re.findall(r'project\("(:[\w:]+)"\)', f.read_text()):
        if d not in mods: bad(f"{m} depends on missing project {d}")
        deps[m].add(d)
def reach(m, seen=None):
    seen = seen or set()
    for d in deps[m]:
        if d not in seen: seen.add(d); reach(d, seen)
    return seen
for m in mods:
    if m in reach(m): bad(f"dependency cycle through {m}")

# ---------------------------------------------------------------- sources
pkg_to_mod = {}
src_by_mod = collections.defaultdict(list)
for m, f in mods.items():
    ns = re.search(r'namespace\s*=\s*"([\w.]+)"', f.read_text())
    if ns: pkg_to_mod[ns.group(1)] = m
    for kt in f.parent.rglob("*.kt"): src_by_mod[m].append(kt)
all_ns = sorted(pkg_to_mod, key=len, reverse=True)

for m, files in src_by_mod.items():
    txt = mods[m].read_text()
    allsrc = ""
    for kt in files:
        s = kt.read_text(); allsrc += s
        pk = re.search(r"^package ([\w.]+)", s, re.M)
        rel = kt.relative_to(mods[m].parent)
        if pk and "src/main/java" in str(rel) or pk and "src/test/java" in str(rel):
            expect = ".".join(rel.parts[3:-1])
            if pk.group(1) != expect: bad(f"{kt.relative_to(ROOT)}: package {pk.group(1)} != folder {expect}")
        for im in re.findall(r"^import ([\w.]+)", s, re.M):
            if not im.startswith("com.omnifiles."): continue
            owner = next((pkg_to_mod[n] for n in all_ns if im.startswith(n + ".") or im == n), None)
            if owner and owner != m and owner not in deps[m] and "src/test" not in str(kt):
                bad(f"{kt.relative_to(ROOT)}: imports {im} from {owner}, which {m} does not depend on")
    if re.search(r"@HiltViewModel|@AndroidEntryPoint|@HiltAndroidApp|@HiltWorker|@AssistedInject|@Inject\b", allsrc):
        if "hilt" not in txt or "libs.plugins.ksp" not in txt: bad(f"{m}: uses Hilt/Inject but is missing the hilt or ksp plugin")
    if "@Composable" in allsrc and "kotlin.compose" not in txt: bad(f"{m}: has @Composable but no Compose compiler plugin")
    if "@Serializable" in allsrc and "kotlin.serialization" not in txt: bad(f"{m}: uses @Serializable but no serialization plugin")
    if re.search(r"^import org\.junit", allsrc, re.M) and "testImplementation" not in txt: bad(f"{m}: has JUnit tests but no testImplementation")
    if "kotlinx.serialization.json" in allsrc and "kotlinx.serialization.json" not in txt: bad(f"{m}: uses kotlinx-serialization-json without declaring it")

# ---------------------------------------------------------------- licenses
TEST_ONLY = {"junit", "kxml2"}
notices = (ROOT / "feature/home/src/main/java/com/omnifiles/feature/home/Notices.kt").read_text()
prefixes = set(re.findall(r'"([\w.\-]+:?)"', notices))
for line in sections.get("libraries", []):
    alias = line.split("=")[0].strip()
    mod = re.search(r'module\s*=\s*"([^"]+)"', line)
    if not mod or alias in TEST_ONLY: continue
    if not any(mod.group(1).startswith(p) for p in prefixes if ":" in p or p.endswith(".")):
        bad(f"{alias} ({mod.group(1)}) has no entry in Notices.kt: add its license notice")

# ---------------------------------------------------------------- manifest
man = (ROOT / "app/src/main/AndroidManifest.xml").read_text()
for res in re.findall(r"@(?:string|style|xml|mipmap|drawable)/([\w.]+)", man):
    if not list((ROOT / "app/src/main/res").rglob(f"{res}.*")) and res not in ("app_name", "Theme.OmniFiles"):
        bad(f"manifest references missing resource {res}")

print(f"modules: {len(mods)}   kotlin files: {sum(len(v) for v in src_by_mod.values())}   catalog libs: {len(libs)}")
for n in notes: print("note:", n)
if problems:
    print(f"\n{len(problems)} problem(s):"); [print(" -", p) for p in problems]; sys.exit(1)
print("OK: no wiring problems found")
