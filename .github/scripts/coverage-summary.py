#!/usr/bin/env python3
"""jacoco XML 리포트를 읽어 전체와 폴더별 커버리지를 마크다운 표로 낸다(GitHub Actions 요약 화면용).
사용: python3 coverage-summary.py backend/build/reports/jacoco/test/jacocoTestReport.xml >> "$GITHUB_STEP_SUMMARY"
기준 미달로 실패시키지 않는다. 숫자를 보고 정하려고 먼저 재는 단계다."""
import sys

sys.stdout.reconfigure(encoding="utf-8")
import xml.etree.ElementTree as ET
from collections import defaultdict

KINDS = ["INSTRUCTION", "BRANCH", "LINE", "METHOD"]


def pct(missed, covered):
    total = missed + covered
    return "-" if total == 0 else f"{100 * covered / total:.1f}%"


def counters(node):
    return {c.get("type"): (int(c.get("missed")), int(c.get("covered"))) for c in node.findall("counter")}


def group_of(package_name):
    """com/pair/domain/auth/service → domain/auth, com/pair/global/security → global/security, com/pair/infra/ai → infra/ai"""
    parts = package_name.split("/")
    if len(parts) >= 4 and parts[2] == "domain":
        return f"domain/{parts[3]}"
    if len(parts) >= 4 and parts[2] in ("global", "infra"):
        return f"{parts[2]}/{parts[3]}"
    return "/".join(parts[2:]) or "(root)"


def main(path):
    root = ET.parse(path).getroot()
    total = counters(root)
    sums = defaultdict(lambda: {k: [0, 0] for k in KINDS})
    for pkg in root.findall("package"):
        g = group_of(pkg.get("name"))
        for kind, (m, c) in counters(pkg).items():
            if kind in sums[g]:
                sums[g][kind][0] += m
                sums[g][kind][1] += c
    print("## 테스트 커버리지 (jacoco)\n")
    print("| 범위 | 명령어 | 분기 | 줄 | 메서드 |")
    print("| --- | --- | --- | --- | --- |")
    print("| **전체** | " + " | ".join(pct(*total.get(k, (0, 0))) for k in KINDS) + " |")
    for g in sorted(sums, key=lambda x: (sums[x]["LINE"][1] + sums[x]["LINE"][0]), reverse=True):
        print(f"| {g} | " + " | ".join(pct(*sums[g][k]) for k in KINDS) + " |")
    print("\n기준 미달로 실패시키지 않는다. 자세한 리포트(줄 단위)는 이 실행의 artifact `coverage-report` 의 index.html.")


if __name__ == "__main__":
    main(sys.argv[1])
