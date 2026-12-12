package com.pair.domain.taskgen.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;

/**
 * BIZ 문서 종류(회의록·보고서·정산·대조서·공문)와 종류별 목차 틀.
 * 틀은 resources/taskgen/doc-kinds.md 한 파일에 있다. 문서 목록(설계도 docs)마다 종류를 정하고(한 과제 안에서 같은 종류가 겹치지 않게),
 * 작성 프롬프트에 그 종류의 틀을 넣고, 작성한 문서가 머리 정보와 종류의 소제목을 갖췄는지 검사한다.
 */
public final class DocKindService {

    private DocKindService() {}

    public static final String CHECK = "문서 머리 정보와 종류별 소제목";

    /**
     * 문서 종류별 분량 상한. chars 는 머리 정보를 뺀 본문 글자 수, items 는 번호·가나·목록 줄 수, pages 는 PDF 로 찍었을 때 대략의 쪽 수(쪽당 약 1,600~2,000자).
     * 60분 과제는 자료 전체가 맥락 한도 16,000자의 1.5~1.7배(24,000~27,200자)여야 하고 파일이 7~9개(CSV 포함)라, 상한 평균이 한 파일 3,000자 안팎보다 낮아지면 M6 하한을 못 맞춘다
     * (공문·메일은 짧은 종류라 낮게, 보고서·회의록은 3쪽 안팎으로 높게 잡았다)
     */
    public record Limit(int chars, int items, String pages) {}

    private static final Map<String, Limit> LIMITS = Map.of(
            "공문", new Limit(4000, 12, "1~2"),
            "메일", new Limit(3500, 10, "1~2"),
            "정산·대조서", new Limit(5500, 12, "3"),
            "보고서", new Limit(6000, 14, "3"),
            "회의록", new Limit(6000, 16, "3"));
    /** 한 문서의 표 줄 수(머리줄 포함) 상한: 표 하나는 8행 이하, 표는 둘까지 */
    public static final int MAX_TABLE_ROWS = 20;

    /** 이 종류의 분량 상한, 모르는 종류면 null */
    public static Limit limitOf(String kind) {
        return kind == null ? null : LIMITS.get(kind);
    }

    /** 종류 하나의 틀: 소제목 키워드, 최소 개수, 프롬프트에 넣을 글 */
    public record Kind(String name, List<String> headings, int min, List<String> required, String guide) {}

    private static volatile Map<String, Kind> kinds;

    /** 파일에 적힌 순서(회의록, 보고서, 정산·대조서, 공문) */
    public static Map<String, Kind> kinds() {
        Map<String, Kind> k = kinds;
        if (k == null) kinds = k = load();
        return k;
    }

    private static Map<String, Kind> load() {
        String text;
        try (InputStream in = DocKindService.class.getResourceAsStream("/taskgen/doc-kinds.md")) {
            if (in == null) throw new IllegalStateException("문서 종류 틀 파일을 찾지 못했습니다: taskgen/doc-kinds.md");
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, Kind> out = new LinkedHashMap<>();
        for (String block : text.replace("\r\n", "\n").split("(?m)^# ")) {
            if (block.isBlank()) continue;
            String[] lines = block.split("\n");
            String name = lines[0].strip();
            List<String> headings = List.of();
            int min = 3;
            List<String> required = List.of("문서 종류", "문서번호", "작성일", "작성 부서");
            StringBuilder guide = new StringBuilder();
            boolean inGuide = false;
            for (int i = 1; i < lines.length; i++) {
                String l = lines[i];
                if (inGuide) { guide.append(l).append('\n'); continue; }
                if (l.startsWith("소제목:")) headings = l.substring(4).isBlank() ? List.of() : List.of(l.substring(4).strip().split("\\s*\\|\\s*"));
                else if (l.startsWith("필수:")) required = List.of(l.substring(3).strip().split("\\s*,\\s*"));
                else if (l.startsWith("최소:")) min = Integer.parseInt(l.substring(3).strip());
                else if (l.startsWith("말투:")) guide.append("말투(문장 끝맺음, 사실 문장은 원문 그대로 두고 그 밖의 문장에 적용): ").append(l.substring(3).strip()).append('\n');
                else if (l.startsWith("머리 정보:")) guide.append("머리 정보 키(\"키: 값\" 줄, 맨 앞): ").append(l.substring(6).strip()).append('\n');
                else if (l.startsWith("틀:")) inGuide = true;
            }
            out.put(name, new Kind(name, headings, min, required, guide.toString().strip()));
        }
        return out;
    }

    /**
     * 문서 계획의 문서마다 종류를 정한다. 파일 이름에 종류 말이 있으면 그 종류로 정한다(이름과 종류가 어긋나지 않게, 같은 종류가 겹쳐도 된다).
     * 이름에 없으면 역할 말로 짐작하되 겹치면 아직 안 쓴 종류로 바꾼다(종류 수보다 문서가 많으면 한 바퀴 돈 뒤 겹침을 허용)
     */
    public static Map<String, String> assign(List<BlueprintDto.Doc> docs) {
        List<String> names = new ArrayList<>(kinds().keySet());
        Map<String, String> out = new LinkedHashMap<>();
        Set<String> used = new LinkedHashSet<>();
        for (var d : docs == null ? List.<BlueprintDto.Doc>of() : docs) {
            String byName = guess(d.path().substring(d.path().lastIndexOf('/') + 1));
            String want = byName != null ? byName : guess(d.role() == null ? "" : d.role());
            if (byName == null && (want == null || used.contains(want))) {
                want = null;
                for (String n : names) if (!used.contains(n)) { want = n; break; }
                if (want == null) { used.clear(); want = names.get(out.size() % names.size()); }
            }
            used.add(want);
            out.put(d.path(), want);
        }
        return out;
    }

    /** 제목 끝말로 종류를 정하는 말(끝말이 가장 믿을 만하다: "출장실적 보고서"는 "회의"가 들어 있어도 보고서) */
    private static final List<String[]> SUFFIXES = List.of(
            new String[] {"메일", "이메일", "회신"},
            new String[] {"보고서", "보고", "검토서", "결과서", "분석서"},
            new String[] {"정산서", "정산", "대조서", "대조", "대장", "내역", "명세서", "명세", "집계표", "현황표"},
            new String[] {"공문", "안내", "통보", "공고", "공지", "협조전", "요청서"},
            new String[] {"회의록", "회의", "미팅", "간담회"});
    private static final List<String> KIND_OF_SUFFIX = List.of("메일", "보고서", "정산·대조서", "공문", "회의록");

    static String guess(String s) {
        String t = s.replaceAll("\\.[A-Za-z]{2,4}$", "").replaceAll("[\\s_\\-()\\d]+$", "").strip();
        for (int i = 0; i < SUFFIXES.size(); i++) for (String w : SUFFIXES.get(i)) if (t.endsWith(w)) return KIND_OF_SUFFIX.get(i);
        if (t.contains("메일") || t.contains("회신")) return "메일";
        if (t.contains("정산") || t.contains("대조") || t.contains("대장") || t.contains("내역") || t.contains("명세")) return "정산·대조서";
        if (t.contains("공문") || t.contains("안내") || t.contains("통보") || t.contains("공고") || t.contains("공지")) return "공문";
        if (t.contains("보고") || t.contains("검토") || t.contains("결과")) return "보고서";
        if (t.contains("회의") || t.contains("미팅")) return "회의록";
        return null;
    }

    /** 작성 입력에 붙이는 종류와 틀 */
    public static String promptFor(String kind, String company, String path) {
        return promptFor(kind, CompanyRosterService.Cast.of(company), path);
    }

    public static String promptFor(String kind, CompanyRosterService.Cast cast, String path) {
        String company = cast.company();
        Kind k = kinds().get(kind);
        if (k == null) return "";
        CompanyRosterService.Person author = CompanyRosterService.authorOf(cast, path);
        return "문서 종류: " + kind + "\n이 종류의 구성(머리 정보 문서 종류에는 \"" + kind + "\"를 쓴다):\n" + k.guide() + "\n"
                + "회사 이름: " + company + " (본문에서 회사를 부를 때만 이 이름을 쓴다. 다른 회사 이름을 지어내지 않는다)\n"
                + "머리 정보의 날짜는 연도까지(2026-04-12) 쓴다. 작성자·보낸 사람은 \"" + author.label() + "\"로 쓴다(사람 이름이지 \"지급 담당자\" 같은 역할 이름이 아니다). 작성 부서는 \"" + author.dept() + "\"로 쓴다.\n"
                + CompanyRosterService.promptBlock(cast)
                + "보안 등급은 " + SECURITY + " 중 하나만 쓴다.\n";
    }

    /**
     * 머리 정보 블록과 소제목을 본다. 머리 정보의 종류·문서번호는 withHead 가 코드로 채우므로 거의 실패하지 않는다.
     * 소제목이 틀과 거의 안 맞으면(1개 이하) 실패(작성 다시), 조금 모자라면 경고만 한다(재생성 비용을 아끼려고)
     */
    public static GenCheckResultDto check(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        Map<String, String> assigned = assign(bp.docs());
        List<String> bad = new ArrayList<>();
        List<String> warn = new ArrayList<>();
        for (var d : docs == null ? List.<BizDraftDto.DocDraft>of() : docs) {
            String kindName = assigned.get(d.path());
            Kind kind = kindName == null ? null : kinds().get(kindName);
            if (kind == null || d.pages() == null || d.pages().isEmpty()) continue;
            String problem = problem(kind, d.pages());
            if (problem == null) continue;
            String msg = BizCheckService.titleOf(d.path()) + "(" + kind.name() + "): " + problem;
            if (!PdfMarkdownService.isMarkdown(d.pages()) || hits(kind, d.pages()) <= 1) bad.add(msg);
            else warn.add(msg);
        }
        if (!bad.isEmpty()) return new GenCheckResultDto(CHECK, false, String.join(" / ", bad));
        if (!warn.isEmpty()) return new GenCheckResultDto(CHECK, false, String.join(" / ", warn), GenCheckResultDto.WARN);
        return new GenCheckResultDto(CHECK, true, "문서마다 머리 정보와 종류별 소제목이 있습니다.");
    }

    private static final List<String> COMPANIES = List.of("한빛", "새론", "다온", "미래로", "가온", "누리", "동행", "해든", "아라", "우진", "대성", "온누리");
    /** 사람 이름: 흔한 성으로 시작하는 2~4글자(부서·직함·역할 말로 끝나지 않음) */
    private static final Pattern NAME = Pattern.compile("^[김이박최정강조윤장임한오서신권황안송류전홍고문양손배백허유남심노하곽성차주우구민나진지엄채원천방공현함변염여추도소석선설마길연위표명기반왕금옥육인맹제모탁국어은편용예봉경사부가복태목형피두감호음빈동온][가-힣]{1,3}$");
    private static final Pattern NOT_NAME = Pattern.compile(".*(팀|부|실|과|본부|센터|파트|담당|담당자|관리|운영|직원|사원|주임|대리|과장|차장|부장|실장|이사|책임|선임|매니저)$");
    private static final Set<String> ROLE_WORDS = Set.of("담당자", "담당", "직원", "관리자", "운영자", "책임자", "작성자", "팀원");
    private static final Pattern DATE = Pattern.compile("(?:(\\d{4})\\s*[년.\\-/]\\s*)?(\\d{1,2})\\s*[월.\\-/]\\s*(\\d{1,2})(?:\\s*일)?");
    private static final Pattern YEAR_MONTH = Pattern.compile("(?:(\\d{4})\\s*[년.\\-/]\\s*)?(\\d{1,2})\\s*월");
    private static final Pattern YEAR = Pattern.compile("(20\\d{2})\\s*[년.\\-/]");
    /** 연도가 안 적힌 날짜에 붙이는 기준 연도(주입된 Clock 의 해) */
    static String defaultYear() {
        return GenYearService.yearText();
    }

    /** 과제 하나의 인물 설정: 회사 이름과, 문서 이름·역할에 나온 부서 */
    public static CompanyRosterService.Cast cast(BlueprintDto bp) {
        List<String[]> docs = new ArrayList<>();
        if (bp != null && bp.docs() != null) for (var d : bp.docs()) docs.add(new String[] {d.path(), d.role() == null ? "" : d.role()});
        if (bp != null && bp.fillers() != null) for (var f : bp.fillers()) docs.add(new String[] {f.path(), ""});
        return bp == null ? CompanyRosterService.cast(company(bp), docs) : CompanyRosterService.cast(company(bp), docs).withDates(DocDateService.schedule(bp));
    }

    /** 과제 하나의 가상 회사 이름: 설계도 code 에서 정해 모든 문서가 같이 쓴다 */
    public static String company(BlueprintDto bp) {
        String key = bp == null ? "" : String.valueOf(bp.code());
        return COMPANIES.get(Math.floorMod(key.hashCode(), COMPANIES.size())) + "상사";
    }

    /** 부서 이름에서 번호 앞머리를 만든다("재무팀" → "재무") */
    static String deptCode(String dept) {
        String d = dept == null ? "" : dept.strip().replaceAll("[\\s\\d]", "").replaceAll("(팀|부서|실|파트|센터|본부|부)$", "");
        return d.isEmpty() || !d.matches("[가-힣A-Za-z]+") ? "문서" : d;
    }

    /** 보안 등급으로 쓸 수 있는 말(문서마다 "내부 업무용/사내 일반/내부용"처럼 달라지지 않게) */
    static final List<String> SECURITY_GRADES = List.of("대외비", "사내한정", "일반");
    static final String SECURITY = "대외비, 사내한정, 일반";

    /** 보안 등급을 정해진 말로 맞춘다. 말이 다르면 가장 가까운 등급, 없으면 경로로 고른다 */
    static String normSecurity(String raw, String seed) {
        String v = raw == null ? "" : raw.strip();
        if (SECURITY_GRADES.contains(v)) return v;
        if (v.contains("대외") || v.contains("기밀") || v.contains("비밀")) return "대외비";
        if (v.contains("한정") || v.contains("내부") || v.contains("제한")) return "사내한정";
        if (v.contains("일반") || v.contains("공개")) return "일반";
        return SECURITY_GRADES.get(Math.floorMod(seed.hashCode(), SECURITY_GRADES.size()));
    }

    /** 사람 이름이 든 값인가("김서연", "김서연 대리", "총무팀 박도현 과장"). 역할 말뿐이거나("지급 담당자") 이름이 없으면 아니다 */
    static boolean isPerson(String v) {
        String[] tokens = v.strip().split("\\s+");
        if (v.isBlank() || tokens.length > 3) return false;
        boolean name = false;
        for (String t : tokens) {
            if (ROLE_WORDS.contains(t) || t.endsWith("담당자")) return false;
            if (NAME.matcher(t).matches() && !NOT_NAME.matcher(t).matches() && t.length() >= 2) name = true;
        }
        return name;
    }

    /** 날짜 앞뒤 글(시각 등)과 날짜 사이에 공백을 둔다("2026-08-04" + "14:00" 이 붙어 나오지 않게) */
    private static String joined(String before, String date, String after) {
        String b = before.stripTrailing(), a = after.stripLeading();
        return (b.isEmpty() ? "" : b + " ") + date + (a.isEmpty() ? "" : " " + a);
    }

    /** 날짜를 yyyy-MM-dd 로 맞춘다. 연도가 없으면 year, 일이 없으면 seed 로 정한 일, 날짜가 아니면 seed 로 만든 날짜. 날짜 앞뒤 글(시각)은 둔다 */
    static String normDate(String raw, String year, String seed) {
        String v = raw == null ? "" : raw.strip();
        int h = Math.floorMod(seed.hashCode(), 10_000);
        Matcher m = DATE.matcher(v);
        if (m.find()) {
            int mon = Integer.parseInt(m.group(2)), day = Integer.parseInt(m.group(3));
            if (mon >= 1 && mon <= 12 && day >= 1 && day <= 31) return joined(v.substring(0, m.start()), String.format("%s-%02d-%02d", m.group(1) == null ? year : m.group(1), mon, day), v.substring(m.end()));
        }
        m = YEAR_MONTH.matcher(v);
        if (m.find()) {
            int mon = Integer.parseInt(m.group(2));
            if (mon >= 1 && mon <= 12) return joined(v.substring(0, m.start()), String.format("%s-%02d-%02d", m.group(1) == null ? year : m.group(1), mon, h % 27 + 1), v.substring(m.end()));
        }
        return String.format("%s-%02d-%02d", year, h % 12 + 1, h / 12 % 27 + 1);
    }

    /**
     * 첫 쪽 머리 정보를 코드가 채우고 바로잡는다(AI 가 빠뜨려도 다시 쓰지 않게): 문서 종류, 회사명(과제 하나가 같은 이름), 문서번호(부서-연도-4자리),
     * 날짜(연도까지), 작성자·보낸 사람(사람 이름), 메일의 받는 사람·참조·제목. 그 밖의 머리 정보는 AI 가 쓴 대로 둔다
     */
    public static List<String> withHead(String kind, String path, List<String> pages, String company) {
        return withHead(kind, path, pages, CompanyRosterService.Cast.of(company));
    }

    public static List<String> withHead(String kind, String path, List<String> pages, CompanyRosterService.Cast cast) {
        String company = cast.company();
        if (kind == null || pages == null || pages.isEmpty()) return pages;
        pages = DocDateFixService.withYear(pages, cast.date(path) != null && cast.date(path).length() >= 4 ? cast.date(path).substring(0, 4) : defaultYear());
        Map<String, String> headMeta = PdfMarkdownService.parse(pages).meta();
        String headDate = headMeta.get("작성일") != null ? headMeta.get("작성일") : headMeta.get("보낸 날짜");
        // 12차: 작성일보다 90일 넘게 뒤인 본문 날짜(연도 넘김 2027-03 등)는 작성일 가까이로 당긴다
        pages = DocDateFixService.pullFarDates(pages, cast.date(path) != null ? cast.date(path) : headDate);
        Map<String, String> meta = new LinkedHashMap<>(PdfMarkdownService.parse(pages).meta());
        String year = defaultYear();
        for (String v : meta.values()) {
            Matcher y = YEAR.matcher(v);
            if (y.find()) { year = y.group(1); break; }
        }
        String bodyLatest = latestBodyDate(pages);
        String docDate;
        meta.put("문서 종류", kind);
        meta.put("회사명", company);
        meta.put("보안 등급", normSecurity(meta.get("보안 등급"), path + "sec"));
        if (kind.equals("메일")) {
            meta.remove("문서번호");
            CompanyRosterService.Person from = CompanyRosterService.pick(cast, meta.get("보낸 사람") != null ? meta.get("보낸 사람") : meta.get("작성자"), path);
            meta.put("보낸 사람", from.dept() + " " + from.label());
            meta.remove("작성자");
            meta.put("받는 사람", personWithDept(CompanyRosterService.other(cast, meta.get("받는 사람"), path + "to", from)));
            meta.put("참조", blank(meta.get("참조")) || "없음".equals(meta.get("참조").strip()) ? "없음" : personWithDept(CompanyRosterService.other(cast, meta.get("참조"), path + "cc", from)));
            String sent = notBeforeBody(cast.date(path) != null ? cast.date(path) : normDate(meta.get("보낸 날짜") != null ? meta.get("보낸 날짜") : meta.get("작성일"), year, path), bodyLatest);
            docDate = DocDateFixService.reconcile(sent, pages);
            meta.put("보낸 날짜", docDate);
            meta.remove("작성일");
            if (blank(meta.get("제목"))) meta.put("제목", BizCheckService.titleOf(path));
        } else {
            String date = DocDateFixService.reconcile(notBeforeBody(cast.date(path) != null ? cast.date(path) : normDate(meta.get("작성일"), year, path), bodyLatest), pages);
            docDate = date;
            meta.put("작성일", date);
            CompanyRosterService.Person by = CompanyRosterService.pick(cast, meta.get("작성자"), path);
            meta.put("작성자", by.label());
            meta.put("작성 부서", by.dept());
            CompanyRosterService.roster(cast).stream().filter(p -> p.role().equals("LEAD") && p.dept().equals(by.dept())).findFirst().ifPresent(l -> meta.put(CompanyRosterService.LEAD_KEY, l.name()));
            meta.put("문서번호", deptCode(meta.get("작성 부서")) + "-" + date.substring(0, 4) + "-" + String.format("%04d", Math.floorMod(path.hashCode(), 9000) + 1000));
            if (meta.containsKey("참석자")) meta.put("참석자", CompanyRosterService.attendees(cast, meta.get("참석자"), by, path));
            if (meta.containsKey("일시")) meta.put("일시", cast.date(path) != null ? date + " " + DocDateService.timeFor(path) : normDate(meta.get("일시"), year, path + "t"));
            if (meta.containsKey("제목") && blank(meta.get("제목"))) meta.put("제목", BizCheckService.titleOf(path));
            if (meta.containsKey("참조") && blank(meta.get("참조"))) meta.put("참조", "없음");
        }
        // 사건 날짜가 작성일을 위로 밀어 기한이 작성일 앞에 남으면 기한을 뒤로 민다
        // 14차: 작성일이 본문 사건에 맞춰 옮겨진 뒤의 최종 작성일 기준으로 벗어난 기한을 한 번 더 당긴다(필러 기한 08-10 대 작성일 12-12)
        return DocDateFixService.shiftDeadlines(DocDateFixService.pullStrayDates(PdfMarkdownService.withMeta(PdfMarkdownService.mergedHeadings(pages), meta, List.of("문서 종류", "회사명", "문서번호")), docDate), docDate);
    }

    /**
     * 문장을 고친 뒤(문장 다듬기, 나열 다시 쓰기) 머리 정보의 작성일(메일은 보낸 날짜)을 본문에 다시 맞춘다. 바뀐 날짜가 없으면 같은 목록을 돌려준다.
     * 회의록 일시가 작성일과 같은 날이면 같이 옮긴다
     */
    static List<String> redate(String kind, List<String> pages) {
        if (kind == null || pages == null || pages.isEmpty()) return pages;
        Map<String, String> meta = new LinkedHashMap<>(PdfMarkdownService.parse(pages).meta());
        String key = kind.equals("메일") ? "보낸 날짜" : "작성일";
        String old = meta.get(key);
        if (old == null) return pages;
        pages = DocDateFixService.pullFarDates(pages, old);
        String fixed = DocDateFixService.reconcile(old, pages);
        if (fixed.equals(old)) return DocDateFixService.shiftDeadlines(pages, old);
        return moveDate(pages, meta, key, fixed);
    }

    /** 머리 정보의 작성일(메일은 보낸 날짜)을 fixed 로 옮기고 본문 날짜(튀는 날짜, 기한)를 새 작성일에 맞춘다. 회의록 일시가 옛 작성일과 같은 날이면 같이 옮긴다 */
    private static List<String> moveDate(List<String> pages, Map<String, String> meta, String key, String fixed) {
        String old = meta.get(key);
        meta.put(key, fixed);
        String when = meta.get("일시");
        if (when != null && old != null && when.startsWith(old)) meta.put("일시", fixed + when.substring(old.length()));
        return DocDateFixService.shiftDeadlines(DocDateFixService.pullStrayDates(PdfMarkdownService.withMeta(PdfMarkdownService.mergedHeadings(pages), meta, List.of("문서 종류", "회사명", "문서번호")), fixed), fixed);
    }

    /** 문서의 머리 정보 날짜(작성일, 메일은 보낸 날짜)를 newDate 로 옮긴다. 머리 정보가 없거나 이미 같으면 같은 목록 */
    static List<String> withHeadDate(String kind, List<String> pages, String newDate) {
        if (kind == null || pages == null || pages.isEmpty() || newDate == null) return pages;
        Map<String, String> meta = new LinkedHashMap<>(PdfMarkdownService.parse(pages).meta());
        String key = kind.equals("메일") ? "보낸 날짜" : "작성일";
        if (meta.get(key) == null || meta.get(key).equals(newDate)) return pages;
        return moveDate(pages, meta, key, newDate);
    }

    private static final Pattern MONTH_DAY = Pattern.compile("(?<![\\d-])(1[0-2]|[1-9])월\\s*(3[01]|[12]\\d|[1-9])일");
    private static final Pattern ISO_DATE =Pattern.compile("(?<!\\d)((?:19|20)\\d{2})-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])(?!\\d)");

    /**
     * 본문 줄글·목록에 적힌 가장 늦은 날짜(yyyy-MM-dd). 표 줄(기한 칸의 앞날짜가 든다)과 머리 정보 줄은 보지 않는다. 없으면 null.
     * 문서 작성일이 이 날짜보다 앞서면 "작성일 2026-07-03 보고서가 11월 일을 서술"하는 꼴이 된다
     */
    static String latestBodyDate(List<String> pages) {
        String latest = null;
        boolean first = true;
        for (String page : pages == null ? List.<String>of() : pages) {
            String text = page == null ? "" : page;
            if (first) { // 첫 쪽 맨 앞 머리 정보 블록(첫 빈 줄까지)은 본문이 아니다
                String[] parts = text.split("\\R\\s*\\R", 2);
                text = parts.length < 2 ? "" : parts[1];
                first = false;
            }
            for (String line : text.split("\\R")) {
                if (line.strip().startsWith("|")) continue;
                Matcher m = ISO_DATE.matcher(line);
                while (m.find()) if (latest == null || m.group().compareTo(latest) > 0) latest = m.group();
                // "9월 30일" 꼴 날짜도 본다(연도는 기본 연도). 5차 facility: 작성일 09-28 보고서가 "9월 30일 반영"을 서술
                Matcher md = MONTH_DAY.matcher(line);
                while (md.find()) {
                    String iso = defaultYear() + "-" + String.format("%02d", Integer.parseInt(md.group(1))) + "-" + String.format("%02d", Integer.parseInt(md.group(2)));
                    if (latest == null || iso.compareTo(latest) > 0) latest = iso;
                }
                // 연도 없는 "09-28" 꼴(7차 299: 보낸 날짜 08-10 메일이 09-28~09-30 처리 경과를 서술)
                Matcher bare = BARE_DATE.matcher(line);
                while (bare.find()) {
                    String iso = defaultYear() + "-" + bare.group(1) + "-" + bare.group(2);
                    if (latest == null || iso.compareTo(latest) > 0) latest = iso;
                }
                // 일 없이 "9월 청구값"처럼 대상월만 적힌 줄: 문서는 그 달이 끝난 뒤에 쓴다(예정, 기한 같은 앞일 말이 든 줄은 보지 않는다)
                if (!FUTURE_WORD.matcher(line).find()) {
                    Matcher mo = MONTH_ONLY.matcher(line);
                    while (mo.find()) {
                        int mon = Integer.parseInt(mo.group(1));
                        String iso = defaultYear() + "-" + String.format("%02d", mon) + "-" + String.format("%02d", java.time.YearMonth.of(GenYearService.year(), mon).lengthOfMonth());
                        if (latest == null || iso.compareTo(latest) > 0) latest = iso;
                    }
                }
            }
        }
        return latest;
    }

    private static final Pattern BARE_DATE = Pattern.compile("(?<![\\d-])(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])(?![\\d-])");
    private static final Pattern MONTH_ONLY = Pattern.compile("(?<![\\d-])(1[0-2]|[1-9])월(?!\\s*\\d)");
    private static final Pattern FUTURE_WORD = Pattern.compile("예정|계획|기한|다음|차기|향후|편성|착수|추진"); // 마감, 목표, 배정, 제출, 신청, 까지, 부터는 지난 사실 문장에도 흔해 뺐다(8차 306, 310)

    /** 코드가 정한 날짜가 본문 사건 날짜보다 앞서면 본문의 가장 늦은 날짜로 올린다 */
    private static String notBeforeBody(String scheduled, String bodyLatest) {
        return scheduled != null && bodyLatest != null && scheduled.compareTo(bodyLatest) < 0 ? bodyLatest : scheduled;
    }

    private static String personWithDept(CompanyRosterService.Person p) {
        return p.dept() + " " + p.label();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    static int hits(Kind kind, List<String> pages) {
        List<String> headings = new ArrayList<>();
        for (String p : pages) headings.addAll(PdfMarkdownService.headings(p));
        int hit = 0;
        for (String want : kind.headings()) {
            boolean found = false;
            for (String part : want.split("·")) {
                for (String h : headings) if (h.replaceAll("^[\\d.\\s]+", "").contains(part.strip())) { found = true; break; }
            }
            if (found) hit++;
        }
        return hit;
    }

    static String problem(Kind kind, List<String> pages) {
        if (!PdfMarkdownService.isMarkdown(pages)) return "머리 정보 블록과 소제목이 없습니다";
        var parsed = PdfMarkdownService.parse(pages);
        List<String> missingMeta = new ArrayList<>();
        for (String key : kind.required()) if (!parsed.meta().containsKey(key)) missingMeta.add(key);
        if (!missingMeta.isEmpty()) return "첫 쪽 맨 앞 머리 정보에 " + missingMeta + " 줄이 없습니다";
        List<String> headings = new ArrayList<>();
        for (String p : pages) headings.addAll(PdfMarkdownService.headings(p));
        int hit = 0;
        List<String> missing = new ArrayList<>();
        for (String want : kind.headings()) {
            boolean found = false;
            for (String part : want.split("·")) {
                for (String h : headings) if (h.replaceAll("^[\\d.\\s]+", "").contains(part.strip())) { found = true; break; }
            }
            if (found) hit++;
            else missing.add(want);
        }
        return hit >= Math.min(kind.min(), kind.headings().size()) ? null
                : "소제목이 모자랍니다(" + kind.headings() + " 중 " + kind.min() + "개 이상, 없는 것: " + missing + ")";
    }

    public static final String VOICE_CHECK = "문서 종류와 말투가 맞음";
    /** 말투를 보려면 본문 문장이 이만큼은 있어야 한다 */
    static final int VOICE_MIN_SENTENCES = 5;
    /** 종류에 안 맞는 끝맺음이 이 비율(%) 이상이면 경고 */
    static final int VOICE_BAD_PERCENT = 60;
    private static final Pattern FORMAL_END = Pattern.compile("니다[.]?$");
    private static final Pattern PLAIN_END = Pattern.compile("[가-힣]다[.]?$");

    /** 평서체 "~다"(~니다 아님)로 끝나는 문장인가 */
    static boolean plainEnding(String sentence) {
        String t = sentence.strip().replaceAll("[\\s)\"'”’]+$", "");
        return PLAIN_END.matcher(t).find() && !FORMAL_END.matcher(t).find();
    }

    /** 본문 문장(머리 정보·소제목·표 줄 뺀 것) */
    private static List<String> bodySentences(List<String> pages) {
        List<String> out = new ArrayList<>();
        for (String page : pages) {
            for (String line : TaskWritingService.withoutHeaderLines(PdfMarkdownService.plain(page)).split("\\R")) {
                String t = line.strip().replaceFirst("^[-*]\\s+", "");
                if (t.isEmpty() || t.startsWith("#") || t.startsWith("|") || t.length() < 6) continue;
                for (String s : TaskWritingService.sentences(t)) if (s.strip().length() >= 6) out.add(s.strip());
            }
        }
        return out;
    }

    /** 종류와 말투가 크게 어긋나면 문제 문장, 아니면 null. 회의록·공문·메일만 본다(보고서·정산서는 서술과 표를 섞어 쓰므로 보지 않는다) */
    static String voiceProblem(String kind, List<String> pages) {
        if (kind == null || pages == null) return null;
        boolean plainIsBad = kind.equals("회의록") || kind.equals("공문") || kind.equals("메일");
        if (!plainIsBad) return null;
        List<String> body = bodySentences(pages);
        if (body.size() < VOICE_MIN_SENTENCES) return null;
        long plain = body.stream().filter(DocKindService::plainEnding).count();
        if (plain * 100 < (long) body.size() * VOICE_BAD_PERCENT) return null;
        String want = kind.equals("회의록") ? "개조식(명사·\"~함\"으로 끝)" : kind.equals("공문") ? "격식체(\"~합니다/~안내합니다\")" : "존댓말(\"~드립니다/~입니다\")";
        String sample = body.stream().filter(DocKindService::plainEnding).limit(2).collect(java.util.stream.Collectors.joining(" / "));
        return "본문 문장 " + body.size() + "개 중 " + plain + "개가 평서체 \"~다\"로 끝납니다(" + kind + "은 " + want + "): " + sample;
    }

    /** 경고만: 문서 종류 말투와 크게 어긋나는 문서 */
    public static GenCheckResultDto voiceCheck(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        Map<String, String> assigned = assign(bp.docs());
        List<String> bad = new ArrayList<>();
        for (var d : docs == null ? List.<BizDraftDto.DocDraft>of() : docs) {
            String kind = assigned.get(d.path());
            String problem = voiceProblem(kind, d.pages());
            if (problem != null) bad.add(BizCheckService.titleOf(d.path()) + "(" + kind + "): " + problem);
        }
        return bad.isEmpty() ? new GenCheckResultDto(VOICE_CHECK, true, "문서 종류에 맞는 말투입니다.")
                : new GenCheckResultDto(VOICE_CHECK, false, String.join(" / ", bad), GenCheckResultDto.WARN);
    }
}
