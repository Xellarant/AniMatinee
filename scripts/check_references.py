"""Check repository-local Markdown references without making network requests."""

import argparse
from dataclasses import dataclass, field
import html
from html.parser import HTMLParser
from pathlib import Path
import re
import subprocess
from urllib.parse import unquote, urlsplit


def blank(value):
    return re.sub(r"[^\n]", " ", value)


def prose(text):
    text = re.sub(r"<!--.*?-->", lambda m: blank(m[0]), text, flags=re.S)
    lines, fence = [], None
    for line in text.splitlines(keepends=True):
        marker = re.match(r"^ {0,3}(`{3,}|~{3,})(.*)$", line)
        if fence:
            lines.append(blank(line))
            if marker and marker[1][0] == fence[0] and len(marker[1]) >= len(fence) and not marker[2].strip():
                fence = None
        elif marker:
            fence = marker[1]
            lines.append(blank(line))
        elif line.startswith(("    ", "\t")):
            lines.append(blank(line))
        else:
            lines.append(line)
    return "".join(lines)


def escaped(text, position):
    count = 0
    while position > 0 and text[position - 1] == "\\":
        position -= 1
        count += 1
    return bool(count % 2)


def closing(text, start, opening, end):
    depth, angle, quote = 0, False, None
    for position in range(start, len(text)):
        if escaped(text, position):
            continue
        char = text[position]
        if opening == "(":
            if quote:
                if char == quote:
                    quote = None
                continue
            if angle:
                if char == ">":
                    angle = False
                continue
            if char == "<":
                angle = True
                continue
            if char in "\"'" and position > start and text[position - 1].isspace():
                quote = char
                continue
        if char == opening:
            depth += 1
        elif char == end:
            depth -= 1
            if depth == 0:
                return position
    return None


def destination(value):
    value = value.strip()
    if value.startswith("<"):
        end = next((i for i, c in enumerate(value[1:], 1) if c == ">" and not escaped(value, i)), None)
        if end is None:
            return None
        value = value[1:end]
    else:
        depth, end = 0, len(value)
        for i, char in enumerate(value):
            if escaped(value, i):
                continue
            if char.isspace() and depth == 0:
                end = i
                break
            if char == "(":
                depth += 1
            elif char == ")":
                depth -= 1
        value = value[:end]
    return html.unescape(re.sub(r"\\([\\`*{}\[\]()#+\-.!_>~])", r"\1", value))


def without_inline_code(text):
    return re.sub(r"(`+)(?!`)(.*?)(?<!`)\1(?!`)", lambda m: blank(m[0]), text, flags=re.S)


def references(text):
    clean = without_inline_code(prose(text))
    definitions, links, errors = {}, [], []
    definition = re.compile(r"^ {0,3}\[([^\]\n]+)\]:\s*(.+)$", re.M)
    label = lambda value: " ".join(value.split()).casefold()
    for match in definition.finditer(clean):
        target = destination(match[2])
        if target is not None:
            definitions.setdefault(label(match[1]), target)
            links.append((clean.count("\n", 0, match.start()) + 1, target))
    clean = definition.sub(lambda m: blank(m[0]), clean)
    consumed = set()
    for start, char in enumerate(clean):
        if char != "[" or escaped(clean, start) or start in consumed:
            continue
        end = closing(clean, start, "[", "]")
        if end is None:
            continue
        line, after = clean.count("\n", 0, start) + 1, end + 1
        if after < len(clean) and clean[after] == "(":
            stop = closing(clean, after, "(", ")")
            if stop is not None:
                target = destination(clean[after + 1:stop])
                if target is not None:
                    links.append((line, target))
        elif after < len(clean) and clean[after] == "[":
            stop = closing(clean, after, "[", "]")
            if stop is not None:
                key = label(clean[after + 1:stop] or clean[start + 1:end])
                consumed.update(range(after, stop + 1))
                if key in definitions:
                    links.append((line, definitions[key]))
                else:
                    errors.append((line, f"Undefined reference label [{key}]"))
        elif label(clean[start + 1:end]) in definitions:
            links.append((line, definitions[label(clean[start + 1:end])]))
    return links, errors


class HtmlAnchors(HTMLParser):
    def __init__(self):
        super().__init__()
        self.ids = set()

    def handle_starttag(self, tag, attrs):
        for name, value in attrs:
            if value is not None and (name == "id" or (tag == "a" and name == "name")):
                self.ids.add(value)


def anchors(text):
    clean, found, used = prose(text), set(), set()
    parser = HtmlAnchors()
    parser.feed(without_inline_code(clean))
    found.update(parser.ids)
    lines = clean.splitlines()
    for i, line in enumerate(lines):
        heading = re.match(r"^ {0,3}#{1,6}\s+(.+?)\s*#*\s*$", line)
        value = heading[1] if heading else None
        if value is None and i + 1 < len(lines) and re.fullmatch(r" {0,3}(?:=+|-+)\s*", lines[i + 1]) and line.strip():
            value = line.strip()
        if value is None:
            continue
        value = re.sub(r"!?\[([^\]]+)\](?:\([^)]*\)|\[[^]]*\])", r"\1", value)
        value = re.sub(r"<[^>]+>", "", value)
        value = re.sub(r"(?<!\w)_{1,2}(.+?)_{1,2}(?!\w)", r"\1", value)
        value = html.unescape(value).replace("`", "").replace("*", "").replace("~", "").lower()
        slug = re.sub(r"[^\w\- ]", "", value).replace(" ", "-")
        unique, number = slug, 0
        while unique in used:
            number += 1
            unique = f"{slug}-{number}"
        used.add(unique)
        found.add(unique)
    return found


@dataclass
class Report:
    local: int = 0
    external: int = 0
    unchecked_anchors: int = 0
    problems: list = field(default_factory=list)


def audit(root, paths):
    root, report, cache = root.resolve(), Report(), {}
    for path in paths:
        source = (path if path.is_absolute() else root / path).resolve()
        if not source.is_relative_to(root):
            report.problems.append((str(path), 1, "Source document leaves repository"))
            continue
        name = source.relative_to(root).as_posix()
        try:
            text = source.read_text(encoding="utf-8-sig")
        except (OSError, UnicodeError) as error:
            report.problems.append((name, 1, f"Cannot read document ({type(error).__name__})"))
            continue
        links, errors = references(text)
        report.problems.extend((name, line, message) for line, message in errors)
        for line, target in links:
            def problem(message):
                report.problems.append((name, line, message))
            try:
                url = urlsplit(target)
            except ValueError:
                problem(f"Invalid link destination: {target}")
                continue
            if url.scheme or url.netloc:
                report.external += 1
                continue
            report.local += 1
            linked = (source.parent / unquote(url.path)).resolve() if url.path else source.resolve()
            if not linked.is_relative_to(root):
                problem(f"Reference leaves repository: {target}")
            elif not linked.exists():
                problem(f"Missing target: {target}")
            elif url.fragment:
                fragment = unquote(url.fragment)
                if linked.is_file() and linked.suffix.lower() in (".md", ".markdown"):
                    if linked not in cache:
                        try:
                            cache[linked] = anchors(linked.read_text(encoding="utf-8-sig"))
                        except (OSError, UnicodeError):
                            problem(f"Cannot read Markdown target: {target}")
                            continue
                    if fragment not in cache[linked]:
                        problem(f"Missing Markdown anchor: {target}")
                elif linked.is_file() and (match := re.fullmatch(r"L(\d+)(?:-L(\d+))?", fragment)):
                    try:
                        count = len(linked.read_text(encoding="utf-8").splitlines())
                        first, last = int(match[1]), int(match[2] or match[1])
                        if not 1 <= first <= last <= count:
                            problem(f"Line reference is outside target: {target}")
                    except (OSError, UnicodeError):
                        problem(f"Line reference targets an unreadable or binary file: {target}")
                else:
                    report.unchecked_anchors += 1
    return report


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("paths", nargs="*", type=Path)
    args = parser.parse_args(argv)
    if args.paths:
        paths = args.paths
    else:
        output = subprocess.check_output(["git", "-C", str(args.root), "ls-files", "-z", "--", "*.md", "*.markdown"], text=True, encoding="utf-8")
        paths = [Path(path) for path in output.split("\0") if path]
    report = audit(args.root, paths)
    for source, line, message in report.problems:
        print(f"{source}:{line}: {message}")
    print(f"Checked {report.local} local references in {len(paths)} Markdown files; "
          f"{report.external} external links excluded; {report.unchecked_anchors} other anchors not checked.")
    return int(bool(report.problems))


if __name__ == "__main__":
    raise SystemExit(main())
