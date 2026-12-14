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
    static final String NAME_WORDS = "시기, 주제 낱말이 필요한 자료 이름에만 있지 않음";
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
        for (String id : reportBasisMissing(bp, formTrap, questions)) {
            bad.add(id + " 문장에 회사 보고 기준을 가리키는 말(월보에 기재할, 심사표에 기재되는 등)이 없습니다. 산식은 말하지 말고 어느 보고 기준의 값인지만 문장에 넣으세요");
        }
        return warnOrOk(REPORT_BASIS, bad, "함정 문항 문장이 보고 기준을 가리킵니다.");
    }

    /** 문장이 보고 기준을 가리키는가 */
    static boolean pointsAtBasis(String content) {
        return content != null && BASIS_WORD.matcher(content).find();
    }

    /**
     * 함정이 답을 바꾸는 문항(설계도 기준): 함정의 caughtBy 문항, 같은 근거나 함정에 빠진 답을 보기로 가진 문항
     * (BizBlueprintService.trapQuestionNames), 그리고 구할 값이 함정 설명(what)의 핵심 낱말을 쓰는 문항(7차 farm-market: Q1, Q4는 caughtBy가 아니어도 같은 정의를 탄다).
     * 문항 번호(Q1 …)를 순서대로 돌려준다
     */
    static List<String> trapQuestionIds(BlueprintDto bp) {
        Set<String> ids = new LinkedHashSet<>();
        for (var f : nz(bp.flaws())) {
            if (f.wrongAnswer() == null || f.wrongAnswer().isBlank()) continue;
            Set<String> caught = new LinkedHashSet<>();
            Matcher q = Q_NUM.matcher(f.caughtBy() == null ? "" : f.caughtBy());
            while (q.find()) caught.add("Q" + q.group(1));
            // caughtBy 문항은 그 답이 함정의 기본 해석 값과 같으면 갈릴 일이 없어 보지 않는다
            for (String id : caught) {
                var c = caseOf(bp, id);
                if (c != null && !GenTextService.norm(c.expected()).equals(GenTextService.norm(f.wrongAnswer()))) ids.add(id);
            }
            for (String name : BizBlueprintService.trapQuestionNames(bp, f)) {
                var c = caseOf(bp, name);
                if (c != null && !caught.contains(normId(name)) && !GenTextService.norm(c.expected()).equals(GenTextService.norm(f.wrongAnswer()))) ids.add(normId(name));
            }
            Set<String> words = new LinkedHashSet<>(BizQuestionService.askWords(f.what()));
            words.removeAll(GENERIC_WORDS);
            for (var c : BizQuestionService.ordered(bp)) {
                if (c.name() == null || caught.contains(normId(c.name()))) continue;
                if (BizQuestionService.askWords(c.ask()).stream().anyMatch(words::contains)) ids.add(normId(c.name()));
            }
        }
        return ids.stream().sorted(java.util.Comparator.comparingInt(BizQuestionService::number)).toList();
    }

    private static final Set<String> GENERIC_WORDS = Set.of("이번", "지난", "분기", "월별", "합계", "값", "기준", "단순", "합산", "계산", "실제", "대신", "아니라", "보고", "함정");

    private static String normId(String name) {
        return name == null ? "" : name.replace(" ", "");
    }

    private static BlueprintDto.Case caseOf(BlueprintDto bp, String id) {
        return nz(bp.cases()).stream().filter(x -> x.name() != null && normId(x.name()).equalsIgnoreCase(normId(id)) && !x.judgment()).findFirst().orElse(null);
    }

    /** 보고 기준을 가리키지 않는 함정 문항 번호. 보고 산식 함정이 아니면 빈 목록 */
    static List<String> reportBasisMissing(BlueprintDto bp, String formTrap, BizQuestionsDto questions) {
        if (!REPORT_TRAPS.contains(trapCode(formTrap))) return List.of();
        List<String> out = new ArrayList<>();
        // 12차: 비함정 문항(일반 계산)까지 보고 기준 말을 요구하면 오탐이므로 hiddenFlaws 의 caughtBy 문항에만 건다
        for (String id : caughtIds(bp)) {
            var text = nz(questions == null ? null : questions.questions()).stream().filter(x -> x != null && id.equalsIgnoreCase(normId(x.id()))).findFirst().orElse(null);
            if (text != null && text.content() != null && !pointsAtBasis(text.content())) out.add(id);
        }
        return out;
    }

    /**
     * 자동 재작성 대상: 함정에 실제로 걸린(caughtBy) 문항이면서 그 답이 함정의 기본 해석 값과 다른 문항만.
     * 함정 설명 낱말을 쓰거나 흔한 오답만 같은 문항은 뺀다(8차 308: 출장월 기준 문항에 "월보에 기재할"을 끼워 지급월로도 읽혔다)
     */
    static List<String> reportBasisMissingCaught(BlueprintDto bp, String formTrap, BizQuestionsDto questions) {
        return reportBasisMissing(bp, formTrap, questions);
    }

    /** 함정의 caughtBy 문항 중 그 답이 함정의 기본 해석 값과 다른 문항 번호 */
    static Set<String> caughtIds(BlueprintDto bp) {
        Set<String> caught = new LinkedHashSet<>();
        for (var f : nz(bp.flaws())) {
            if (f.wrongAnswer() == null || f.wrongAnswer().isBlank()) continue;
            Matcher q = Q_NUM.matcher(f.caughtBy() == null ? "" : f.caughtBy());
            while (q.find()) {
                String id = "Q" + q.group(1);
                var c = caseOf(bp, id);
                if (c != null && !GenTextService.norm(c.expected()).equals(GenTextService.norm(f.wrongAnswer()))) caught.add(id);
            }
            // 13차: 객관식 보기에 함정에 빠진 답(defaultAnswer)이 있는 문항도 같은 함정에 걸린다(445 Q1, 447 Q1: 단서가 없어 정직한 계산이 오답 보기가 됨)
            String wrong = GenTextService.norm(f.wrongAnswer());
            for (var c : BizQuestionService.ordered(bp)) {
                if (c.name() == null || c.judgment() || nz(c.choices()).isEmpty()) continue;
                if (GenTextService.norm(c.expected()).equals(wrong)) continue;
                if (nz(c.choices()).stream().anyMatch(ch -> GenTextService.norm(ch).equals(wrong))) caught.add(normId(c.name()));
            }
        }
        return caught;
    }

    private static final Pattern KEY_METHOD_WORD = Pattern.compile("산출|계산\\s*방식|계산법|산식|규칙|평균|가중|정해지지|하나로");

    /**
     * 지난 값 대조형 함정(pastResult, altPastResult, altRule 이 있고 pastResult 숫자가 필요한 문서에 있으며 altPastResult 와 다름)이 있으면
     * 규칙은 지난 값으로 하나로 정해진다. 그 경우 정답 키 점검이 "산출 방식이 자료에 없다"고 내는 M2 위반은 버린다(8차 regional-appointment: 답 노출 점검과 반대로 요구해 교착)
     */
    static boolean settledByPastValue(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        return !settledFlaws(bp, docs).isEmpty();
    }

    static List<String> settledFlaws(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        Set<String> inDocs = new LinkedHashSet<>();
        for (var d : nz(docs)) {
            if (!nz(bp.neededFiles()).contains(d.path())) continue;
            for (String p : nz(d.pages())) inDocs.addAll(BizNumbersService.numbers(PdfMarkdownService.plain(p)));
        }
        List<String> out = new ArrayList<>();
        for (var f : nz(bp.flaws())) {
            if (blankText(f.pastResult()) || blankText(f.altPastResult()) || blankText(f.altRule())) continue;
            Set<String> want = BizNumbersService.numbers(f.pastResult());
            if (want.isEmpty() || want.stream().noneMatch(inDocs::contains) || want.equals(BizNumbersService.numbers(f.altPastResult()))) continue;
            out.add("- " + f.what() + " | 지난 값 " + f.pastResult() + " (정답 규칙), 다른 규칙(" + f.altRule() + ")이면 " + f.altPastResult() + ": 자료의 지난 값과 맞는 규칙은 하나뿐");
        }
        return out;
    }

    private static boolean blankText(String s) {
        return s == null || s.isBlank();
    }

    /** 정답 키 점검 위반 중 지난 값으로 이미 정해진 계산 규칙을 문제 삼는 M2 위반인가 */
    static boolean keyViolationSettled(com.pair.domain.taskgen.dto.ReviewResultDto.Violation v) {
        if (v == null || v.item() == null || !v.item().strip().equalsIgnoreCase("M2")) return false;
        String stage = v.stage() == null ? "" : v.stage().strip().toUpperCase();
        String text = (v.quote() == null ? "" : v.quote()) + " " + (v.fix() == null ? "" : v.fix());
        if (stage.equals("ANSWER") || stage.equals("QUESTIONS") || text.contains("단위") || text.contains("판단 지점")) return false;
        return KEY_METHOD_WORD.matcher(text).find();
    }

    private static final Set<String> NAME_STOP =Set.of("보고서", "회의록", "메일", "공문", "수치표", "대장", "자료", "명세", "정산", "결과", "요약", "내역", "문서", "기록", "현황");
    private static final String[][] KO_MONTHS = {{"십이월", "12월"}, {"십일월", "11월"}, {"시월", "10월"}, {"십월", "10월"}, {"구월", "9월"}, {"팔월", "8월"}, {"칠월", "7월"},
            {"유월", "6월"}, {"육월", "6월"}, {"오월", "5월"}, {"사월", "4월"}, {"삼월", "3월"}, {"이월", "2월"}, {"일월", "1월"}};

    private static String normMonths(String s) {
        String t = s == null ? "" : s;
        for (String[] m : KO_MONTHS) t = t.replace(m[0], m[1]);
        return t;
    }

    /**
     * 6장 "이름과 크기만 보고 고를 수 없게"(7차 검토 299, 293): 설명과 문항이 쓰는 시기, 주제 낱말(9월, 구월, 가을 …)이 필요한 자료 이름에만 있고
     * 관련 적은 자료 이름에는 없으면 이름만 보고 필요한 자료가 골라진다. 경고만 낸다
     */
    static GenCheckResultDto nameWords(BlueprintDto bp, String visibleRequest, BizQuestionsDto questions) {
        StringBuilder text = new StringBuilder(normMonths(visibleRequest));
        for (var q : nz(questions == null ? null : questions.questions())) if (q != null && q.content() != null) text.append(' ').append(normMonths(q.content()));
        String request = text.toString();
        List<String> fillerTitles = nz(bp.fillers()).stream().map(f -> normMonths(BizCheckService.titleOf(f.path()))).toList();
        Set<String> hit = new LinkedHashSet<>();
        for (String path : fillerTitles.isEmpty() ? List.<String>of() : nz(bp.neededFiles())) { // 관련 적은 자료가 없으면 견줄 이름이 없다
            for (String w : normMonths(BizCheckService.titleOf(path)).split("[^가-힣A-Za-z0-9]+")) {
                if (w.length() < 2 || NAME_STOP.contains(w) || !request.contains(w)) continue;
                if (fillerTitles.stream().noneMatch(t -> t.contains(w))) hit.add(w);
            }
        }
        List<String> bad = hit.isEmpty() ? List.of() : List.of("설명이나 문항이 쓰는 낱말 " + hit + " 이(가) 필요한 자료 이름에만 있고 관련 적은 자료 이름에는 없습니다. 이름만 보고 필요한 자료가 골라지니 "
                + "관련 적은 자료 이름에도 같은 시기, 주제 낱말을 쓰세요(내용은 답과 상관없게)");
        return warnOrOk(NAME_WORDS, bad, "필요한 자료 이름에만 있는 시기, 주제 낱말이 없습니다.");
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
                    // 지난 사건 문장("마감 검토에서 …구분함."), 기간("7월부터 10월까지"), 마감용·마감 반영 같은 말은 기한이 아니다(19차: 5개 중 3개가 오탐)
                    if (!DocDateFixService.isDeadlineText(line)) continue;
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

    static final String REQUIREMENT_END = "요구사항 줄이 문장으로 끝남";
    /** 줄 끝이 연결어미(…하고, …하며, …해서, …이고)이거나 쉼표인 요구사항: 다음 줄과 이어지는 끊긴 문장(19차 housing: "3. …일치시키고"). 번호 뒤 본문 끝만 본다 */
    private static final Pattern DANGLING_END = Pattern.compile("(?:하고|시키고|하며|하여|해서|이고|이며|으며|면서|한 뒤|한 후|[,，、])\\s*$");

    /** 연결어미로 끊긴 요구사항 줄을 경고로 낸다(다음 줄과 이어 읽어야 해서 응시자가 요구를 잘못 읽는다) */
    static GenCheckResultDto requirementEnds(List<String> requirements) {
        List<String> bad = new ArrayList<>();
        for (String r : nz(requirements)) {
            if (r != null && DANGLING_END.matcher(r.strip()).find()) bad.add(shorten(r));
        }
        return warnOrOk(REQUIREMENT_END, bad, "요구사항 줄이 모두 문장으로 끝납니다.");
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
