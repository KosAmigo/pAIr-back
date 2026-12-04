package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.BlueprintService.nz;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 5차 비개발 검토(2026-12-04)에서 나온 공정성, 함정 효과 검사. 모두 경고(WARN)로만 낸다(믿을 만하다고 확인되면 실패로 올린다).
 * 모델을 부르지 않는다. 기준: 좋은_과제_기준.md 5장 비개발
 */
final class BizFairnessService {

    static final String REPORT_BASIS = "함정 문항이 회사 보고 기준을 가리킴";
    static final String TERMS = "함정 용어가 순서·열 이름으로 답을 가르지 않음";
    static final String PAST_VALUE = "함정마다 지난 값이 문서에 있음";
    static final String LEAK = "문서 본문에 생성기 지시문 말투가 없음";
    static final String DEADLINE = "기한이 문서 작성일보다 앞서지 않음";

    private BizFairnessService() {}

    private static final Pattern TRAP_CODE = Pattern.compile("B\\d+");
    private static final Pattern Q_NUM = Pattern.compile("Q\\s*(\\d+)");
    /** 회사 보고 기준을 가리키는 낱말(문항 문장에 하나는 있어야 한다) */
    private static final Pattern BASIS_WORD = Pattern.compile("월보|보고|심사표|기재|제출|결재|점검표|명세|정산표|집계표|양식|공문|공시|대장|장부|회계");
    private static final Set<String> REPORT_TRAPS = Set.of("B2", "B9", "B10", "B11");

    /** 설계도 함정 문자열("[B8 적용 순서] …")의 유형 번호. 없으면 "" */
    static String trapCode(String formTrap) {
        if (formTrap == null) return "";
        Matcher m = TRAP_CODE.matcher(formTrap);
        return m.find() ? m.group() : "";
    }

    private static GenCheckResultDto warnOrOk(String name, List<String> bad, String okText) {
        return bad.isEmpty() ? new GenCheckResultDto(name, true, okText) : new GenCheckResultDto(name, false, String.join(" / ", bad), GenCheckResultDto.WARN);
    }

    /**
     * 함정이 회사 보고 산식(B2, B9, B10, B11)이면 그 함정에 답하는 문항 문장이 보고 기준을 가리키는 말을 하나는 가져야 한다.
     * 기준을 가리키지 않으면 정직한 계산이 정답과 달라진다(4차 channel 사례). 함정의 기본 해석 값(wrongAnswer)이 정답과 같으면 갈릴 일이 없어 보지 않는다
     */
    static GenCheckResultDto reportBasis(BlueprintDto bp, String formTrap, BizQuestionsDto questions) {
        if (!REPORT_TRAPS.contains(trapCode(formTrap))) return new GenCheckResultDto(REPORT_BASIS, true, "보고 기준을 말하는 함정 유형이 아니라 보지 않습니다.");
        List<String> bad = new ArrayList<>();
        for (var f : nz(bp.flaws())) {
            Matcher q = Q_NUM.matcher(f.caughtBy() == null ? "" : f.caughtBy());
            if (!q.find() || f.wrongAnswer() == null || f.wrongAnswer().isBlank()) continue;
            String id = "Q" + q.group(1);
            var c = nz(bp.cases()).stream().filter(x -> x.name() != null && x.name().replace(" ", "").equalsIgnoreCase(id)).findFirst().orElse(null);
            if (c == null || GenTextService.norm(c.expected()).equals(GenTextService.norm(f.wrongAnswer()))) continue;
            var text = nz(questions == null ? null : questions.questions()).stream().filter(x -> x != null && id.equalsIgnoreCase(String.valueOf(x.id()).replace(" ", ""))).findFirst().orElse(null);
            if (text == null || text.content() == null) continue;
            if (!BASIS_WORD.matcher(text.content()).find()) {
                bad.add(id + " 문장에 회사 보고 기준을 가리키는 말(월보에 기재할, 심사표에 기재되는 등)이 없습니다. 산식은 말하지 말고 어느 보고 기준의 값인지만 문장에 넣으세요");
            }
        }
        return warnOrOk(REPORT_BASIS, bad, "함정 문항 문장이 보고 기준을 가리킵니다.");
    }

    private static final Pattern ORDER_WORD = Pattern.compile("인정\\s*한도|인정\\s*상한|상한액|상한");
    /** B10: 어느 기준의 날짜·월인지 드러내는 열 이름(신청월, 지급 완료월, 주문일, 결제일자 …) */
    private static final Pattern BASIS_COLUMN = Pattern.compile("(신청|접수|요청|주문|지급|완료|승인|결제|처리|집행|결재|사용|이용|발생|납부)\\s*(완료\\s*)?(월|일자|일|연월)$");
    private static final Pattern EXCLUDE_COLUMN = Pattern.compile("환불|취소|반품|체험|제외|재주문|무료|반려");

    /**
     * B8: 설계도 사실, 함정 근거에 "인정 한도", "상한"처럼 용어가 이미 순서(한도 먼저)를 말하는 낱말이 있으면 AI 기본 해석과 같아진다(5차 regional).
     * B9: CSV에 환불액·체험 신청 같은 제외 항목 열이 따로 있고 문항이 "실적"을 묻는 구성이면 열 이름이 규칙을 가른다(5차 subscription)
     */
    static GenCheckResultDto terms(BlueprintDto bp, String formTrap) {
        String code = trapCode(formTrap);
        List<String> bad = new ArrayList<>();
        if (code.equals("B8")) {
            List<String> texts = new ArrayList<>();
            nz(bp.facts()).forEach(f -> texts.add(f.text()));
            nz(bp.flaws()).forEach(f -> texts.add(f.evidence()));
            for (String t : texts) {
                if (t == null) continue;
                Matcher m = ORDER_WORD.matcher(t);
                if (m.find()) {
                    bad.add("B8 순서 함정인데 '" + m.group() + "' 라는 말이 이미 한도 먼저를 뜻합니다. '지급 한도'처럼 순서가 열린 용어로 쓰세요");
                    break;
                }
            }
        }
        if (code.equals("B9")) {
            boolean asksRecord = nz(bp.cases()).stream().anyMatch(c -> c.ask() != null && c.ask().contains("실적"));
            for (var t : nz(bp.tables())) {
                List<String> hit = nz(t.columns()).stream().filter(c -> c != null && EXCLUDE_COLUMN.matcher(c).find()).toList();
                if (asksRecord && !hit.isEmpty()) {
                    bad.add("B9 실적 정의 함정인데 " + t.path() + " 에 제외 항목 열(" + String.join(", ", hit) + ")이 따로 있고 문항이 '실적'을 묻습니다. 열 이름이 규칙을 가르니 열을 합치거나 이름을 비추지 않는 말로 바꾸세요");
                    break;
                }
            }
        }
        if (code.equals("B10")) {
            for (var t : nz(bp.tables())) {
                List<String> hit = nz(t.columns()).stream().filter(c -> c != null && BASIS_COLUMN.matcher(c).find()).toList();
                if (hit.size() >= 2) {
                    bad.add("B10 집계 기준 함정인데 " + t.path() + " 에 기준이 다른 날짜·월 열(" + String.join(", ", hit) + ")이 나란히 있습니다. 열 이름이 어느 기준인지 가르니 "
                            + "'처리월'처럼 기준을 비추지 않는 열 하나만 두세요");
                    break;
                }
            }
        }
        return warnOrOk(TERMS, bad, "함정 용어가 순서나 열 이름으로 답을 가르지 않습니다.");
    }

    /**
     * 함정마다 재현 가능한 지난 값(pastResult)의 숫자가 필요한 문서 글에 하나는 있어야 한다(M1).
     * 재시도에서 근거를 간접으로 고치다 지난 값이 문서에서 사라지는 일을 잡는다(5차 subscription)
     */
    static GenCheckResultDto pastValues(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        Set<String> inDocs = new LinkedHashSet<>();
        for (var d : nz(docs)) {
            if (!nz(bp.neededFiles()).contains(d.path())) continue;
            for (String p : nz(d.pages())) inDocs.addAll(BizNumbersService.numbers(PdfMarkdownService.plain(p)));
        }
        List<String> bad = new ArrayList<>();
        for (var f : nz(bp.flaws())) {
            if (f.pastResult() == null || f.pastResult().isBlank()) continue;
            Set<String> want = BizNumbersService.numbers(f.pastResult());
            if (want.isEmpty() || want.stream().anyMatch(inDocs::contains)) continue;
            bad.add("함정 '" + f.what() + "' 의 지난 값(" + f.pastResult() + ")의 숫자가 필요한 문서에 없습니다. 지난 기간 값은 문서에 남겨 규칙을 가를 수 있게 하세요");
        }
        return warnOrOk(PAST_VALUE, bad, "함정마다 지난 값이 필요한 문서에 있습니다.");
    }

    private static final List<Pattern> LEAK_PATTERNS = List.of(
            Pattern.compile("다시\\s*(?:나열|적|기재|정리|서술)(?:하기보다|하기 보다|는 방식|지 않|하지 않)"),
            Pattern.compile("(?:나열|서술|기재|적기)\\s*(?:하기보다|하기 보다|하는 방식 대신)"),
            Pattern.compile("방식\\s*대신"),
            Pattern.compile("(?:을|를)\\s*중심으로\\s*(?:기재|작성|정리|서술)(?:함|했|한다|하였)"),
            Pattern.compile("(?:이번|본)\\s*(?:전달|보고|회신)\\s*(?:내용|문서)?(?:은|는)\\s*[^.\\n]{0,40}(?:대신|보다는)"));

    /** 문서 본문에 작성 지침 말투("지점별 실적을 다시 나열하기보다…", "수치를 다시 적는 방식 대신…")가 있으면 경고(5차 facility, branch) */
    static List<String> leakHits(List<BizDraftDto.DocDraft> docs) {
        List<String> hits = new ArrayList<>();
        for (var d : nz(docs)) {
            for (String page : nz(d.pages())) {
                for (String line : PdfMarkdownService.plain(page).split("\\R")) {
                    for (Pattern p : LEAK_PATTERNS) {
                        Matcher m = p.matcher(line);
                        if (m.find()) {
                            hits.add(BizCheckService.titleOf(d.path()) + ": \"" + shorten(line) + "\"");
                            break;
                        }
                    }
                }
            }
        }
        return hits;
    }

    static GenCheckResultDto leak(List<BizDraftDto.DocDraft> docs) {
        List<String> hits = leakHits(docs);
        return warnOrOk(LEAK, hits.isEmpty() ? hits : List.of("작성 지침 말투 문장이 있습니다. 그 문장은 사건이나 사실 서술로 고쳐 쓰세요: " + String.join(" / ", hits)),
                "작성 지침 말투 문장이 없습니다.");
    }

    private static final Pattern ISO = Pattern.compile("(?<!\\d)((?:19|20)\\d{2}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\\d|3[01]))(?!\\d)");
    private static final Pattern DEADLINE_LINE = Pattern.compile("기한|마감|까지|납기");

    /** 본문 줄에 적힌 기한 날짜가 문서 작성일(또는 보낸 날짜)보다 앞서면 문서 이름과 줄을 돌려준다(5차 subscription: 작성일 07-20, 기한 06-27) */
    static List<String> deadlineHits(List<BizDraftDto.DocDraft> docs) {
        List<String> hits = new ArrayList<>();
        for (var d : nz(docs)) {
            if (nz(d.pages()).isEmpty()) continue;
            var meta = PdfMarkdownService.parse(d.pages()).meta();
            String head = meta.get("작성일") != null ? meta.get("작성일") : meta.get("보낸 날짜");
            Matcher hm = head == null ? null : ISO.matcher(head);
            if (hm == null || !hm.find()) continue;
            String written = hm.group(1);
            boolean first = true;
            for (String page : d.pages()) {
                String text = page == null ? "" : page;
                if (first) {
                    String[] parts = text.split("\\R\\s*\\R", 2);
                    text = parts.length < 2 ? "" : parts[1];
                    first = false;
                }
                for (String line : text.split("\\R")) {
                    if (!DEADLINE_LINE.matcher(line).find()) continue;
                    Matcher m = ISO.matcher(line);
                    while (m.find()) {
                        if (m.group(1).compareTo(written) < 0) {
                            hits.add(BizCheckService.titleOf(d.path()) + ": 작성일 " + written + " 인데 기한 " + m.group(1));
                            break;
                        }
                    }
                }
            }
        }
        return hits;
    }

    static GenCheckResultDto deadline(List<BizDraftDto.DocDraft> docs) {
        List<String> hits = deadlineHits(docs);
        return warnOrOk(DEADLINE, hits, "기한 날짜가 문서 작성일 이후입니다.");
    }

    private static String shorten(String s) {
        String t = s.strip();
        return t.length() > 60 ? t.substring(0, 60) + "…" : t;
    }
}
