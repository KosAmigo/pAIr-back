package com.pair.domain.taskgen.service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;

/**
 * 과제 하나의 가상 회사 설정: 회사 이름 하나와 인물 7~8명(이름·부서·직급).
 * 과제의 모든 문서(필러 포함)가 이 목록의 사람만 쓴다.
 */
public final class CompanyRosterService {

    private CompanyRosterService() {}

    /** 머리 정보에 코드가 넣어 두는 작성 부서 팀장 이름(결재란용, PDF 머리 표에는 나오지 않는다) */
    public static final String LEAD_KEY = "결재 팀장";

    public static final String CHECK = "문서 속 사람이 회사 인물 목록과 맞음";

    /** 인물 한 명. role 은 EXEC(임원)·LEAD(팀장)·MEMBER(팀원) */
    public record Person(String name, String dept, String rank, String role) {

        public String label() {
            return name + " " + rank;
        }
    }

    private static final List<String> DEPTS = List.of("총무팀", "재무팀", "영업팀", "구매팀", "인사팀", "운영팀", "기획팀", "마케팅팀");
    private static final List<String> MEMBER_RANKS = List.of("사원", "주임", "대리", "과장", "차장");
    private static final List<String> SURNAMES = List.of("김", "이", "박", "최", "정", "강", "조", "윤", "장", "임", "한", "오");
    private static final List<String> GIVEN = List.of("서연", "민수", "지훈", "수진", "하늘", "도현", "예린", "준호", "소연", "태민", "유나", "지원", "현우", "다은");
    private static final String EXEC_DEPT = "경영지원";
    private static final Set<String> ALL_RANKS = Set.of("사원", "주임", "대리", "과장", "차장", "부장", "팀장", "이사", "상무", "전무");
    private static final String SEOUL = "서울특별시 중구 ";
    private static final List<String> STREETS = List.of("청계로", "을지로", "세종대로", "남대문로", "퇴계로", "충무로");

    private static final Pattern DEPT_WORD = Pattern.compile("(?<![가-힣])([가-힣]{2,8}(?:팀|센터|본부|파트|실|부))(?![가-힣])");
    /** 부서 이름이 아닌데 끝말이 같은 말 */
    private static final Set<String> NOT_DEPT = Set.of("회의실", "사무실", "상황실", "강의실", "연구실", "교실", "대기실", "휴게실", "일부", "전부", "대부", "지부", "분실", "현실", "진실", "내부", "외부");
    private static final int MAX_DEPTS = 5;

    /** 글에 나온 부서 이름("배차팀 순회 업무 보고" → 배차팀). 3글자 이상 "~팀·~실·~센터·~본부·~파트·~부"만 본다 */
    public static List<String> deptsIn(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = DEPT_WORD.matcher(text);
        while (m.find()) {
            String d = m.group(1);
            if (d.length() >= 3 && !NOT_DEPT.contains(d) && !out.contains(d)) out.add(d);
        }
        return out;
    }

    /**
     * 과제 하나의 인물 설정: 회사 이름, 부서 목록(설계도 문서 이름·역할에 나온 부서 먼저, 모자라면 기본 부서), 문서별로 정해진 작성 부서.
     * 같은 입력이면 늘 같은 목록이다
     */
    public record Cast(String company, List<String> depts, Map<String, String> wantByPath, Map<String, String> dateByPath) {

        /** 문서별 날짜 없이 만든다(테스트·옛 코드용: 머리 날짜는 모델이 쓴 대로 둔다) */
        public Cast(String company, List<String> depts, Map<String, String> wantByPath) {
            this(company, depts, wantByPath, Map.of());
        }

        public static Cast of(String company) {
            return new Cast(company, List.of(), Map.of());
        }

        /** 코드가 정한 이 문서의 작성일(yyyy-MM-dd). 정하지 않았으면 null */
        String date(String path) {
            return dateByPath.get(path);
        }

        /** 문서별 날짜를 더한 복사본 */
        Cast withDates(Map<String, String> dates) {
            return new Cast(company, depts, wantByPath, dates);
        }

        /** 이 문서를 쓴 부서(문서 이름에 부서가 있으면 그 부서). 없으면 null */
        String want(String path) {
            return wantByPath.get(path);
        }
    }

    /** 설계도의 문서 이름·역할에 나온 부서로 만든 설정. 문서 이름의 부서가 그 문서의 작성 부서다(이름에 없으면 역할의 부서). docs 는 {경로, 역할} */
    public static Cast cast(String company, List<String[]> docs) {
        List<String> depts = new ArrayList<>();
        Map<String, String> want = new java.util.HashMap<>();
        for (String[] d : docs) {
            List<String> inTitle = deptsIn(BizCheckService.titleOf(d[0]));
            for (String x : inTitle) if (!depts.contains(x)) depts.add(x);
            if (!inTitle.isEmpty()) want.put(d[0], inTitle.getFirst());
        }
        for (String[] d : docs) {
            List<String> inRole = deptsIn(d.length > 1 ? d[1] : "");
            for (String x : inRole) if (!depts.contains(x) && depts.size() < MAX_DEPTS) depts.add(x);
            if (!want.containsKey(d[0]) && !inRole.isEmpty()) want.put(d[0], inRole.getFirst());
        }
        // 13차: 파일 이름에 부서가 있는 문서(필러 포함)의 부서는 5개를 넘어도 버리지 않는다(버리면 작성 부서와 문서번호 접두가 파일 이름과 어긋난다)
        List<String> kept = depts;
        want.values().removeIf(w -> !kept.contains(w));
        return new Cast(company, depts, want);
    }

    /** 회사 이름으로 정한 인물(기본 부서만) */
    public static List<Person> roster(String company) {
        return roster(Cast.of(company));
    }

    /** 인물: 임원 1, 부서마다 팀장 1(3~5개), 팀원 3~5명(부서마다 한 명 이상). 같은 설정이면 늘 같은 목록 */
    public static List<Person> roster(Cast cast) {
        Random rnd = new Random(String.valueOf(cast.company()).hashCode());
        List<String> depts = new ArrayList<>(cast.depts());
        List<String> rest = new ArrayList<>(DEPTS);
        Collections.shuffle(rest, rnd);
        for (String d : rest) {
            if (depts.size() >= 3) break;
            if (!depts.contains(d)) depts.add(d);
        }
        Set<String> used = new LinkedHashSet<>(Set.of("김서연")); // 프롬프트 예시에 자주 나와 문서마다 똑같이 쓰이는 이름
        List<Person> out = new ArrayList<>();
        out.add(new Person(newName(rnd, used), EXEC_DEPT, "이사", "EXEC"));
        for (String d : depts) out.add(new Person(newName(rnd, used), d, "팀장", "LEAD"));
        int members = Math.max(3 + rnd.nextInt(2), depts.size());
        for (int i = 0; i < members; i++) {
            out.add(new Person(newName(rnd, used), depts.get(i % depts.size()), MEMBER_RANKS.get(rnd.nextInt(MEMBER_RANKS.size())), "MEMBER"));
        }
        return out;
    }

    /** 기본 이름이 모두 쓰인 뒤(부서가 많은 과제)에만 쓰는 이름. 앞의 14개로 정해지던 기존 결과는 바뀌지 않는다 */
    private static final List<String> EXTRA_GIVEN = List.of("나연", "승민", "채원", "보라", "시우", "아린", "재윤", "가은", "동현", "세영", "윤서", "다인", "건우", "서윤", "하린", "주원");

    private static String newName(Random rnd, Set<String> used) {
        for (int tries = 0; tries < 200; tries++) {
            String surname = SURNAMES.get(rnd.nextInt(SURNAMES.size()));
            String given = GIVEN.get(rnd.nextInt(GIVEN.size()));
            if (used.stream().noneMatch(u -> u.substring(1).equals(given)) && used.add(surname + given)) return surname + given;
        }
        for (String given : EXTRA_GIVEN) {
            String name = SURNAMES.get(rnd.nextInt(SURNAMES.size())) + given;
            if (used.stream().noneMatch(u -> u.substring(1).equals(given)) && used.add(name)) return name;
        }
        throw new IllegalStateException("회사 인물 이름이 모자랍니다");
    }

    private static List<Person> members(Cast cast) {
        return roster(cast).stream().filter(p -> p.role().equals("MEMBER")).toList();
    }

    public static Person authorOf(String company, String path) {
        return authorOf(Cast.of(company), path);
    }

    /** 문서마다 정해 주는 작성자(보낸 사람): 문서 이름의 부서가 있으면 그 부서 팀원, 없으면 팀원 중 경로로 고른다. 같은 문서는 늘 같은 사람 */
    public static Person authorOf(Cast cast, String path) {
        List<Person> m = members(cast);
        String want = cast.want(path);
        if (want != null) {
            List<Person> inDept = m.stream().filter(p -> p.dept().equals(want)).toList();
            if (!inDept.isEmpty()) return inDept.get(Math.floorMod(path.hashCode(), inDept.size()));
        }
        return m.get(Math.floorMod(path.hashCode(), m.size()));
    }

    public static Person find(String company, String text) {
        return find(Cast.of(company), text);
    }

    /** 이름이 목록에 있으면 그 사람, 없으면 null */
    public static Person find(Cast cast, String text) {
        if (text == null) return null;
        for (Person p : roster(cast)) if (text.contains(p.name())) return p;
        return null;
    }

    public static Person pick(String company, String value, String seed) {
        return pick(Cast.of(company), value, seed);
    }

    /** 값에 목록의 사람이 있고 문서 이름의 부서와 맞으면 그 사람, 아니면 문서 이름 부서의 팀원(작성자·보낸 사람 칸용) */
    public static Person pick(Cast cast, String value, String seed) {
        Person p = find(cast, value);
        String want = cast.want(seed);
        return p != null && (want == null || p.dept().equals(want)) ? p : authorOf(cast, seed);
    }

    public static Person other(String company, String value, String seed, Person not) {
        return other(Cast.of(company), value, seed, not);
    }

    /** 받는 사람·참조 칸: 목록의 사람이면 그 사람, 아니면 seed 로 고른 다른 사람(보낸 사람 제외) */
    public static Person other(Cast cast, String value, String seed, Person not) {
        Person p = find(cast, value);
        if (p != null && !p.equals(not)) return p;
        List<Person> all = roster(cast).stream().filter(x -> !x.equals(not) && !x.role().equals("EXEC")).toList();
        return all.get(Math.floorMod(seed.hashCode(), all.size()));
    }

    public static String attendees(String company, String value, Person author, String seed) {
        return attendees(Cast.of(company), value, author, seed);
    }

    /** 참석자 칸: 목록의 사람만("이름 부서", 쉼표로 이음). 목록 밖 이름은 버리고 2명 아래면 작성자 외 팀원·팀장을 채운다 */
    public static String attendees(Cast cast, String value, Person author, String seed) {
        List<Person> out = new ArrayList<>();
        out.add(author);
        for (Person p : roster(cast)) {
            if (value != null && value.contains(p.name()) && !out.contains(p) && !p.role().equals("EXEC")) out.add(p);
        }
        List<Person> rest = roster(cast).stream().filter(p -> !out.contains(p) && !p.role().equals("EXEC")).toList();
        int h = Math.floorMod(seed.hashCode(), 1000);
        for (int i = 0; out.size() < 3 && i < rest.size(); i++) {
            Person p = rest.get((h + i) % rest.size());
            if (!out.contains(p)) out.add(p);
        }
        return String.join(", ", out.stream().map(p -> p.name() + " " + p.dept()).toList());
    }

    /** 작성 프롬프트에 넣는 인물 목록 */
    public static String promptBlock(String company) {
        return promptBlock(Cast.of(company));
    }

    public static String promptBlock(Cast cast) {
        StringBuilder sb = new StringBuilder("이 회사의 사람(이 과제의 모든 문서가 이 목록의 사람만 쓰고, 이름·부서·직급을 바꾸거나 목록 밖 사람을 지어내지 않는다. 같은 사람은 어느 문서에서나 같은 부서·직급이다):\n");
        for (Person p : roster(cast)) sb.append("- ").append(p.name()).append(" / ").append(p.dept()).append(" / ").append(p.rank()).append('\n');
        return sb.toString();
    }

    /** 회사 주소(가짜): 바닥글에 찍는다 */
    public static String address(String company) {
        int h = Math.floorMod(String.valueOf(company).hashCode(), 10_000);
        return SEOUL + STREETS.get(h % STREETS.size()) + " " + (h / 6 % 190 + 10) + ", " + (h / 60 % 12 + 3) + "층";
    }

    /** 회사 전화(가짜) */
    public static String phone(String company) {
        return String.format("02-555-01%02d", Math.floorMod(String.valueOf(company).hashCode(), 100));
    }

    /** 결재칸 하나: label 은 칸 이름, text 는 도장에 찍을 이름, date 는 "06/03", jeongyeol 은 "전결", 둘 다 없으면 아직 결재 전(빈칸) */
    public record Stamp(String label, String name, String date, boolean delegated) {

        public boolean signed() {
            return name != null && !name.isEmpty();
        }
    }

    /**
     * 결재란 세 칸(담당·팀장·임원). 담당은 작성자가 작성일에, 팀장은 작성자 부서의 팀장이 같은 날~다음 날, 임원은 임원이 그 뒤 하루 안팎에 결재한다.
     * 문서 번호로 정한 몇 가지 모양: 모두 결재 / 임원 전 / 팀장 전 / 임원 전결. 작성일보다 앞선 날짜는 없다
     */
    public static List<Stamp> approval(Map<String, String> meta) {
        String company = meta.getOrDefault("회사명", "");
        String authorText = java.util.Objects.requireNonNullElse(meta.get("작성자"), "");
        Person author = find(company, authorText);
        String authorName = author != null ? author.name() : authorText.strip().split("\\s+")[0];
        String dept = author != null ? author.dept() : meta.getOrDefault("작성 부서", "");
        List<Person> all = roster(company);
        Person lead = all.stream().filter(p -> p.role().equals("LEAD") && p.dept().equals(dept)).findFirst()
                .orElse(all.stream().filter(p -> p.role().equals("LEAD")).findFirst().orElse(all.getFirst()));
        String leadName = meta.getOrDefault(LEAD_KEY, lead.name());
        Person exec = all.stream().filter(p -> p.role().equals("EXEC")).findFirst().orElse(all.getFirst());
        LocalDate date = dateOf(meta.get("작성일"));
        int h = Math.floorMod(meta.getOrDefault("문서번호", authorText).hashCode(), 10);
        LocalDate leadDate = date == null ? null : date.plusDays(h % 2);
        LocalDate execDate = leadDate == null ? null : leadDate.plusDays(1 + h % 2);
        List<Stamp> out = new ArrayList<>();
        out.add(new Stamp("담당", authorName, md(date), false));
        out.add(h == 0 ? new Stamp("팀장", null, null, false) : new Stamp("팀장", leadName, md(leadDate), false));
        if (h <= 2) out.add(new Stamp("임원", null, null, false));
        else if (h <= 4) out.add(new Stamp("임원", null, null, true));
        else out.add(new Stamp("임원", exec.name(), md(execDate), false));
        return out;
    }

    private static LocalDate dateOf(String s) {
        if (s == null) return null;
        Matcher m = Pattern.compile("\\d{4}-\\d{2}-\\d{2}").matcher(s);
        if (!m.find()) return null;
        try {
            return LocalDate.parse(m.group());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String md(LocalDate d) {
        return d == null ? "" : String.format("%02d/%02d", d.getMonthValue(), d.getDayOfMonth());
    }

    private static final Pattern NAME_RANK = Pattern.compile("(?<![가-힣])([가-힣]{3})\\s?(" + String.join("|", ALL_RANKS) + ")");
    private static final Pattern NAME_DEPT = Pattern.compile("([가-힣]{3})\\s*[(/ ]\\s*([가-힣]{2,4}팀)");

    /** 글 속 사람 문제: 목록에 없는 "이름 직급", 목록 사람의 부서·직급이 다른 경우 */
    static List<String> problems(String company, String text) {
        return problems(Cast.of(company), text);
    }

    static List<String> problems(Cast cast, String text) {
        List<Person> all = roster(cast);
        Set<String> out = new LinkedHashSet<>();
        for (String frag : BizNameFragmentService.hits(text)) out.add("이름 조각 호칭 \"" + frag + "\"으로 시작하는 문장이 있습니다(참석자 명단의 이름을 쓰거나 호칭을 뺍니다)");
        Matcher m = NAME_RANK.matcher(text);
        while (m.find()) {
            String name = m.group(1);
            Person p = all.stream().filter(x -> x.name().equals(name)).findFirst().orElse(null);
            if (p == null) {
                if (DocKindService.isPerson(name)) out.add(name + " " + m.group(2) + "은(는) 회사 인물 목록에 없습니다");
            } else if (!p.rank().equals(m.group(2))) {
                out.add(name + "의 직급은 " + p.rank() + "인데 " + m.group(2) + "로 적혀 있습니다");
            }
        }
        m = NAME_DEPT.matcher(text);
        while (m.find()) {
            String name = m.group(1);
            Person p = all.stream().filter(x -> x.name().equals(name)).findFirst().orElse(null);
            if (p != null && !p.dept().equals(m.group(2))) out.add(name + "의 부서는 " + p.dept() + "인데 " + m.group(2) + "로 적혀 있습니다");
        }
        return new ArrayList<>(out);
    }

    /** 경고만: 문서가 목록에 없는 사람이나 다른 부서·직급을 쓰면 알린다(머리 정보는 코드가 맞춰 두므로 본문을 본다) */
    public static GenCheckResultDto check(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        Cast cast = DocKindService.cast(bp);
        List<String> bad = new ArrayList<>();
        for (var d : docs == null ? List.<BizDraftDto.DocDraft>of() : docs) {
            if (d.pages() == null || !d.path().endsWith(".pdf")) continue;
            Set<String> ps = new LinkedHashSet<>();
            for (String p : d.pages()) ps.addAll(problems(cast, PdfMarkdownService.plain(p)));
            if (!ps.isEmpty()) bad.add(BizCheckService.titleOf(d.path()) + ": " + String.join(", ", ps));
        }
        return bad.isEmpty() ? new GenCheckResultDto(CHECK, true, "문서에 쓰인 사람이 모두 회사 인물 목록과 맞습니다.")
                : new GenCheckResultDto(CHECK, false, String.join(" / ", bad), GenCheckResultDto.WARN);
    }
}
