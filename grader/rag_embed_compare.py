"""조각 임베딩 DB 저장 효과 비교: 같은 응시를 바꾸기 전 / 바꾼 뒤 첫 번(filled) / 두 번째(db)로 채점한 실험 폴더들을 받아
채점 1건의 임베딩 토큰·시간·고른 조각 수를 표로 보여 주고, 고른 조각 수나 총점이 달라졌는지 표시한다.
실행: python -X utf8 -I grader/rag_embed_compare.py grader/runs/<바꾸기 전> grader/runs/<첫 번> grader/runs/<두 번째>
(폴더는 2개 이상, rag_compare.py 와 같은 구조: <폴더>/results/*.json)
"""
import collections, json, os, sys


def load(run):
    """응시(attemptId)마다 결과들의 referenceDocs 와 총점을 모은다."""
    out = collections.defaultdict(list)
    for f in sorted(os.listdir(os.path.join(run, "results"))):
        r = json.load(open(os.path.join(run, "results", f), encoding="utf-8"))
        out[r["attemptId"]].append((r.get("referenceDocs") or {}, r.get("total")))
    return out


def avg(xs):
    xs = [x for x in xs if x is not None]
    return sum(xs) / len(xs) if xs else None


def cell(v, fmt="{:.0f}"):
    return "-" if v is None else fmt.format(v)


if len(sys.argv) < 3:
    sys.exit(__doc__)

runs = [(os.path.basename(os.path.normpath(p)), load(p)) for p in sys.argv[1:]]
attempts = [a for a in runs[0][1] if all(a in r for _, r in runs)]
cols = [("chunkSource", None), ("embedTokens", "{:.0f}"), ("chunkEmbedTokens", "{:.0f}"), ("queryEmbedTokens", "{:.0f}"),
        ("embedMs", "{:.0f}"), ("searchMs", "{:.0f}"), ("chunksUsed", "{:.1f}"), ("total", "{:.1f}")]

for a in attempts:
    print(f"\n[{a}]")
    print("실험".ljust(28) + "".join(c.rjust(18) for c, _ in cols))
    base = None
    for name, r in runs:
        docs = [d for d, _ in r[a]]
        totals = [t for _, t in r[a]]
        row = []
        for c, fmt in cols:
            if c == "chunkSource":
                row.append(",".join(sorted({str(d.get("chunkSource", "-")) for d in docs})))
            elif c == "total":
                row.append(cell(avg(totals), fmt))
            else:
                row.append(cell(avg([d.get(c) for d in docs]), fmt))
        print(name[:27].ljust(28) + "".join(x.rjust(18) for x in row))
        used, total = avg([d.get("chunksUsed") for d in docs]), avg(totals)
        if base is None:
            base = (used, total, avg([d.get("embedTokens") for d in docs]))
        else:
            tok = avg([d.get("embedTokens") for d in docs])
            notes = []
            if base[2] and tok is not None:
                notes.append(f"임베딩 토큰 {1 - tok / base[2]:+.0%} 절감" if tok <= base[2] else f"임베딩 토큰 {tok / base[2] - 1:+.0%} 증가")
            if used != base[0]:
                notes.append(f"고른 조각 수 달라짐({cell(base[0], '{:.1f}')} → {cell(used, '{:.1f}')})")
            if base[1] is not None and total is not None and abs(total - base[1]) > 0.5:
                notes.append(f"총점 달라짐({base[1]:.1f} → {total:.1f})")
            print("  └ 첫 실험 대비: " + ("; ".join(notes) if notes else "차이 없음"))
