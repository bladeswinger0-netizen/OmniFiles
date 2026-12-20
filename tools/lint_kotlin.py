#!/usr/bin/env python3
"""Source-level checks that catch what a compiler would, without one (no Android SDK needed).

  1. brackets/quotes balanced (strings, raw strings, templates and comments are understood)
  2. every `import com.omnifiles...` resolves to a declaration
  3. no module uses another module's `internal` or `private` declarations
  4. no duplicate public/internal top-level types in one package
  5. missing imports: capitalised type names, common coroutine/Compose functions, and `by` delegates
     (a missing androidx.compose.runtime.getValue/setValue is one of the most common Compose compile errors)
Run:  python3 tools/lint_kotlin.py        Exit code 1 if anything is wrong.
"""
import re, sys, pathlib, collections

ROOT = pathlib.Path(__file__).resolve().parent.parent
problems = []
def bad(f, line, msg): problems.append(f"{f.relative_to(ROOT)}:{line}: {msg}")

def lex(src):
    """Returns (code_only_text, bracket_errors). Strings and comments are blanked so later regexes see code only."""
    n = len(src); i = 0; line = 1
    out = []; errs = []; brackets = []; ctx = ["code"]
    pairs = {")": "(", "]": "[", "}": "{"}
    def put(ch): out.append(ch if ch == "\n" else " ")
    while i < n:
        c = src[i]; t = ctx[-1]
        if c == "\n": line += 1
        if t == "code":
            if src.startswith("//", i):
                while i < n and src[i] != "\n": put(src[i]); i += 1
                continue
            if src.startswith("/*", i):
                depth = 0
                while i < n:
                    if src.startswith("/*", i): depth += 1; put(" "); put(" "); i += 2; continue
                    if src.startswith("*/", i):
                        depth -= 1; put(" "); put(" "); i += 2
                        if depth == 0: break
                        continue
                    if src[i] == "\n": line += 1
                    put(src[i]); i += 1
                continue
            if src.startswith('"""', i): ctx.append("raw"); out.append('"'); put(" "); put(" "); i += 3; continue
            if c == '"': ctx.append("str"); out.append('"'); i += 1; continue
            if c == "'":
                j = i + 1
                if j < n and src[j] == "\\":
                    j += 2
                    while j < n and src[j] != "'": j += 1
                else: j += 1
                if j < n and src[j] == "'":
                    for _ in range(i, j + 1): put(" ")
                    i = j + 1; continue
                out.append(c); i += 1; continue
            if c in "([{": brackets.append((c, line)); out.append(c)
            elif c in ")]}":
                if c == "}" and brackets and brackets[-1][0] == "$":
                    brackets.pop(); ctx.pop(); out.append(" "); i += 1; continue
                if not brackets or brackets[-1][0] != pairs[c]: errs.append((line, f"unmatched '{c}'"))
                else: brackets.pop()
                out.append(c)
            else: out.append(c)
            i += 1; continue
        if t == "str" and c == "\\": put(" "); put(" "); i += 2; continue
        if t == "str" and c == '"': ctx.pop(); out.append('"'); i += 1; continue
        if t == "raw" and src.startswith('"""', i):
            j = i + 3
            while j < n and src[j] == '"': j += 1
            ctx.pop(); out.append('"')
            for _ in range(i, j): put(" ")
            i = j; continue
        if src.startswith("${", i):
            brackets.append(("$", line)); ctx.append("code"); put(" "); put(" "); i += 2; continue
        put(c); i += 1
    for ch, ln in brackets: errs.append((ln, f"unclosed '{ch if ch != '$' else '${'}'"))
    if len(ctx) > 1: errs.append((line, "unterminated string"))
    return "".join(out), errs

files = list(ROOT.rglob("*.kt"))
def module_of(f):
    for p in [f.parent, *f.parents]:
        if (p / "build.gradle.kts").exists() and p != ROOT: return p
    return ROOT
def pkg_of(src):
    m = re.search(r"^package ([\w.]+)", src, re.M); return m.group(1) if m else ""

DECL = re.compile(r"^(?P<mods>(?:(?:public|internal|private|protected|data|sealed|enum|abstract|open|inline|annotation|const|suspend|operator|infix|tailrec|expect|actual|fun|value)\s+)*)"
                  r"(?P<kind>class|interface|object|fun|val|var|typealias)\s+(?:<[^>]*>\s*)?(?:[\w<>?,. ]+\.)?(?P<name>\w+)", re.M)
decls = collections.defaultdict(dict)
file_info = {}
for f in files:
    src = f.read_text(); code, errs = lex(src)
    for ln, msg in errs: bad(f, ln, msg)
    pkg = pkg_of(src); mod = module_of(f)
    is_test = "/src/test/" in str(f)
    file_info[f] = (src, code, pkg, mod, is_test)
    for m in DECL.finditer(src):
        mods = (m.group("mods") or "").split(); name = m.group("name")
        vis = "private" if "private" in mods else ("internal" if "internal" in mods else "public")
        prev = decls[pkg].get(name)
        if prev and vis != "private" and prev[0] != "private" and not is_test and prev[2] != f and m.group("kind") in ("class", "interface", "object", "typealias"):
            bad(f, src[:m.start()].count("\n") + 1, f"duplicate top-level {name} (also in {prev[2].relative_to(ROOT)})")
        decls[pkg].setdefault(name, (vis, mod, f))

STD = set("""String Int Long Double Float Boolean Char Byte Short Unit Any Nothing Array List MutableList Map MutableMap Set MutableSet
Collection MutableCollection Iterable MutableIterable Sequence Pair Triple Regex Result Exception RuntimeException IllegalStateException
IllegalArgumentException UnsupportedOperationException ArithmeticException NumberFormatException IndexOutOfBoundsException NoSuchElementException
Throwable Error Comparable Comparator Lazy Function Suppress Deprecated JvmStatic JvmField JvmName JvmOverloads Volatile Synchronized
Number CharSequence StringBuilder ArrayList HashMap HashSet LinkedHashMap LinkedHashSet ArrayDeque Iterator ListIterator Enum Annotation
Charsets System Math Thread Runnable Character Integer Object Class AutoCloseable StringBuffer Appendable InterruptedException
SecurityException OutOfMemoryError Void IntArray LongArray ByteArray CharArray DoubleArray FloatArray BooleanArray ShortArray
RegexOption MatchResult Throws Override Target Retention Repeatable PublishedApi OptIn IntRange LongRange CharRange ClosedRange
Entry Companion NotImplementedError AssertionError KClass ThreadLocal Process Runtime""".split())
NEEDS = {
    "withContext": (r"\bwithContext\s*[({]", "kotlinx.coroutines.withContext"),
    "launch": (r"\blaunch\s*(\([^)]*\))?\s*\{", "kotlinx.coroutines.launch"),
    "delay": (r"(?<![.\w])delay\(", "kotlinx.coroutines.delay"),
    "runBlocking": (r"\brunBlocking\b", "kotlinx.coroutines.runBlocking"),
    "yield": (r"(?<![.\w])yield\(\)", "kotlinx.coroutines.yield"),
    "ensureActive": (r"(?<![.\w])ensureActive\(\)", "kotlinx.coroutines.ensureActive"),
    "currentCoroutineContext": (r"\bcurrentCoroutineContext\(\)", "kotlinx.coroutines.currentCoroutineContext"),
    "remember": (r"(?<![.\w])remember\s*[({]", "androidx.compose.runtime.remember"),
    "rememberSaveable": (r"\brememberSaveable\s*[({]", "androidx.compose.runtime.saveable.rememberSaveable"),
    "mutableStateOf": (r"\bmutableStateOf\s*[(<]", "androidx.compose.runtime.mutableStateOf"),
    "mutableIntStateOf": (r"\bmutableIntStateOf\(", "androidx.compose.runtime.mutableIntStateOf"),
    "mutableFloatStateOf": (r"\bmutableFloatStateOf\(", "androidx.compose.runtime.mutableFloatStateOf"),
    "mutableStateMapOf": (r"\bmutableStateMapOf\b", "androidx.compose.runtime.mutableStateMapOf"),
    "mutableStateSetOf": (r"\bmutableStateSetOf\b", "androidx.compose.runtime.mutableStateSetOf"),
    "produceState": (r"\bproduceState\b", "androidx.compose.runtime.produceState"),
    "rememberCoroutineScope": (r"\brememberCoroutineScope\(", "androidx.compose.runtime.rememberCoroutineScope"),
    "collectAsStateWithLifecycle": (r"\bcollectAsStateWithLifecycle\(", "androidx.lifecycle.compose.collectAsStateWithLifecycle"),
    "asStateFlow": (r"\.asStateFlow\(\)", "kotlinx.coroutines.flow.asStateFlow"),
    "hiltViewModel": (r"\bhiltViewModel\b", "androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel"),
    "viewModelScope": (r"\bviewModelScope\b", "androidx.lifecycle.viewModelScope"),
    "rememberLauncherForActivityResult": (r"\brememberLauncherForActivityResult\(", "androidx.activity.compose.rememberLauncherForActivityResult"),
    "BackHandler": (r"\bBackHandler\b", "androidx.activity.compose.BackHandler"),
}
FLOW_UPDATE = (r"\.update\s*\{", "kotlinx.coroutines.flow.update")
HARMLESS_WILDCARDS = {"androidx.compose.material.icons.filled"}   # only supplies Icons.Default.* properties, never types

for f, (src, code, pkg, mod, is_test) in file_info.items():
    full, imp_names, wild = set(), set(), []
    for m in re.finditer(r"^import ([\w.*]+)(?: as (\w+))?\s*$", src, re.M):
        path, alias = m.group(1), m.group(2)
        if path.endswith(".*"): wild.append(path[:-2]); continue
        full.add(path); imp_names.add(alias or path.rsplit(".", 1)[1])
        if path.startswith("com.omnifiles."):
            p, name = path.rsplit(".", 1)
            d = decls.get(p, {}).get(name)
            ln = src[:m.start()].count("\n") + 1
            if d is None: bad(f, ln, f"import {path} does not resolve to any declaration")
            else:
                vis, dmod, df = d
                if vis == "private" and df != f: bad(f, ln, f"{name} is private in {df.relative_to(ROOT)}")
                if vis == "internal" and dmod != mod: bad(f, ln, f"{name} is internal to {dmod.name} but used from {mod.name}")

    body = "\n".join(l for l in code.splitlines() if not l.startswith(("import ", "package ")))
    def has(fqn):
        pk = fqn.rsplit(".", 1)[0]
        return fqn in full or any(w == pk for w in wild)
    def line_of(rx):
        m = re.search(rx, body); return body[:m.start()].count("\n") + 1 if m else 0
    for name, (rx, fqn) in NEEDS.items():
        if re.search(rx, body) and not has(fqn):
            if name == "hiltViewModel" and "hiltViewModel" in imp_names: continue
            bad(f, line_of(rx), f"uses {name} without importing {fqn}")
    if re.search(FLOW_UPDATE[0], body) and not has(FLOW_UPDATE[1]) and "MutableStateFlow" in body:
        bad(f, line_of(FLOW_UPDATE[0]), f"uses MutableStateFlow.update without importing {FLOW_UPDATE[1]}")
    for m in re.finditer(r"\b(val|var)\s+\w+(?:\s*:\s*[^=\n]+)?\s+by\s+(?:remember|mutableStateOf|rememberSaveable|mutableIntStateOf|mutableFloatStateOf|produceState|derivedStateOf|\w+(?:\.\w+)*\.collectAsStateWithLifecycle)", body):
        need = ["androidx.compose.runtime.getValue"] + (["androidx.compose.runtime.setValue"] if m.group(1) == "var" else [])
        for fqn in need:
            if not has(fqn): bad(f, body[:m.start()].count("\n") + 1, f"'by' delegate needs import {fqn}")

    if any(not w.startswith("com.omnifiles") and w not in HARMLESS_WILDCARDS for w in wild): continue
    declared_here = set(re.findall(r"\b(?:class|interface|object|typealias|enum class)\s+(\w+)", src))
    declared_pkg = set(decls.get(pkg, {}))
    for m in re.finditer(r"(?<![.\w\"'$])([A-Z][A-Za-z0-9_]*[a-z][A-Za-z0-9_]*)\b", body):
        nm = m.group(1)
        if nm in imp_names or nm in declared_here or nm in declared_pkg or nm in STD: continue
        if any(nm in decls.get(w, {}) for w in wild): continue
        bad(f, body[:m.start()].count("\n") + 1, f"'{nm}' is not imported or declared (missing import?)")
        break

print(f"checked {len(files)} Kotlin files")
if problems:
    print(f"\n{len(problems)} problem(s):"); [print(" -", p) for p in problems]; sys.exit(1)
print("OK: source checks passed")
