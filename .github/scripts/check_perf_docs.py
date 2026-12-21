#!/usr/bin/env python3
"""Structure checks for docs/perf: tables, index completeness, headings, links.

Stdlib only; exits non-zero with one message per finding. Written after two bugs of the same family
shipped unnoticed: index rows appended after the last prose bullet, where CommonMark treats them as a
lazy continuation of that list item -- GitHub renders literal `| ... |` text and the table never appears.
Nothing failed, so nothing was noticed until a later reader counted rows against files.
"""
from __future__ import annotations
import argparse, os, re, sys

ROW = re.compile(r'^\|(?:[^|]|\[.*?\])*')                    # line beginning a table row
SEP = re.compile(r'^\|[\s:|-]+\|$')                          # |---|---| divider
ID_ROW = re.compile(r'^\|\s*\[(\d{4})\]\(([^)\s]+\.md)\)')   # index row: | [0001](file.md)
HEADING = re.compile(r'^#{1,6}\s')
LINK = re.compile(r'\[[^\]]*\]\((?!https?:)([^)#\s]+)(#[^)]*)?\)')

def findings_for(path: str) -> list[str]:
    out: list[str] = []
    lines = open(path, encoding='utf-8').read().split('\n')

    # group consecutive '|'-prefixed lines into blocks, tracking fenced code regions
    fence, blocks, cur = False, [], []
    for idx, line in enumerate(lines, 1):
        if line.lstrip().startswith('```'):
            fence = not fence
        if not fence and line.startswith('|'):
            if not cur:
                start = idx
            cur.append((idx, line))
        else:
            if cur:
                blocks.append((start, cur)); cur = []
    if cur:
        blocks.append((start, cur))
    if fence:
        out.append(f"{path}: unclosed ``` fence")

    def in_code(n):                       # crude: any fenced region covering this line
        f, seen = False, {}
        for k, l in enumerate(open(path, encoding='utf-8').read().split('\n'), 1):
            if l.lstrip().startswith('```'):
                f = not f
            seen[k] = f
        return seen.get(n, False)

    for start, blk in blocks:
        first_i, first = blk[0]
        well_formed = len(blk) >= 2 and SEP.match(blk[1][1].strip())
        if not well_formed:
            # Rows that are not part of a table render as literal text; usually rows appended after prose.
            prev = lines[first_i - 2].strip() if first_i >= 2 else ''
            glued = bool(prev) and not prev.startswith(('#', '-', '|', '`'))
            out.append(f"{path}:{first_i}: {len(blk)} '|' row(s) outside a table block "
                       f"(no |---| divider){'; glued to preceding prose -> lazy list continuation' if glued else ''}")
            continue
        cols = first.count('|')
        for i, l in blk[2:]:
            if l.count('|') != cols:
                out.append(f"{path}:{i}: table row has {l.count('|')} columns, header has {cols}")
        heading_after = None
        for i, l in [(idx, lines[idx - 1]) for idx in range(blk[-1][0] + 1, min(blk[-1][0] + 4, len(lines)) )]:
            if HEADING.match(l.strip()):
                heading_after = i
        if heading_after is not None and not lines[heading_after - 2].strip():
            pass

    prev_blank = True
    for i, l in enumerate(lines, 1):
        if HEADING.match(l) and not in_code(i) and i > 1 and lines[i - 2].strip():
            out.append(f"{path}:{i}: heading not preceded by a blank line (renders as body text)")
        for m in LINK.finditer(l):
            tgt = m.group(1)
            if tgt.endswith('.md') and not os.path.exists(os.path.join(os.path.dirname(path), tgt)):
                out.append(f"{path}:{i}: broken relative link -> {tgt}")
    text = '\n'.join(lines)
    if text and not text.endswith('\n'):
        out.append(f"{path}: missing trailing newline")
    return out

def check_index(d: str) -> list[str]:
    ip = os.path.join(d, 'README.md')
    if not os.path.exists(ip):
        return []
    out, lines = [], open(ip, encoding='utf-8').read().split('\n')
    conv = next((i for i, l in enumerate(lines, 1) if l.strip() == '## Conventions'), len(lines) + 1)
    rows = [(i, m.group(1), m.group(2)) for i, l in enumerate(lines, 1) if (m := ID_ROW.match(l))]
    ids = [r[1] for r in rows]
    dup = {i for i in ids if ids.count(i) > 1}
    if dup:
        out.append(f"{ip}: duplicate index rows for {sorted(dup)}")
    for i, _id, tgt in rows:
        if i >= conv:
            out.append(f"{ip}:{i}: index row sits below '## Conventions' -> will not render as a table")
        if not os.path.exists(os.path.join(os.path.dirname(ip), tgt)):
            out.append(f"{ip}:{i}: index row points at missing file {tgt}")
    entries = {os.path.basename(f)[:4] for f in glob_md(os.path.dirname(ip))}
    missing = sorted(entries - set(ids))
    if missing:
        out.append(f"{ip}: entries not indexed: {missing}")
    phantom = sorted(set(ids) - entries)
    if phantom:
        out.append(f"{ip}: index rows point at non-existent entries: {phantom}")
    positions = [i for i, _, _ in rows]
    if positions and positions != list(range(positions[0], positions[0] + len(positions))):
        out.append(f"{ip}: index rows are not contiguous (stray '|' rows elsewhere?)")
    return out

def glob_md(d):
    import glob
    return sorted(glob.glob(os.path.join(d, '[0-9][0-9][0-9][0-9]-*.md')))

def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--dir', default='docs/perf')
    args = ap.parse_args(argv)
    files = glob_md(args.dir) + [os.path.join(args.dir, 'README.md')]
    problems = []
    for f in files:
        if os.path.exists(f):
            problems += findings_for(f)
    problems += check_index(args.dir)
    seen, uniq = set(), []
    for p_ in problems:
        if p_ not in seen:
            seen.add(p_); uniq.append(p_)
    if uniq:
        print("docs/perf structure check FAILED:")
        for p_ in sorted(uniq):
            print("  -", p_)
        return 1
    print(f"docs/perf structure check passed ({len(files)} files)")
    return 0

if __name__ == '__main__':
    sys.exit(main())
