package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.blank;

import com.pair.domain.task.dto.DeliverableDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 비개발 과제의 산출물 형태: 회신 메일, 의사결정 메모, 1장 보고서, 계산표, 기획안.
 * 코드가 시나리오·판단 지점의 말로 후보를 3개 이하로 좁히고, 같은 배치에서 형태가 고르게 섞이도록 최근에 덜 쓴 형태를 고른다.
 * 형태마다 편집 파일 이름, 시작 틀, 필수 제목(첫 유효 결과 판정), 체크리스트 항목이 다르다. 모델을 부르지 않는다.
 * 최근 선택은 BizPipelineService 가 하나만 들고(싱글톤) 모든 생성 작업이 함께 쓴다
 */
public class DeliverableService {

    /** 형태 하나. keywords 는 시나리오·판단 지점에 이 말이 있으면 후보 점수를 올린다 */
    public enum Kind {
        MAIL_REPLY("회신 메일", "회신 메일.md", List.of("## 본문"),
                List.of("문의", "요청", "회신", "답변", "고객", "거래처", "협력사", "의뢰", "메일", "질의"),
                "a reply mail to the person who made the request: the answer first, then the reasons with figures from the materials",
                List.of("결론(요청에 대한 답)을 본문 첫 문단에 쓴다", "요청한 것에 빠짐없이 답한다", "숫자 근거를 자료 이름과 함께 든다",
                        "고른 쪽과 그 이유를 밝힌다", "남은 위험이나 추가로 확인할 것을 적는다")),
        DECISION_MEMO("의사결정 메모", "의사결정 메모.md", List.of("## 결정할 것", "## 선택지 비교", "## 추천과 이유", "## 더 확인할 것"),
                List.of("안 중", "도입", "채택", "중단", "전환", "결정", "선택", "비교", "승인", "검토", "대안"),
                "a decision memo: what to decide, a table comparing the options, the recommendation with reasons, what is still to be checked",
                List.of("결정할 것을 한 문장으로 쓴다", "선택지마다 장점과 단점을 쓴다", "추천과 이유가 자료의 근거(숫자와 자료 이름)에 기댄다",
                        "함정이 되는 계산을 자료의 기준으로 바르게 했다", "더 확인할 것을 적는다")),
        ONE_PAGE_REPORT("1장 보고서", "1장 보고서.md", List.of("## 요약", "## 현황 수치", "## 건의"),
                List.of("현황", "보고", "점검", "실적", "월간", "분기", "리뷰", "성과", "요약", "집계"),
                "a one-page report: a three-line summary, the current figures, a proposal",
                List.of("요약이 3줄이고 결론이 첫 줄에 있다", "현황 수치가 자료와 맞고 어느 자료인지 밝힌다", "함정이 되는 계산을 자료의 기준으로 바르게 했다",
                        "건의가 현황 수치에서 나온다", "리스크나 한계를 한 줄 적는다")),
        CALC_SHEET("계산표", "계산표.md", List.of("## 계산표", "## 계산 근거"),
                List.of("계산", "산출", "정산", "비용", "예산", "단가", "환불", "수수료", "지급", "청구", "금액", "손익"),
                "a calculation sheet: a markdown table of the values with their formulas, then the grounds of the calculation",
                List.of("계산표의 값마다 계산식이나 자료 출처가 있다", "함정이 되는 규칙을 자료의 기준대로 반영한 값이다", "계산 근거가 표의 숫자와 일치한다",
                        "단위와 반올림 기준을 밝힌다", "고른 방식과 그 이유를 적는다")),
        PLAN("기획안", DeliverableDto.PLAN_FILE, List.of("## 결론", "## 근거", "## 리스크"),
                List.of("기획", "계획", "캠페인", "출시", "로드맵", "개선안", "추진", "운영안", "우선순위"),
                "a one-page plan: conclusion, grounds, risks",
                List.of("결론을 쓴다", "근거 3개를 자료의 숫자와 자료 이름으로 쓴다", "함정이 되는 계산을 자료의 기준으로 바르게 했다",
                        "판단하는 선택과 그 이유를 쓴다", "리스크와 대응을 쓴다"));

        private final String label;
        private final String file;
        private final List<String> headings;
        private final List<String> keywords;
        private final String shape;
        private final List<String> items;

        Kind(String label, String file, List<String> headings, List<String> keywords, String shape, List<String> items) {
            this.label = label;
            this.file = file;
            this.headings = headings;
            this.keywords = keywords;
            this.shape = shape;
            this.items = items;
        }

        public String label() {
            return label;
        }

        public String file() {
            return file;
        }

        /** 첫 유효 결과 판정이 보는 필수 제목 */
        public List<String> headings() {
            return headings;
        }

        /** 체크리스트 '필수 항목'에 들어갈 항목 */
        public List<String> items() {
            return items;
        }
    }

    /** 같은 배치 안에서 형태를 고르게 섞으려고 기억하는 최근 선택 수 */
    static final int RECENT = 8;
    static final int MAX_CANDIDATES = 3;
    private static final List<Kind> PAD = List.of(Kind.DECISION_MEMO, Kind.ONE_PAGE_REPORT, Kind.MAIL_REPLY, Kind.CALC_SHEET, Kind.PLAN);

    private final Deque<Kind> recent = new ArrayDeque<>();

    /** 설계도로 형태를 고르고 기억한다. 메일이면 받는 사람·제목도 채운다 */
    public DeliverableDto choose(BlueprintDto bp) {
        Kind kind;
        synchronized (recent) {
            kind = pick(candidates(bp), List.copyOf(recent));
            recent.addLast(kind);
            if (recent.size() > RECENT) recent.removeFirst();
        }
        return of(kind, bp);
    }

    /** 형태에 맞는 deliverable(파일 이름, 메일 머리) */
    static DeliverableDto of(Kind kind, BlueprintDto bp) {
        return new DeliverableDto(kind.name(), kind.file(), kind == Kind.MAIL_REPLY ? mail(bp) : null);
    }

    /** 시나리오·제목·판단 지점·문서 역할에 말이 많이 나온 형태 순으로 최대 3개(2개 미만이면 기본 순서로 채운다) */
    static List<Kind> candidates(BlueprintDto bp) {
        String text = textOf(bp);
        Map<Kind, Integer> score = new EnumMap<>(Kind.class);
        for (Kind k : Kind.values()) score.put(k, (int) k.keywords.stream().filter(text::contains).count());
        List<Kind> out = new ArrayList<>(score.entrySet().stream().filter(e -> e.getValue() > 0)
                .sorted(Map.Entry.<Kind, Integer>comparingByValue().reversed().thenComparing(e -> e.getKey().ordinal()))
                .map(Map.Entry::getKey).limit(MAX_CANDIDATES).toList());
        for (Kind k : PAD) {
            if (out.size() >= 2) break;
            if (!out.contains(k)) out.add(k);
        }
        return out;
    }

    /** 후보 중 최근에 가장 덜 쓴 형태(같으면 후보 앞쪽) */
    static Kind pick(List<Kind> candidates, List<Kind> recent) {
        return candidates.stream().min(Comparator.comparingLong((Kind k) -> recent.stream().filter(k::equals).count())).orElse(Kind.PLAN);
    }

    private static String textOf(BlueprintDto bp) {
        StringBuilder sb = new StringBuilder();
        if (bp == null) return "";
        for (String s : new String[] {bp.title(), bp.summary(), bp.category(), bp.scenario()}) if (!blank(s)) sb.append(s).append('\n');
        if (bp.judgments() != null) {
            for (var j : bp.judgments()) {
                if (j == null) continue;
                if (!blank(j.question())) sb.append(j.question()).append('\n');
                if (j.options() != null) j.options().forEach(o -> { if (o != null && !blank(o.text())) sb.append(o.text()).append('\n'); });
            }
        }
        if (bp.docs() != null) bp.docs().forEach(d -> { if (d != null && !blank(d.role())) sb.append(d.role()).append('\n'); });
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    /** 회신 메일 머리: 받는 사람은 요청 메일(없으면 첫 문서)을 보낸 사람(문서 작성자), 제목은 "Re: 과제 제목". 참조는 비워 둔다 */
    static DeliverableDto.Mail mail(BlueprintDto bp) {
        String to = "";
        if (bp != null && bp.docs() != null && !bp.docs().isEmpty()) {
            Map<String, String> kinds = DocKindService.assign(bp.docs());
            String path = bp.docs().stream().map(BlueprintDto.Doc::path).filter(p -> "메일".equals(kinds.get(p))).findFirst().orElse(bp.docs().getFirst().path());
            var who = CompanyRosterService.authorOf(DocKindService.cast(bp), path);
            to = who.dept() + " " + who.label();
        }
        String title = bp == null || blank(bp.title()) ? "" : bp.title().strip();
        return new DeliverableDto.Mail(to, "", "Re: " + title);
    }

    /** 응시자가 처음 보는 편집 파일 내용(내용 칸은 비어 있다) */
    public static String template(DeliverableDto d, String title) {
        Kind kind = kindOf(d);
        String head = "# " + title + "\n\n";
        return switch (kind) {
            case MAIL_REPLY -> {
                var m = d.mail() == null ? new DeliverableDto.Mail("", "", "") : d.mail();
                yield "받는 사람: " + nz(m.to()) + "\n\n참조: " + nz(m.cc()) + "\n\n제목: " + nz(m.subject()) + "\n\n## 본문\n";
            }
            case DECISION_MEMO -> head + "## 결정할 것\n\n## 선택지 비교\n\n| 선택지 | 장점 | 단점 | 근거 자료 |\n| --- | --- | --- | --- |\n|  |  |  |  |\n\n## 추천과 이유\n\n## 더 확인할 것\n";
            case ONE_PAGE_REPORT -> head + "## 요약\n\n## 현황 수치\n\n## 건의\n";
            case CALC_SHEET -> head + "## 계산표\n\n| 항목 | 값 | 계산식 |\n| --- | --- | --- |\n|  |  |  |\n\n## 계산 근거\n";
            case PLAN -> head + String.join("\n\n", Kind.PLAN.headings) + "\n";
        };
    }

    /** deliverable 의 형태. 없거나 모르는 값이면 기획안 */
    public static Kind kindOf(DeliverableDto d) {
        if (d == null || blank(d.kind())) return Kind.PLAN;
        try {
            return Kind.valueOf(d.kind());
        } catch (IllegalArgumentException e) {
            return Kind.PLAN;
        }
    }

    /** 모델에게 주는 산출물 안내(작성 요청 글·정답 쪽 입력 뒤에 붙인다) */
    public static String promptBlock(DeliverableDto d) {
        Kind kind = kindOf(d);
        StringBuilder sb = new StringBuilder("\n\n[Deliverable]\nThe candidate's deliverable is ").append(kind.shape).append(", written in the file ")
                .append(kind.file).append(" (Korean name: ").append(kind.label).append("). Wherever the instructions above say 기획안.md or a one-page plan, mean this deliverable and this file.\n")
                .append("Items the deliverable must satisfy (use them as the checklist's '필수 항목', numbered, in this order):\n");
        for (int i = 0; i < kind.items.size(); i++) sb.append(i + 1).append(". ").append(kind.items.get(i)).append('\n');
        return sb.toString();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
