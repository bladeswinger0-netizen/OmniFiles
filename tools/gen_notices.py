#!/usr/bin/env python3
"""Regenerates THIRD_PARTY_NOTICES.md from feature/home/.../Notices.kt (the same list the About screen shows)."""
import re, pathlib
root = pathlib.Path(__file__).resolve().parent.parent
src = (root / "feature/home/src/main/java/com/omnifiles/feature/home/Notices.kt").read_text()
out = ["# Third-party notices", "",
       "OmniFiles is built on the open-source projects below, each used under its own license. The same list appears in the app (Home, Info icon).", ""]
expected = len(re.findall(r'Notice\(\s*"', src))
found = 0
for m in re.finditer(r'Notice\(\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*listOf\(([^)]*)\)(?:,\s*note\s*=\s*((?:"[^"]*"\s*\+?\s*)+))?\s*,?\s*\)', src, re.S):
    found += 1
    name, lic, url, _, note = m.groups()
    out += [f"## {name}", f"- License: {lic}", f"- {url}"]
    if note: out.append("- " + "".join(re.findall(r'"([^"]*)"', note)))
    out.append("")
assert found == expected, f"parsed {found} of {expected} notices: fix the regex or the list format"
out += ["## Before publishing",
        "Add the full license texts (Apache-2.0 from https://www.apache.org/licenses/LICENSE-2.0.txt, the JSch BSD text, the Bouncy Castle MIT text, "
        "and the complete UnRAR license from https://www.rarlab.com/rar_add.htm) as files under app/src/main/res/raw and link them from the About screen. "
        "License names above are as declared by each project; confirm them when you upgrade a library."]
(root / "THIRD_PARTY_NOTICES.md").write_text("\n".join(out) + "\n")
print("wrote THIRD_PARTY_NOTICES.md with", found, "entries")
