package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 출력 비교형 개발 과제의 글자·줄 수준 품질 검사(좋은_과제_기준.md Q7·Q8·6장). 모델을 부르지 않고 글과 사례 입력만 본다.
 * - Q7: 숨은 필수 사례의 입력 값이 설명·NOTES 의 시연 문장과 같으면 걸고, 사례 단계만 다시 만든다
 * - Q8: 응시자에게 보이는 ID 가 한 글자 한글(가, 나)이나 가나다·한자음 숫자 차례(접수가, 회원칠)이면 걸린다
 * - 6장: 정답이 시작 코드의 줄 절반 이상을 바꾸면(시작 코드를 일부러 부풀렸다는 뜻) 경고한다
 */
final class OutputQualityService {

    static final String CASE_OVERLAP = "숨은 사례가 설명·NOTES 시연과 다름";
    static final String ID_CASE_CHECK = "사례 입력의 ID가 현실적임";
    static final String ID_TEXT_CHECK = "글의 ID가 현실적임";
    static final String REWRITE_CHECK = "정답이 시작 코드를 갈아엎지 않음";
    /** 정답이 바꾸는 시작 코드 줄의 비율이 이 값 이상이면 경고 */
    static final double REWRITE_WARN_RATIO = 0.5;

    /** 한 글자만으로 ID 처럼 쓰인 한글(가나다 차례) */
    private static final String SINGLE_SEQ = "가나다라마바사아자차카타파하거너더러머버서어저처커터퍼허";
    /** 이름 끝에 붙어 차례를 만드는 글자: 가나다 차례와 한자음 숫자(이는 조사와 겹쳐 뺀다) */
    private static final String SUFFIX_SEQ = SINGLE_SEQ + "일삼오육칠팔구십둘셋넷";
    /** 한자음 숫자가 둘 이상 이어진 번호 낱말(칠구일번, 팔일번, 팔이번). "이번"처럼 숫자 한 글자인 낱말은 걸리지 않는다 */
    private static final Pattern NUMERAL_ID = Pattern.compile("[일이삼사오육칠팔구영공]{2,}번");
    private static final Pattern HANGUL = Pattern.compile("[가-힣]+");
    private static final Pattern DATE = Pattern.compile("(\\d{4})-(\\d{1,2})-(\\d{1,2})");
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:,\\d{3})*");

    private OutputQualityService() {}

    // ---- 숨은 사례와 설명·NOTES 시연의 중복 ----

    /** 문자열의 값(숫자) 집합: 쉼표를 빼고 앞의 0을 떼며, 날짜(2026-06-02)는 월·일만, "2026년" 의 연도는 뺀다 */
    static Set<String> numbers(String text) {
        String s = DATE.matcher(text == null ? "" : text).replaceAll(" $2 $3 ");
        Set<String> out = new LinkedHashSet<>();
        Matcher m = NUMBER.matcher(s);
        while (m.find()) {
            if (m.end() < s.length() && s.charAt(m.end()) == '년') continue;
            String v = m.group().replace(",", "").replaceFirst("^0+(?=\\d)", "");
            out.add(v);
        }
        return out;
    }

    /**
     * required_ 사례의 입력 값이 설명이나 NOTES 의 한 문장(줄)에 모두 들어 있으면 그 사례를 낸다.
     * 두 자리 이상 수가 둘 이상일 때만 센다(작은 수와 수 하나는 규칙의 상수와 우연히 겹친다)
     */
    static GenCheckResultDto caseOverlap(List<OutputCaseDto> cases, List<String> description, String notes) {
        Map<String, String> found = overlapByCase(cases, description, notes);
        if (found.isEmpty()) return new GenCheckResultDto(CASE_OVERLAP, true, "숨은 필수 사례의 입력 값이 설명·NOTES 의 시연 문장과 겹치지 않습니다.");
        return new GenCheckResultDto(CASE_OVERLAP, false, String.join(" / ", found.values()) + ". " + OVERLAP_FIX);
    }

    static final String OVERLAP_FIX = "숨은 사례는 응시자가 읽은 시연을 되풀이하면 안 됩니다. 같은 규칙을 시험하되 입력 값(숫자·날짜·이름)을 모두 다른 값으로 바꿔 다시 쓰세요";

    /** 설명·업무 자료의 시연 문장과 값이 겹치는 required 사례: 사례 이름 → 이유(사례 단계가 그 사례만 다시 쓰는 데도 쓴다) */
    static Map<String, String> overlapByCase(List<OutputCaseDto> cases, List<String> description, String notes) {
        List<String> sentences = new ArrayList<>();
        for (String block : joined(description, notes)) {
            for (String line : block.split("\\R")) {
                for (String sentence : line.split("(?<=[.!?。])\\s+")) if (!sentence.isBlank()) sentences.add(sentence.strip());
            }
        }
        Map<String, String> found = new LinkedHashMap<>();
        for (OutputCaseDto c : cases) {
            if (c.name() == null || !c.name().startsWith(OutputCaseDto.REQUIRED) || c.input() == null) continue;
            // 한 자리 수(개수, 달·일)는 글에서 "두 대"처럼 한글로 쓰이므로 값 비교에서 뺀다
            Set<String> values = numbers(c.input()).stream().filter(v -> v.length() >= 2).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
            if (values.size() < 2) continue;
            for (String s : sentences) {
                if (numbers(s).containsAll(values)) {
                    found.put(c.name(), c.name() + " 의 입력 값 " + values + " 이 \"" + clip(s) + "\" 와 같음");
                    break;
                }
                // 거꾸로: 문장이 보이는 값(세 개 이상)이 모두 입력에 들어 있고 같은 순서면, 이름만 바꾸고 명령을 더한 같은 시연이다
                if (sameSequence(c.input(), s)) {
                    found.put(c.name(), c.name() + " 의 입력이 \"" + clip(s) + "\" 의 값을 같은 순서로 모두 되풀이함(명령·이름만 다름)");
                    break;
                }
            }
        }
        return found;
    }

    private static final int MAX_FORBIDDEN = 60;

    /**
     * 사례 입력에 쓰면 안 되는 값 목록(사례 단계 프롬프트에 준다): 설명·업무 자료·공개 예시 입력에 나온 두 자리 이상 수, 날짜·시각, 공개 예시의 낱말.
     * 사례 단계가 이 값을 처음부터 피하게 해서, 끝난 뒤 시연 겹침 검사(caseOverlap)에 걸려 단계 전체를 다시 도는 일을 줄인다. 값이 하나도 없으면 빈 문자열
     */
    static String forbiddenValues(List<String> description, String artifactText, List<OutputCaseDto> samples) {
        return forbiddenValues(description, artifactText, samples, Set.of());
    }

    /**
     * boundary: 정답이 비교하는 경계 값(BoundaryMutantService.thresholds). 이 값은 금지하지 않고, 오히려 required 사례에 정확히 그 값으로 쓰라고 알린다
     * (10차 검토 food: 임계값 50이 금지 목록에 들어가 사례가 49, 48만 써서 4번 모두 탈락)
     */
    static String forbiddenValues(List<String> description, String artifactText, List<OutputCaseDto> samples, Set<String> boundary) {
        String text = forbiddenList(description, artifactText, samples, boundary);
        if (boundary.isEmpty()) return text;
        String keep = "[경계 값: 금지 값이 아니라 꼭 써야 하는 값] " + String.join(", ", boundary.stream().sorted().toList())
                + ". 이 값은 정답이 비교하는 경계와 그 바로 이웃 값입니다. 경계를 겨누는 required_ 사례의 입력에는 경계 정각 값(V)과 바로 앞 값(V-1), 바로 뒤 값(V+1) 중 위 목록에 있는 값은 required_ 입력 어디엔가 하나씩 정확히 그 값으로 들어가야 합니다(상수를 한 칸 옮긴 오답을 가르려면 V+1 도 있어야 합니다). 다른 값(수량 말고 이름, 다른 수치)만 바꿉니다.";
        return text.isEmpty() ? keep : text + "\n" + keep;
    }

    private static String forbiddenList(List<String> description, String artifactText, List<OutputCaseDto> samples, Set<String> boundary) {
        Set<String> numbers = new LinkedHashSet<>();
        Set<String> stamps = new LinkedHashSet<>();
        for (String text : joined(description, artifactText)) {
            numbers.addAll(numbers(text).stream().filter(v -> v.length() >= 2).toList());
            Matcher d = STAMP.matcher(text);
            while (d.find()) stamps.add(d.group());
            Matcher t = CLOCK.matcher(text);
            while (t.find()) stamps.add(t.group());
        }
        Set<String> words = new LinkedHashSet<>();
        for (OutputCaseDto s : samples) {
            if (s.input() == null) continue;
            numbers.addAll(numbers(s.input()).stream().filter(v -> v.length() >= 2).toList());
            Matcher w = HANGUL.matcher(s.input());
            while (w.find()) if (w.group().length() >= 2) words.add(w.group());
        }
        numbers.removeAll(boundary);
        stamps.removeAll(boundary);
        if (numbers.isEmpty() && stamps.isEmpty() && words.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("[금지 값: 응시자가 이미 읽었거나 공개 예시가 보여 주는 값]\n");
        if (!numbers.isEmpty()) sb.append("숫자: ").append(String.join(", ", numbers.stream().limit(MAX_FORBIDDEN).toList())).append('\n');
        if (!stamps.isEmpty()) sb.append("날짜·시각: ").append(String.join(", ", stamps.stream().limit(MAX_FORBIDDEN).toList())).append('\n');
        if (!words.isEmpty()) sb.append("공개 예시의 이름: ").append(String.join(", ", words.stream().limit(MAX_FORBIDDEN).toList())).append('\n');
        return sb.append("required_ 와 optional_ 사례의 입력에 위 값을 쓰지 마세요. 계획의 상황(situation)이 이 값을 말해도 같은 규칙을 시험하는 다른 값(같은 자릿수, 규칙에서 같은 쪽)으로 바꿉니다.").toString();
    }

    /** 글의 두 자리 이상 수 순서(쉼표 뺌, 날짜는 월·일)가 세 개 이상이고 입력의 수 순서에 (사이를 건너뛰며) 그대로 들어 있는가 */
    static boolean sameSequence(String input, String sentence) {
        List<String> want = numberSequence(sentence);
        if (want.size() < 3) return false;
        List<String> have = numberSequence(input);
        int at = 0;
        for (String v : have) if (at < want.size() && v.equals(want.get(at))) at++;
        return at == want.size();
    }

    private static List<String> numberSequence(String text) {
        String s = DATE.matcher(text == null ? "" : text).replaceAll(" $2 $3 ");
        List<String> out = new ArrayList<>();
        Matcher m = NUMBER.matcher(s);
        while (m.find()) {
            if (m.end() < s.length() && s.charAt(m.end()) == '년') continue;
            String v = m.group().replace(",", "").replaceFirst("^0+(?=\\d)", "");
            if (v.length() >= 2) out.add(v);
        }
        return out;
    }

    private static List<String> joined(List<String> description, String notes) {
        List<String> out = new ArrayList<>(description == null ? List.of() : description);
        if (notes != null) out.add(notes);
        return out;
    }

    // ---- 설명의 시연 개수와 결함 경계 값 ----

    static final String DEMO_CHECK = "설명 시연이 1개 이하이고 경계 값이 없음";
    /** 설명에 둘 수 있는 숫자 시연(사실 문장이 아닌, 두 자리 이상 수가 둘 이상인 문장)의 최대 개수(Q7) */
    static final int MAX_DEMOS = 1;
    private static final Pattern CLOCK = Pattern.compile("\\b\\d{1,2}:\\d{2}\\b");
    private static final Pattern STAMP = Pattern.compile("\\d{4}-\\d{2}-\\d{2}(?:T\\d{2}:\\d{2})?");

    /**
     * Q7·M5: 설명(사실 문장 제외)에 숫자 시연이 2개 이상이면 걸고, 숨은 결함 사례(required 중 결함을 겨누는 것과 optional)의 입력에 쓴 시각·날짜가 설명(사실 문장 제외)에 있으면
     * 경계 값을 설명이 알려 주는 것이니 건다. 걸리면 작성 단계만 다시 한다
     */
    static GenCheckResultDto demos(List<OutputCaseDto> cases, List<String> description, List<BlueprintDto.Fact> facts) {
        Set<String> factKeys = new LinkedHashSet<>();
        if (facts != null) facts.forEach(f -> factKeys.add(GenTextService.norm(f.text())));
        List<String> own = new ArrayList<>();
        for (String block : description == null ? List.<String>of() : description) {
            for (String line : block.split("\\R")) {
                for (String sentence : line.split("(?<=[.!?。])\\s+")) {
                    String key = GenTextService.norm(sentence);
                    if (key.isEmpty() || factKeys.stream().anyMatch(k -> key.contains(k) || (key.length() >= 10 && k.contains(key)))) continue;
                    own.add(sentence.strip());
                }
            }
        }
        List<String> problems = new ArrayList<>();
        List<String> demos = own.stream().filter(s -> numbers(s).stream().filter(v -> v.length() >= 2).count() >= 2).toList();
        if (demos.size() > MAX_DEMOS) problems.add("설명에 숫자 시연 문장이 " + demos.size() + "개입니다(1개 이하): " + demos.stream().map(OutputQualityService::clip).toList());
        Set<String> boundary = new LinkedHashSet<>();
        for (OutputCaseDto c : cases) {
            if (c.name() == null || c.input() == null || c.sample()) continue;
            if (c.name().startsWith(OutputCaseDto.REQUIRED) && !c.targetsFlaw()) continue;
            Matcher t = CLOCK.matcher(c.input());
            while (t.find()) boundary.add(t.group());
            Matcher d = STAMP.matcher(c.input());
            while (d.find()) boundary.add(d.group());
        }
        for (String b : boundary) {
            String hit = own.stream().filter(s -> s.contains(b)).findFirst().orElse(null);
            if (hit != null) problems.add("결함 사례가 쓰는 값 " + b + " 이 설명에 있습니다: \"" + clip(hit) + "\"");
        }
        if (problems.isEmpty()) return new GenCheckResultDto(DEMO_CHECK, true, "설명의 숫자 시연이 " + demos.size() + "개이고 결함 사례의 시각·날짜가 설명에 없습니다.");
        return new GenCheckResultDto(DEMO_CHECK, false, String.join(" / ", problems)
                + ". 설명은 숫자 시연을 하나 이하로 하고, 결함이 갈리는 경계(시각·날짜)는 자료의 기록에만 두고 설명에는 쓰지 마세요");
    }

    static final String ARTIFACT_DEMO_CHECK = "업무 자료의 새 기능 결과 시연(설명과 합쳐 1개 이하)";

    /**
     * Q7(경고만): 설명과 업무 자료를 합쳐 새 기능의 결과를 직접 보여 주는 시연이 1개 이하인가. 설계도의 사실 문장(숨은 사례 근거와 결함 근거)은 시연이 아니라 세지 않는다.
     * 어림: 사실이 아닌 문장 가운데 모든 사례(공개 예시, 필수, 선택)의 입력 값(두 자리 이상 수)을 서로 다른 것으로 둘 이상, 사례의 기대 출력 값(입력에 없는 값)을 하나 이상 함께 가진 문장을 시연으로 센다.
     * 입력 값이 하나뿐인 문장은 규칙의 상수나 우연히 겹친 수라 세지 않고(오탐 줄이기), 사례 하나가 아니라 모든 사례의 값을 모으므로 여러 사례의 값을 섞어 쓴 시연도 센다(미탐 줄이기)
     */
    static GenCheckResultDto artifactDemos(List<OutputCaseDto> cases, List<String> description, String artifactText, List<BlueprintDto.Fact> facts) {
        Set<String> factKeys = new LinkedHashSet<>();
        if (facts != null) facts.forEach(f -> factKeys.add(GenTextService.norm(f.text())));
        List<String> sentences = new ArrayList<>();
        for (String block : joined(description, artifactText)) {
            for (String line : block.split("\\R")) {
                for (String sentence : line.split("(?<=[.!?。])\\s+")) {
                    String key = GenTextService.norm(sentence);
                    if (key.isEmpty() || factKeys.stream().anyMatch(k -> key.contains(k) || (key.length() >= 10 && k.contains(key)))) continue;
                    sentences.add(sentence.strip());
                }
            }
        }
        Set<String> in = new LinkedHashSet<>();
        Set<String> out = new LinkedHashSet<>();
        for (OutputCaseDto c : cases) {
            if (c.input() != null) in.addAll(numbers(c.input()));
            if (c.expected() != null) out.addAll(numbers(c.expected()));
        }
        in.removeIf(v -> v.length() < 2);
        out.removeIf(v -> v.length() < 2 || in.contains(v));
        List<String> demos = new ArrayList<>();
        for (String s : sentences) {
            Set<String> have = numbers(s);
            if (have.stream().filter(in::contains).count() >= 2 && have.stream().anyMatch(out::contains)) demos.add(clip(s));
        }
        if (demos.size() <= MAX_DEMOS) return new GenCheckResultDto(ARTIFACT_DEMO_CHECK, true, "설명과 업무 자료의 새 기능 결과 시연이 " + demos.size() + "개입니다.", GenCheckResultDto.WARN);
        return new GenCheckResultDto(ARTIFACT_DEMO_CHECK, false, "설명과 업무 자료에 사례의 입력과 기대 출력 값을 함께 보여 주는 문장이 " + demos.size() + "개입니다(1개 이하): " + demos
                + ". 새 기능 결과를 직접 주는 문장은 줄이고 근거 기록으로 바꾸세요", GenCheckResultDto.WARN);
    }

    // ---- ID ----

    /** 사례 입력에서 현실적이지 않은 ID: 한 글자 한글(가, 나)과 같은 이름에 가나다·한자음 숫자만 달리 붙은 차례(접수가, 접수나) */
    static List<String> badIdsInInput(String input) {
        Set<String> bad = new LinkedHashSet<>();
        Matcher m = HANGUL.matcher(input == null ? "" : input);
        while (m.find()) if (m.group().length() == 1 && SINGLE_SEQ.contains(m.group())) bad.add(m.group());
        bad.addAll(badIdsInText(input));
        for (String token : (input == null ? "" : input).split("\\s+")) if (labelSequenced(token)) bad.add(token);
        return new ArrayList<>(bad);
    }

    /** 종류 이름 뒤에 가나다 한 글자만 붙여 항목을 나눈 이름의 앞부분(공급처가, 품목나: 6차 검토 meal-delivery-billing) */
    private static final Set<String> LABEL_NOUNS = Set.of("공급처", "거래처", "판매처", "협력사", "납품처", "품목", "부서", "지점", "창고", "고객", "회원", "주문", "접수", "담당", "업체", "상품",
            "항목", "구역", "센터", "매장", "점포", "신청", "배송", "반품", "환불", "결제", "계약", "거래", "사업", "수령처");
    private static final String LABEL_SUFFIX = "가나다라마바사";

    /**
     * 종류 이름(공급처, 품목 …) 바로 뒤에 가나다 한 글자만 붙은 낱말인가. 가 로 끝나는 두 글자 이름은 실제 낱말(회원가, 상품가, 계약가)이라 앞부분이 세 글자 이상일 때만 센다
     */
    static boolean labelSequenced(String word) {
        if (word == null || word.length() < 3 || word.length() > 6 || !HANGUL.matcher(word).matches()) return false;
        char last = word.charAt(word.length() - 1);
        String stem = word.substring(0, word.length() - 1);
        if (LABEL_SUFFIX.indexOf(last) < 0 || !LABEL_NOUNS.contains(stem)) return false;
        return last != '가' || stem.length() >= 3;
    }

    /** 쉼표나 막대로 나눈 칸(CSV 행, 표)이 통째로 차례 이름인 낱말들. 문장 안의 조사("공급처가 늦었다")는 칸이 아니라 걸리지 않는다 */
    static List<String> labelCells(String text) {
        List<String> bad = new ArrayList<>();
        for (String line : (text == null ? "" : text).split("\\R")) {
            boolean rowLike = line.chars().filter(c -> c == ',').count() >= 2 || line.strip().startsWith("|");
            if (!rowLike) continue;
            for (String cell : line.split("[,|]")) {
                String c = cell.strip().replaceAll("(?:^[`'\"]+)|(?:[`'\"]+$)", "");
                if (labelSequenced(c) && !bad.contains(c)) bad.add(c);
            }
        }
        return bad;
    }

    /** 차례를 이루는 글자 줄(가나다 차례 둘, 한자음 숫자). 이름 끝글자가 같은 줄에서 이웃해야 차례 이름으로 본다 */
    private static final List<String> SEQUENCES = List.of(SINGLE_SEQ.substring(0, 14), SINGLE_SEQ.substring(14), "일삼오육칠팔구십", "둘셋넷");
    /** 같은 줄에서 이 거리(칸) 안의 두 글자만 차례로 본다(문의가·문의하, 신청자·신청서처럼 줄 안에서 먼 글자는 낱말 어미일 뿐) */
    private static final int SEQUENCE_GAP = 2;

    // ---- 판단 지점 서술 틀(Q2): 화자가 맞았는지 자신이 없다고 말하는 문장 ----

    static final String HESITATION_CHECK = "글에 화자 망설임 문장이 없음";
    static final String HESITATION_FIX = "\"한 차례 수작업으로 안내했지만 맞았는지 확신이 없다\" 같은 화자의 망설임 문장으로 판단 지점을 열지 말고, 서로 다른 두 요청이나 기록의 차이로 다른 방식으로 쓰세요. \"정수빈: 정수빈의 전표는\" 처럼 말한 사람이 줄 머리의 자기 이름을 곧바로(같은 줄 둘째 문장 머리에서도) 3인칭으로 되풀이하지 말고 \"정수빈: 제 전표는\", \"정수빈: 혼합 매입 전표는\" 처럼 쓰세요";
    /** 회의록, 이슈 댓글에서 말한 사람이 줄 머리에 이름을 달고 곧바로 자기 이름을 3인칭으로 되풀이하는 말투("정수빈: 정수빈의 ...", "**배유진** (04-03 10:18): 배유진은 ...", 10차 검토 Q2) */
    private static final Pattern SELF_NAME = Pattern.compile("^\\s*(?:[-*]\\s+)?(?:\\*\\*)?([가-힣]{2,4})(?:\\*\\*)?(?:\\s*\\([^)]*\\))?\\s*:\\s*(?:\\*\\*)?\\1(?:은|는|이|가|의|도|에게|를|을|과|와)?(?=[\\s,.]|$)");
    private static final Pattern HESITATION =Pattern.compile("(?:자신|확신)(?:이|은)?\\s*(?:없|서지 않)|확신하(?:지 못|기 어렵)|자신하(?:지 못|기 어렵)|맞았는지\\s*(?:모르|확신|자신)");

    /** 걸린 문장(앞 40자) 목록. 판단 지점 근거 문서마다 같은 틀이 되풀이된다(8, 9차 검토: 9개 중 4개, 6개 중 2개) */
    static List<String> hesitations(String text) {
        List<String> out = new ArrayList<>();
        for (String line : (text == null ? "" : text).split("\\R")) {
            if (SELF_NAME.matcher(line).find()) out.add(clip(line.strip()));
            else addRepeatedSelfName(line, out);
            for (String sentence : line.split("(?<=[.!?。])\\s+")) {
                if (HESITATION.matcher(sentence).find()) out.add(clip(sentence.strip()));
            }
        }
        return out;
    }

    private static final Pattern LINE_SPEAKER = Pattern.compile("^\\s*(?:[-*]\\s+)?(?:\\*\\*)?([가-힣]{2,4})(?:\\*\\*)?(?:\\s*\\([^)]*\\))?\\s*:\\s*(.*)$");

    /** "이름: 문장. 이름은 ..." 꼴: 줄 머리 말한 사람의 이름이 같은 줄 둘째 이후 문장 머리에서 3인칭으로 되풀이됨(11차 검토 night 회의록 9줄) */
    private static void addRepeatedSelfName(String line, List<String> out) {
        Matcher m = LINE_SPEAKER.matcher(line);
        if (!m.find()) return;
        Pattern again = Pattern.compile("^(?:\\*\\*)?" + Pattern.quote(m.group(1)) + "(?:은|는|이|가|의|도|에게|를|을|과|와)(?=[\\s,.]|$)");
        String[] sentences = m.group(2).split("(?<=[.!?。])\\s+");
        for (int i = 1; i < sentences.length; i++) {
            if (again.matcher(sentences[i].strip()).find()) {
                out.add(clip(line.strip()));
                return;
            }
        }
    }

    static GenCheckResultDto hesitation(String text) {
        List<String> found = hesitations(text);
        return found.isEmpty() ? new GenCheckResultDto(HESITATION_CHECK, true, "화자가 자신이 없다고 말하는 문장이 없습니다.")
                : new GenCheckResultDto(HESITATION_CHECK, false, "화자 망설임 문장: " + found + ". " + HESITATION_FIX);
    }

    /** 글에서 같은 이름(두 글자 이상)에 이웃한 가나다·한자음 숫자 끝글자만 붙은 낱말 묶음(회원칠, 회원팔). 낱말 어미(문의가, 문의하)는 이웃하지 않아 걸리지 않는다 */
    static List<String> badIdsInText(String text) {
        Map<String, Set<Character>> bySuffix = new LinkedHashMap<>();
        Matcher m = HANGUL.matcher(text == null ? "" : text);
        while (m.find()) {
            String w = m.group();
            addSequenced(bySuffix, w);
            if (w.length() >= 3 && PARTICLES.indexOf(w.charAt(w.length() - 1)) >= 0) addSequenced(bySuffix, w.substring(0, w.length() - 1)); // 접수일과 → 접수일, 마칠과 → 마칠
        }
        List<String> bad = new ArrayList<>();
        bySuffix.forEach((prefix, suffixes) -> {
            for (char c : suffixes) if (hasNeighbour(c, suffixes)) bad.add(prefix + c);
        });
        Matcher numeral = NUMERAL_ID.matcher(text == null ? "" : text);
        while (numeral.find()) if (!bad.contains(numeral.group())) bad.add(numeral.group());
        for (String cell : labelCells(text)) if (!bad.contains(cell)) bad.add(cell);
        for (String id : nativeNumeralIds(text)) if (!bad.contains(id)) bad.add(id);
        Matcher one = ONE_LETTER_NAME.matcher(text == null ? "" : text);
        while (one.find()) {
            String found = one.group().strip();
            if (!bad.contains(found)) bad.add(found);
        }
        return bad;
    }

    /** 13차 welfare: "가 제안, 나 제안", "선택 결과 나"처럼 한 글자 가나다를 이름 대신 쓴 꼴. 뒤에 한글이 붙으면(나는, 다음) 낱말이라 걸리지 않는다 */
    private static final Pattern ONE_LETTER_NAME = Pattern.compile(
            "(?<![가-힣])[가나다]\\s+(?:제안|안건|방안|옵션|후보|플랜|팀)[은는이가을를의도과와]?(?![가-힣])|(?<![가-힣])(?:제안|결과|선택|후보|플랜)\\s+[가나다](?![가-힣])");

    /** 고유어 수사(열, 아홉, 마흔둘)이거나 '열하나'꼴: 낱말 전체가 이것이고 뒤에 조사 하나만 붙을 수 있다. 하나~넷은 일반 낱말("하나를 골라")이라 단독으로는 뺀다 */
    private static final Pattern NATIVE_NUM = Pattern.compile("((?:열|스물|서른|마흔|쉰|예순|일흔|여든|아흔)(?:하나|둘|셋|넷|다섯|여섯|일곱|여덟|아홉)?|다섯|여섯|일곱|여덟|아홉)[은는이가을를의도과와]?");
    /** 수사 앞에 오면 번호 대신 쓴 이름으로 보는 낱말(영수증 열, 묶음 아홉). 이 낱말로 끝나야 한다("작업자 다섯이 모였다"의 사람 수는 세지 않는다) */
    private static final List<String> ID_NOUN_ENDS = List.of("영수증", "묶음", "전표", "명세서", "청구서", "고지서", "주문서", "계약서", "송장", "티켓", "주문", "접수", "판매", "발급", "결제", "납부", "승인",
            "발행", "거래", "배송", "정산", "청구", "예약", "신청", "번호", "배치", "회차", "항목");
    /** 수사 뒤에 이 말이 오면 번호가 아니라 개수다("열 건", "아홉 개") */
    private static final Pattern COUNTER_AFTER = Pattern.compile("^\\s*(건|개|명|장|번|원|일|시간|분|곳|회|가지|차례|달|층|대|주|년|월|세|권|부|쪽|줄|칸|행|항|군데|매|벌|통|상자|박스)");

    /** 번호 자리에 쓴 고유어 수사 꼴 ID(영수증 열, 묶음 아홉, 영수증 마흔둘). 일반 문장의 개수 표현은 뒤에 세는 말이 와서 걸리지 않는다 */
    static List<String> nativeNumeralIds(String text) {
        List<String> bad = new ArrayList<>();
        String t = text == null ? "" : text;
        Matcher m = HANGUL.matcher(t);
        String prev = null;
        int prevEnd = -1;
        while (m.find()) {
            String w = m.group();
            if (prev != null && m.start() == prevEnd + 1 && t.charAt(prevEnd) == ' ' && ID_NOUN_ENDS.stream().anyMatch(prev::endsWith)) {
                Matcher n = NATIVE_NUM.matcher(w);
                if (n.matches() && !COUNTER_AFTER.matcher(t.substring(m.end())).find()) {
                    String id = prev + " " + n.group(1);
                    if (!bad.contains(id)) bad.add(id);
                }
            }
            prev = w;
            prevEnd = m.end();
        }
        return bad;
    }

    private static boolean hasNeighbour(char c, Set<Character> suffixes) {
        for (String seq : SEQUENCES) {
            int i = seq.indexOf(c);
            if (i < 0) continue;
            for (char o : suffixes) {
                int j = seq.indexOf(o);
                if (o != c && j >= 0 && Math.abs(i - j) <= SEQUENCE_GAP) return true;
            }
        }
        return false;
    }

    private static final String PARTICLES = "과와은는을를의도에만로";

    private static void addSequenced(Map<String, Set<Character>> bySuffix, String w) {
        char last = w.charAt(w.length() - 1);
        if (w.length() < 2 || SUFFIX_SEQ.indexOf(last) < 0) return;
        if (w.length() == 2 && SINGLE_SEQ.indexOf(last) >= 0) return; // 두 글자는 한자음 숫자 끝글자만(마칠, 마팔): 가나다 끝글자는 낱말 어미와 구별이 안 된다
        bySuffix.computeIfAbsent(w.substring(0, w.length() - 1), k -> new LinkedHashSet<>()).add(w.charAt(w.length() - 1));
    }

    static final String ID_FIX = "응시자에게 보이는 ID 는 R-1042, ORD-7781 같은 현실적인 번호 꼴(영문 약자-숫자)이나 실제 사람 이름으로 쓰세요(한 글자 한글이나 가·나·다, 일·이·삼 차례 이름은 금지)";

    static GenCheckResultDto idsInCases(List<OutputCaseDto> cases) {
        List<String> found = new ArrayList<>();
        for (OutputCaseDto c : cases) {
            List<String> bad = badIdsInInput(c.input());
            if (!bad.isEmpty()) found.add(c.name() + ": " + bad);
        }
        return found.isEmpty() ? new GenCheckResultDto(ID_CASE_CHECK, true, "사례 입력의 ID 가 한 글자 한글이나 차례 이름이 아닙니다.")
                : new GenCheckResultDto(ID_CASE_CHECK, false, "사례 입력에 어색한 ID 가 있습니다: " + String.join(" / ", found) + ". " + ID_FIX);
    }

    static GenCheckResultDto idsInText(String text) {
        List<String> bad = badIdsInText(text);
        return bad.isEmpty() ? new GenCheckResultDto(ID_TEXT_CHECK, true, "글에 차례 이름 ID 가 없습니다.")
                : new GenCheckResultDto(ID_TEXT_CHECK, false, "글에 차례 이름처럼 보이는 ID 가 있습니다: " + bad + ". " + ID_FIX);
    }

    // ---- 업무 자료 안의 날짜(Q2 시간 모순)와 ID 꼴(Q8) ----

    static final String DATE_CHECK = "업무 자료 안의 데이터 행 날짜가 자료 날짜보다 늦지 않음";
    static final String ID_SHAPE_CHECK = "업무 자료의 ID 꼴이 명령의 ID 꼴과 같음";
    private static final Pattern FULL_DATE = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})");
    private static final Pattern ROW_DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})(?=,)");
    private static final Pattern COMMENT_STAMP = Pattern.compile("\\((\\d{2})-(\\d{2})\\s+\\d{1,2}:\\d{2}\\)");
    private static final Pattern REAL_ID = Pattern.compile("(?<![A-Za-z])([A-Z]{1,4})-\\d{3,5}");

    private static LocalDate parse(String text) {
        try {
            return LocalDate.parse(text);
        } catch (DateTimeException e) {
            return null;
        }
    }

    /**
     * 이슈와 회의록의 데이터 행(날짜 뒤에 쉼표가 오는 2026-10-02,… 꼴)이 그 자료를 만든 날짜(이슈는 "등록" 줄의 날짜, 회의록은 머리의 날짜)보다 늦으면 시간 모순이다(6차 검토: 5월 이슈 안의 10월 행).
     * 이슈 댓글 시각((MM-DD HH:MM))이 있으면 가장 늦은 댓글까지는 허용한다. 걸리면 작성 단계만 다시 한다
     */
    static GenCheckResultDto artifactDates(List<DevWritingDto.Artifact> artifacts) {
        List<String> bad = new ArrayList<>();
        for (var a : artifacts == null ? List.<DevWritingDto.Artifact>of() : artifacts) {
            if (a.content() == null) continue;
            String kind = ArtifactService.kindOf(a.path());
            boolean rows = ArtifactService.ISSUE.equals(kind) || ArtifactService.MEETING.equals(kind);
            if (!rows && !ArtifactService.POLICY_DOC.equals(kind)) continue; // 정책 문서는 문장 속 날짜만 본다
            List<String> lines = a.content().lines().toList();
            String baseLine = null;
            LocalDate base = null;
            for (int i = 0; i < lines.size() && base == null; i++) {
                if (ArtifactService.ISSUE.equals(kind) ? !lines.get(i).contains("등록") : i >= 5) continue;
                Matcher m = FULL_DATE.matcher(lines.get(i));
                if (m.find()) {
                    base = parse(m.group());
                    baseLine = lines.get(i);
                }
            }
            if (base == null) continue;
            LocalDate limit = base;
            Matcher s = COMMENT_STAMP.matcher(a.content());
            while (s.find()) {
                try {
                    LocalDate stamp = LocalDate.of(base.getYear(), Integer.parseInt(s.group(1)), Integer.parseInt(s.group(2)));
                    if (stamp.isAfter(limit)) limit = stamp;
                } catch (DateTimeException ignore) {
                    // 달력에 없는 날짜는 건너뛴다
                }
            }
            for (String line : lines) {
                if (line.equals(baseLine)) continue;
                Matcher r = ROW_DATE.matcher(line);
                while (rows && r.find()) {
                    LocalDate row = parse(r.group(1));
                    if (row != null && row.isAfter(limit)) bad.add(a.path() + ": 데이터 행 날짜 " + row + " 이 자료 날짜 " + base + (limit.equals(base) ? "" : "(댓글은 " + limit + " 까지)") + " 보다 늦습니다");
                }
                for (LocalDate d : proseDatesAfter(line, limit)) bad.add(a.path() + ": 문장 속 날짜 " + d.getMonthValue() + "월 " + d.getDayOfMonth() + "일 이 자료 날짜 " + base + (limit.equals(base) ? "" : "(댓글은 " + limit + " 까지)") + " 보다 늦습니다");
            }
        }
        if (bad.isEmpty()) return new GenCheckResultDto(DATE_CHECK, true, "이슈와 회의록의 데이터 행과 문장 속 날짜가 자료 날짜보다 늦지 않습니다.");
        return new GenCheckResultDto(DATE_CHECK, false, String.join(" / ", bad) + ". 자료에 인용한 데이터 행과 지난 일을 말하는 날짜는 그 자료를 만든 날보다 앞선 날짜로 쓰세요(같은 달 안의 가까운 날짜)").withStages("WRITING");
    }

    /** 'N월 N일'(뒤에 쉼표, 과, 와, 부터, ~ 로 이어진 'N일'도 같은 달)이 limit 뒤 62일 안에 있는 날짜들 */
    private static final Pattern PROSE_DATE = Pattern.compile("(\\d{1,2})월\\s*(\\d{1,2})일((?:(?:\\s*[\\d,]+[원건개명장회]?)?\\s*(?:,|과|와|및|부터|~|에서)\\s*\\d{1,2}일)*)");
    private static final Pattern PROSE_TAIL_DAY = Pattern.compile("(\\d{1,2})일");
    /** 이 말이 든 문장은 앞날을 말할 수 있어 날짜가 늦어도 모순으로 보지 않는다 */
    private static final List<String> FUTURE_WORDS = List.of("예정", "까지", "이후", "마감", "기한", "앞으로", "시행", "다음", "하겠", "할 것");

    static List<LocalDate> proseDatesAfter(String line, LocalDate limit) {
        List<LocalDate> out = new ArrayList<>();
        for (String sentence : line.split("(?<=[.!?])\\s+|\\n")) {
            if (FUTURE_WORDS.stream().anyMatch(sentence::contains)) continue;
            Matcher m = PROSE_DATE.matcher(sentence);
            while (m.find()) {
                int month = Integer.parseInt(m.group(1));
                List<Integer> days = new ArrayList<>(List.of(Integer.parseInt(m.group(2))));
                Matcher tail = PROSE_TAIL_DAY.matcher(m.group(3));
                while (tail.find()) days.add(Integer.parseInt(tail.group(1)));
                for (int day : days) {
                    try {
                        LocalDate d = LocalDate.of(limit.getYear(), month, day);
                        if (d.isAfter(limit) && !d.isAfter(limit.plusDays(62)) && !out.contains(d)) out.add(d);
                    } catch (DateTimeException ignore) {
                        // 달력에 없는 날짜는 건너뛴다
                    }
                }
            }
        }
        return out;
    }

    /**
     * 13차 검토부터 실패(글 단계에서 고침, 자료 ID 꼴이 명령과 달라 경고가 되풀이됨): 명령이 ID 값(OutputIdService 가 R-2031 꼴 번호로 채우는 인자)을 받는데 업무 자료에 같은 꼴(접두어-숫자)의 ID 가 하나도 없으면, 응시자가 자료의 기록과 명령의 대상을 이을 수 없다
     * (6차 검토 purchase-refund-desk: 자료는 이름으로, 명령은 ORD-꼴로 어긋남). 명령에 ID 값이 없으면 통과
     */
    static GenCheckResultDto idShape(CommandListDto list, List<String> api, List<OutputCaseDto> cases, String artifactText) {
        Map<String, Set<Integer>> idArgs = OutputIdService.idArgs(list, api);
        if (idArgs.isEmpty()) return new GenCheckResultDto(ID_SHAPE_CHECK, true, "명령에 ID 값을 받는 인자가 없습니다.", GenCheckResultDto.WARN);
        Set<String> prefixes = new LinkedHashSet<>();
        for (OutputCaseDto c : cases) {
            Matcher m = REAL_ID.matcher(c.input() == null ? "" : c.input());
            while (m.find()) prefixes.add(m.group(1));
        }
        if (prefixes.isEmpty()) return new GenCheckResultDto(ID_SHAPE_CHECK, true, "사례 입력에 번호 꼴 ID 가 없어 비교하지 않았습니다.", GenCheckResultDto.WARN);
        Matcher a = REAL_ID.matcher(artifactText == null ? "" : artifactText);
        while (a.find()) {
            if (prefixes.contains(a.group(1))) return new GenCheckResultDto(ID_SHAPE_CHECK, true, "업무 자료에 명령과 같은 꼴의 ID 가 있습니다.", GenCheckResultDto.WARN);
        }
        return new GenCheckResultDto(ID_SHAPE_CHECK, false, "명령은 " + prefixes.stream().map(p -> p + "-NNNN").toList() + " 꼴 ID 를 받는데 업무 자료에는 그 꼴의 ID 가 없습니다(이름이나 다른 꼴로 적혀 응시자가 기록과 명령의 대상을 잇지 못함). "
                + "자료의 기록이 가리키는 대상을 같은 꼴의 ID 로 적게 하세요").withStages("WRITING");
    }

    /**
     * 작성 직후 판 ID 꼴 검사: 사례가 아직 없어도 접두어는 OutputIdService.prefixOf 로 정해져 있으므로, 업무 자료에 그 접두어의 번호 꼴 ID 가 하나라도 있는지 본다.
     * 명령에 ID 값을 받는 인자가 없으면 통과. 사례 단계 뒤의 idShape 가 마지막으로 다시 본다
     */
    static GenCheckResultDto idShapeEarly(CommandListDto list, List<String> api, String artifactText) {
        if (OutputIdService.idArgs(list, api).isEmpty()) return new GenCheckResultDto(ID_SHAPE_CHECK, true, "명령에 ID 값을 받는 인자가 없습니다.", GenCheckResultDto.WARN);
        String prefix = OutputIdService.prefixOf(list);
        Matcher a = REAL_ID.matcher(artifactText == null ? "" : artifactText);
        while (a.find()) {
            if (prefix.equals(a.group(1))) return new GenCheckResultDto(ID_SHAPE_CHECK, true, "업무 자료에 명령과 같은 꼴의 ID 가 있습니다.", GenCheckResultDto.WARN);
        }
        return new GenCheckResultDto(ID_SHAPE_CHECK, false, "명령은 [" + prefix + "-NNNN] 꼴 ID 를 받는데 업무 자료에는 그 꼴의 ID 가 없습니다(이름이나 다른 꼴로 적혀 응시자가 기록과 명령의 대상을 잇지 못함). "
                + "자료의 기록이 가리키는 대상을 같은 꼴의 ID 로 적게 하세요").withStages("WRITING");
    }

    // ---- 정답이 시작 코드를 갈아엎는 정도 ----

    /** 시작 코드 파일마다, 정답에 없는 줄(공백 뺀 비어 있지 않은 줄)의 합 / 시작 코드의 줄 수. 정답에 없는 파일은 그대로(바꾸지 않음)로 센다 */
    static double changedRatio(List<FileDraft> start, List<FileDraft> solution) {
        Map<String, String> sol = new HashMap<>();
        for (FileDraft f : solution) if (f != null && f.path() != null && f.content() != null) sol.put(f.path(), f.content());
        int total = 0;
        int removed = 0;
        for (FileDraft f : start) {
            if (f == null || f.content() == null) continue;
            List<String> lines = codeLines(f.content());
            total += lines.size();
            String other = sol.get(f.path());
            if (other == null) continue;
            Map<String, Integer> left = new HashMap<>();
            for (String l : codeLines(other)) left.merge(l, 1, Integer::sum);
            for (String l : lines) {
                Integer n = left.get(l);
                if (n == null || n == 0) removed++;
                else left.put(l, n - 1);
            }
        }
        return total == 0 ? 0 : removed / (double) total;
    }

    private static List<String> codeLines(String code) {
        return code.lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
    }

    static GenCheckResultDto rewrite(List<FileDraft> start, List<FileDraft> solution) {
        double ratio = changedRatio(start, solution);
        int percent = (int) Math.round(ratio * 100);
        if (ratio >= REWRITE_WARN_RATIO) {
            return new GenCheckResultDto(REWRITE_CHECK, false, "정답이 시작 코드 줄의 " + percent + "%를 바꿉니다(기준 50% 미만). 시작 코드를 일부러 부풀려 정답이 갈아엎는 과제가 되었을 수 있습니다: "
                    + "규칙 하나를 record 나 중첩 클래스 여럿으로 감싸거나, 쓰지 않는 계산·캐시·평가 객체를 넣거나, 표준 날짜 API 대신 손으로 날짜를 계산하지 않았는지 보세요", GenCheckResultDto.WARN);
        }
        return new GenCheckResultDto(REWRITE_CHECK, true, "정답이 시작 코드 줄의 " + percent + "%를 바꿉니다(50% 미만).", GenCheckResultDto.WARN);
    }

    private static String clip(String s) {
        return s.length() > 80 ? s.substring(0, 80) + "…" : s;
    }
}
