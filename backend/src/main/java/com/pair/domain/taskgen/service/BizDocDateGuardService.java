package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 필요한 문서의 날짜 일관성(기준 Q2, 18차 검토 2번). 작성일 뒤의 일을 한 일로 쓰거나, 기한이 작성일보다 앞서거나, 작성일이 시나리오 기간에서 벗어나면
 * 사람이 고칠 수 없으니(관리 화면에 수정 기능이 없다) 생성기가 막는다.
 * 먼저 코드가 고친다(aligned): 과거형 문장의 가장 늦은 날짜까지 작성일을 올리고, 기한은 작성일 뒤로 민다. 그래도 남는 것은 실패로 올려 필요한 문서를 다시 쓰게 한다(check).
 * 모델을 부르지 않는다
 */
final class BizDocDateGuardService {

    private BizDocDateGuardService() {}

    static final String CHECK = "필요한 문서 날짜가 작성일과 맞음";
    /** 작성일이 시나리오 기간 끝에서 이만큼(일) 넘게 뒤이면 시나리오와 어긋난 것 */
    static final int WINDOW_SLACK_DAYS = 31;

    private static final Pattern ISO = Pattern.compile("(?<!\\d)((?:19|20)\\d{2}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\\d|3[01]))(?!\\d)");

    /** 문서 머리 정보의 작성일(메일은 보낸 날짜). 없거나 날짜 꼴이 아니면 null */
    static String headDate(List<String> pages) {
        var meta = PdfMarkdownService.parse(nz(pages)).meta();
        String raw = meta.get("작성일") != null ? meta.get("작성일") : meta.get("보낸 날짜");
        Matcher m = raw == null ? null : ISO.matcher(raw);
        return m != null && m.find() ? m.group(1) : null;
    }

    /** 필요한 문서의 날짜를 코드가 고친 문서들. 바뀐 문서가 없으면 같은 목록 */
    static List<BizDraftDto.DocDraft> aligned(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        Map<String, String> kinds = DocKindService.assign(bp.docs());
        List<BizDraftDto.DocDraft> out = new ArrayList<>();
        for (var d : nz(docs)) {
            if (!nz(bp.neededFiles()).contains(d.path()) || kinds.get(d.path()) == null) {
                out.add(d);
                continue;
            }
            out.add(new BizDraftDto.DocDraft(d.path(), alignedPages(kinds.get(d.path()), d.pages())));
        }
        return out.equals(docs) ? docs : out;
    }

    /** 문서 하나: 과거형 문장의 가장 늦은 날짜가 작성일보다 뒤면 작성일을 그 날로 올리고, 기한을 작성일 뒤로 민다 */
    static List<String> alignedPages(String kind, List<String> pages) {
        String head = headDate(pages);
        if (head == null) return pages;
        List<String> out = DocKindService.redate(kind, pages);
        String narrated = DocDateFixService.latestNarrated(out);
        String now = headDate(out);
        if (narrated != null && now != null && narrated.compareTo(now) > 0) out = DocKindService.withHeadDate(kind, out, narrated);
        return out;
    }

    /** 문서 하나의 날짜 문제들(없으면 빈 목록). 문제마다 걸린 줄 원문을 덧붙인다(어느 줄을 고칠지 알려 준다) */
    static List<String> problems(List<String> pages, LocalDate[] window) {
        List<String> out = new ArrayList<>();
        String head = headDate(pages);
        if (head == null) return out;
        String narrated = DocDateFixService.latestNarrated(pages);
        if (narrated != null && narrated.compareTo(head) > 0) {
            out.add("작성일 " + head + " 인데 " + narrated + "의 일을 한 일로 서술함" + lineNote(pages, narrated, false));
        }
        String deadline = DocDateFixService.bounds(pages).earliestDeadline();
        if (deadline != null && deadline.compareTo(head) < 0) out.add("작성일 " + head + " 보다 앞선 기한 " + deadline + lineNote(pages, deadline, true));
        if (window != null && ChronoUnit.DAYS.between(window[1], LocalDate.parse(head)) > WINDOW_SLACK_DAYS) {
            out.add("작성일 " + head + " 이 시나리오 기간(" + window[0] + "~" + window[1] + ")에서 벗어남");
        }
        return out;
    }

    private static final int LINE_NOTE_CHARS = 60;

    /** iso 날짜가 든 본문 줄(deadline 이면 기한 줄만) 원문 앞부분: ` [걸린 줄: "…"]`. 못 찾으면 빈 글 */
    static String lineNote(List<String> pages, String iso, boolean deadline) {
        for (String page : nz(pages)) {
            for (String line : (page == null ? "" : page).split("\\R")) {
                String t = line.strip();
                if (t.isEmpty() || t.startsWith("|") && t.matches("\\|[\\s:|-]+\\|?")) continue;
                if (!DocDateFixService.dates(t).contains(iso)) continue;
                if (deadline && !DocDateFixService.isDeadlineText(t) && !t.startsWith("|")) continue;
                String shown = t.length() > LINE_NOTE_CHARS ? t.substring(0, LINE_NOTE_CHARS) + "…" : t;
                return " [걸린 줄: \"" + shown + "\"]";
            }
        }
        return "";
    }

    /** 문서마다의 날짜 문제(필요한 문서만, 문제 있는 문서만). 경로 → 문제 목록 */
    static Map<String, List<String>> problemsByPath(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        LocalDate[] window = DocDateService.window(bp);
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (var d : nz(docs)) {
            if (!nz(bp.neededFiles()).contains(d.path()) || nz(d.pages()).isEmpty()) continue;
            List<String> found = problems(BizRecordTableService.strippedPages(d.pages()), window);
            if (!found.isEmpty()) out.put(d.path(), found);
        }
        return out;
    }

    /** 이유 종류만 남긴 서명(날짜가 달라져도 같은 이유로 본다): 서술한 일, 앞선 기한, 시나리오 기간 */
    private static String reasonKind(String problem) {
        return problem.contains("한 일로 서술함") ? "서술" : problem.contains("앞선 기한") ? "기한" : "기간";
    }

    /** 필요한 문서만 본다. 문제가 있으면 실패(작성 다시): 사람이 고칠 수 없다. 반복 없이 한 번 본다 */
    static GenCheckResultDto check(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        return check(bp, docs, new HashSet<>());
    }

    /**
     * 같은 문서가 같은 이유로 바로 앞 검사에서도 걸렸으면(previous) 실패가 아니라 경고로 내린다: 날짜는 답, 함정, 채점과 무관하고
     * 다시 써도 고쳐지지 않는 것을 되풀이하면 설계도 재시작까지 간다(19차 library). previous 는 이번 검사에 걸린 서명으로 바뀐다
     */
    static GenCheckResultDto check(BlueprintDto bp, List<BizDraftDto.DocDraft> docs, Set<String> previous) {
        List<String> bad = new ArrayList<>(), repeated = new ArrayList<>();
        Set<String> now = new HashSet<>();
        for (var e : problemsByPath(bp, docs).entrySet()) {
            for (String p : e.getValue()) {
                String key = e.getKey() + "|" + reasonKind(p);
                now.add(key);
                String line = BizCheckService.titleOf(e.getKey()) + ": " + p;
                (previous.contains(key) ? repeated : bad).add(line);
            }
        }
        previous.clear();
        previous.addAll(now);
        if (bad.isEmpty() && repeated.isEmpty()) return new GenCheckResultDto(CHECK, true, "필요한 문서의 날짜가 작성일과 맞습니다.");
        if (bad.isEmpty()) return new GenCheckResultDto(CHECK, false, "고쳐 쓴 뒤에도 같은 이유로 남음(답과 무관해 경고로 둠): " + String.join(" / ", repeated), GenCheckResultDto.WARN);
        return new GenCheckResultDto(CHECK, false, "날짜를 작성일에 맞게 고쳐 쓰세요(작성일 뒤의 일은 계획이나 기한으로만 쓰고, 기한은 작성일 뒤 날짜로): " + String.join(" / ", bad));
    }
}
