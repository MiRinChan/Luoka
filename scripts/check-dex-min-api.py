#!/usr/bin/env python3
"""Verify that all framework/stdlib references in a DEX (or ZIP containing classes.dex)
are compatible with a target minimum Android API level using dexdump + api-versions.xml.

Nested helper classes named *\\$Api<N> (e.g. AndroidCompat$Api31) are permitted to
reference APIs up to level N (since callers guard them behind SDK_INT >= N).
"""

import argparse
import os
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile


def parse_api(value):
    return int(value.split(".", 1)[0]) if value else 1


def load_api_versions(api_xml):
    tree = ET.parse(api_xml)
    root = tree.getroot()
    classes = {}
    for cls in root.findall("class"):
        name = cls.attrib["name"]
        since = parse_api(cls.attrib.get("since", "1"))
        ext_el = cls.find("extends")
        extends = ext_el.attrib["name"] if ext_el is not None else None
        implements = [el.attrib["name"] for el in cls.findall("implements")]
        methods = {}
        for m in cls.findall("method"):
            methods[m.attrib["name"]] = parse_api(m.attrib.get("since", str(since)))
        fields = {}
        for f in cls.findall("field"):
            fields[f.attrib["name"]] = parse_api(f.attrib.get("since", str(since)))
        classes[name] = (since, extends, implements, methods, fields)
    return classes


def lookup_member(classes, cname, member_key, kind):
    visited = set()
    queue = [cname]
    index = 3 if kind == "method" else 4
    while queue:
        cur = queue.pop(0)
        if cur in visited or cur not in classes:
            continue
        visited.add(cur)
        entry = classes[cur]
        if member_key in entry[index]:
            return entry[index][member_key]
        if entry[1]:
            queue.append(entry[1])
        queue.extend(entry[2])
    return None


def allowed_api_for_class(class_name, min_api):
    match = re.search(r"\$Api(\d+)$", class_name)
    if match:
        return max(min_api, int(match.group(1)))
    return min_api


def dump_dex(dexdump, path):
    if zipfile.is_zipfile(path):
        with tempfile.TemporaryDirectory() as tmp:
            with zipfile.ZipFile(path) as zf:
                zf.extract("classes.dex", tmp)
            extracted = os.path.join(tmp, "classes.dex")
            return subprocess.check_output([dexdump, "-d", extracted]).decode(
                "utf-8", errors="replace"
            )
    return subprocess.check_output([dexdump, "-d", path]).decode(
        "utf-8", errors="replace"
    )


def check_dex(dex_path, classes, dexdump, min_api):
    out = dump_dex(dexdump, dex_path)
    defined = set(
        re.findall(r"^\s*Class descriptor\s*:\s*'L([^;]+);'", out, re.M)
    )
    current_class = "?"
    current_method = "?"
    violations = set()

    for line in out.splitlines():
        m = re.match(r"^\s*Class descriptor\s*:\s*'L([^;]+);'", line)
        if m:
            current_class = m.group(1)
            continue
        m = re.match(r"^\s*name\s*:\s*'([^']+)'", line)
        if m:
            current_method = m.group(1)
            continue

        limit = allowed_api_for_class(current_class, min_api)

        m = re.search(
            r"invoke-[a-z/]+\s+\{[^}]*\},\s+L([^;]+);\.([^:]+):(\S+)", line
        )
        if m:
            cname, mname, msig = m.group(1), m.group(2), m.group(3)
            if cname in defined or cname not in classes:
                continue
            csince = classes[cname][0]
            if csince > limit:
                violations.add(
                    (
                        current_class,
                        current_method,
                        f"CLASS({csince} > {limit}) {cname}.{mname}{msig}",
                    )
                )
            else:
                msince = lookup_member(classes, cname, mname + msig, "method")
                if msince is not None and msince > limit:
                    violations.add(
                        (
                            current_class,
                            current_method,
                            f"METHOD({msince} > {limit}) {cname}.{mname}{msig}",
                        )
                    )
            continue

        m = re.search(
            r"(?:iget|iput|sget|sput)[a-z-]*\s+[^,]+,\s+(?:[^,]+,\s+)?L([^;]+);\.([^:]+):(\S+)",
            line,
        )
        if m:
            cname, fname = m.group(1), m.group(2)
            if cname in defined or cname not in classes:
                continue
            csince = classes[cname][0]
            if csince > limit:
                violations.add(
                    (
                        current_class,
                        current_method,
                        f"CLASS({csince} > {limit}) {cname}.{fname}",
                    )
                )
            else:
                fsince = lookup_member(classes, cname, fname, "field")
                if fsince is not None and fsince > limit:
                    violations.add(
                        (
                            current_class,
                            current_method,
                            f"FIELD({fsince} > {limit}) {cname}.{fname}",
                        )
                    )
            continue

        m = re.search(
            r"(?:new-instance|check-cast|instance-of|const-class)\s+[^,]+,\s+\[?L([^;]+);",
            line,
        )
        if m:
            cname = m.group(1)
            if cname not in defined and cname in classes:
                csince = classes[cname][0]
                if csince > limit:
                    violations.add(
                        (
                            current_class,
                            current_method,
                            f"TYPE({csince} > {limit}) {cname}",
                        )
                    )

    if violations:
        print(
            f"DEX API {min_api} verification FAILED for {dex_path}:",
            file=sys.stderr,
        )
        for cls, meth, detail in sorted(violations):
            print(f"  {cls}.{meth}: {detail}", file=sys.stderr)
        return False
    print(f"DEX API {min_api} check passed: {dex_path}")
    return True


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--min-api", type=int, default=24)
    parser.add_argument("--dexdump", required=True)
    parser.add_argument("--api-versions", required=True)
    parser.add_argument("dex", nargs="+")
    args = parser.parse_args()

    classes = load_api_versions(args.api_versions)
    ok = True
    for dex_path in args.dex:
        if not check_dex(dex_path, classes, args.dexdump, args.min_api):
            ok = False
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
