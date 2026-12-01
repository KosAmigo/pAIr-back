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
 * 과제 하나의 가상 회사 설정: 회사 이름 하나와 인물 7~8명(이름·부서·직급). 과제의 모든 문서(필러 포함)가 이 목록의 사람만 쓴다.
 * 목록은 회사 이름으로만 정해지는 값이라(같은 이름이면 늘 같은 목록) 설계도 code 에서 정한 회사 이름을 공유하는 문서끼리, 다시 만들어도, PDF 를 찍을 때도 똑같다.
 * 구성: 임원 1명, 팀장 3명(부서마다 1명), 팀원 3~4명. 작성자는 팀원에서 고르고, 결재란의 팀장·임원은 이 목록에서 찾는다.
 */
public final class CompanyRosterService {

    private CompanyRosterService() {}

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

    /** 회사 이름으로 정한 인물 7~8명(순서: 임원, 팀장 3, 팀원) */
    public static List<Person> roster(String company) {
        Random rnd = new Random(String.valueOf(company).hashCode());
        List<String> depts = new ArrayList<>(DEPTS);
        Collections.shuffle(depts, rnd);
        depts = depts.subList(0, 3);
        Set<String> used = new LinkedHashSet<>(Set.of("김서연")); // 프롬프트 예시에 자주 나와 문서마다 똑같이 쓰이는 이름
        List<Person> out = new ArrayList<>();
        out.add(new Person(newName(rnd, used), EXEC_DEPT, "이사", "EXEC"));
        for (String d : depts) out.add(new Person(newName(rnd, used), d, "팀장", "LEAD"));
        int members = 3 + rnd.nextInt(2);
        for (int i = 0; i < members; i++) {
            out.add(new Person(newName(rnd, used), depts.get(i % depts.size()), MEMBER_RANKS.get(rnd.nextInt(MEMBER_RANKS.size())), "MEMBER"));
        }
        return out;
    }

    private static String newName(Random rnd, Set<String> used) {
        while (true) {
            String surname = SURNAMES.get(rnd.nextInt(SURNAMES.size()));
            String given = GIVEN.get(rnd.nextInt(GIVEN.size()));
            if (used.stream().noneMatch(u -> u.substring(1).equals(given)) && used.add(surname + given)) return surname + given; // 이름(성 뺀 부분)도 겹치지 않게
        }
    }

    private static List<Person> members(String company) {
        return roster(company).stream().filter(p -> p.role().equals("MEMBER")).toList();
    }

    /** 문서마다 정해 주는 작성자(보낸 사람): 팀원 중 경로로 고른다. 같은 문서는 늘 같은 사람, 문서마다 다른 사람이 된다 */
    public static Person authorOf(String company, String path) {
        List<Person> m = members(company);
        return m.get(Math.floorMod(path.hashCode(), m.size()));
    }

    /** 이름이 목록에 있으면 그 사람, 없으면 null */
    public static Person find(String company, String text) {
        if (text == null) return null;
        for (Person p : roster(company)) if (text.contains(p.name())) return p;
        return null;
    }

    /** 값에 목록의 사람이 있으면 그 사람의 이름·직급, 없으면 seed 로 고른 팀원(작성자·보낸 사람 칸용) */
    public static Person pick(String company, String value, String seed) {
        Person p = find(company, value);
        return p != null ? p : authorOf(company, seed);
    }

    /** 받는 사람·참조 칸: 목록의 사람이면 그 사람, 아니면 seed 로 고른 다른 사람(보낸 사람 제외) */
    public static Person other(String company, String value, String seed, Person not) {
        Person p = find(company, value);
        if (p != null && !p.equals(not)) return p;
        List<Person> all = roster(company).stream().filter(x -> !x.equals(not) && !x.role().equals("EXEC")).toList();
        return all.get(Math.floorMod(seed.hashCode(), all.size()));
    }

    /** 참석자 칸: 목록의 사람만("이름 부서", 쉼표로 이음). 목록 밖 이름은 버리고 2명 아래면 작성자 외 팀원·팀장을 채운다 */
    public static String attendees(String company, String value, Person author, String seed) {
        List<Person> out = new ArrayList<>();
        out.add(author);
        for (Person p : roster(company)) {
            if (value != null && value.contains(p.name()) && !out.contains(p) && !p.role().equals("EXEC")) out.add(p);
        }
        List<Person> rest = roster(company).stream().filter(p -> !out.contains(p) && !p.role().equals("EXEC")).toList();
        int h = Math.floorMod(seed.hashCode(), 1000);
        for (int i = 0; out.size() < 3 && i < rest.size(); i++) {
            Person p = rest.get((h + i) % rest.size());
            if (!out.contains(p)) out.add(p);
        }
        return String.join(", ", out.stream().map(p -> p.name() + " " + p.dept()).toList());
    }

    /** 작성 프롬프트에 넣는 인물 목록 */
    public static String promptBlock(String company) {
        StringBuilder sb = new StringBuilder("이 회사의 사람(이 과제의 모든 문서가 이 목록의 사람만 쓰고, 이름·부서·직급을 바꾸거나 목록 밖 사람을 지어내지 않는다. 같은 사람은 어느 문서에서나 같은 부서·직급이다):\n");
        for (Person p : roster(company)) sb.append("- ").append(p.name()).append(" / ").append(p.dept()).append(" / ").append(p.rank()).append('\n');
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

    // ----- 결재 -----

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
        String authorText = meta.getOrDefault("작성자", "");
        Person author = find(company, authorText);
        String authorName = author != null ? author.name() : authorText.strip().split("\\s+")[0];
        String dept = author != null ? author.dept() : meta.getOrDefault("작성 부서", "");
        List<Person> all = roster(company);
        Person lead = all.stream().filter(p -> p.role().equals("LEAD") && p.dept().equals(dept)).findFirst()
                .orElse(all.stream().filter(p -> p.role().equals("LEAD")).findFirst().orElse(all.getFirst()));
        Person exec = all.stream().filter(p -> p.role().equals("EXEC")).findFirst().orElse(all.getFirst());
        LocalDate date = dateOf(meta.get("작성일"));
        int h = Math.floorMod(meta.getOrDefault("문서번호", authorText).hashCode(), 10);
        LocalDate leadDate = date == null ? null : date.plusDays(h % 2);
        LocalDate execDate = leadDate == null ? null : leadDate.plusDays(1 + h % 2);
        List<Stamp> out = new ArrayList<>();
        out.add(new Stamp("담당", authorName, md(date), false));
        out.add(h == 0 ? new Stamp("팀장", null, null, false) : new Stamp("팀장", lead.name(), md(leadDate), false));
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

    // ----- 검사 -----

    private static final Pattern NAME_RANK = Pattern.compile("(?<![가-힣])([가-힣]{3})\\s?(" + String.join("|", ALL_RANKS) + ")");
    private static final Pattern NAME_DEPT = Pattern.compile("([가-힣]{3})\\s*[(/ ]\\s*([가-힣]{2,4}팀)");

    /** 글 속 사람 문제: 목록에 없는 "이름 직급", 목록 사람의 부서·직급이 다른 경우 */
    static List<String> problems(String company, String text) {
        List<Person> all = roster(company);
        Set<String> out = new LinkedHashSet<>();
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
        String company = DocKindService.company(bp);
        List<String> bad = new ArrayList<>();
        for (var d : docs == null ? List.<BizDraftDto.DocDraft>of() : docs) {
            if (d.pages() == null || !d.path().endsWith(".pdf")) continue;
            Set<String> ps = new LinkedHashSet<>();
            for (String p : d.pages()) ps.addAll(problems(company, PdfMarkdownService.plain(p)));
            if (!ps.isEmpty()) bad.add(BizCheckService.titleOf(d.path()) + ": " + String.join(", ", ps));
        }
        return bad.isEmpty() ? new GenCheckResultDto(CHECK, true, "문서에 쓰인 사람이 모두 회사 인물 목록과 맞습니다.")
                : new GenCheckResultDto(CHECK, false, String.join(" / ", bad), GenCheckResultDto.WARN);
    }
}
