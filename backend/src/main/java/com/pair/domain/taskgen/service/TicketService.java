package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.blank;
import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.task.dto.TicketDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.DevWritingDto.TicketDraft;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 출력 비교형 DEV 과제의 업무 티켓: 응시자는 시험 지문이 아니라 티켓(제목, 요청자, 수용 기준, 함께 볼 자료)을 받는다.
 * 모델은 제목·우선순위·요청자·수용 기준·자료 링크만 쓰고, 번호·상태·담당·기한은 코드가 정하고 배경은 설명(description)을 그대로 쓴다. 모델을 부르지 않는다
 */
final class TicketService {

    static final String STATUS = "진행 중";
    static final String ASSIGNEE = "나";
    static final String DUE = "오늘";
    static final Set<String> PRIORITIES = Set.of("낮음", "보통", "높음");
    /** 티켓 검사 이름(실패하면 작성 단계만 다시) */
    static final String TICKET_CHECK = "업무 티켓 모양과 수용 기준";

    private static final Pattern REQUESTER = Pattern.compile("[가-힣]{2,4}\\([가-힣A-Za-z0-9 ]{2,15}\\)");
    private static final int MIN_LINKS = 2;

    /** 판단 지점 수용 기준 줄이 "어디에 남기는가"로 쓸 수 있는 말(과제마다 하나를 코드가 정해 같은 문장 틀이 되풀이되지 않게) */
    static final List<String> JUDGMENT_TAILS = List.of("PR 설명", "리뷰 코멘트", "작업 메모", "머지 요청 본문", "커밋 메시지 본문");

    private TicketService() {}

    /** 이 과제의 판단 지점 줄이 쓸 말: 과제 code 로 정한다 */
    static String tailFor(String code) {
        return JUDGMENT_TAILS.get(Math.floorMod(String.valueOf(code).hashCode() / 7, JUDGMENT_TAILS.size()));
    }

    /** 티켓 번호: 과제 code 로 정한다(같은 과제면 늘 같은 번호, PAIR-100~999) */
    static String keyOf(String code) {
        return "PAIR-" + (100 + Math.floorMod(String.valueOf(code).hashCode(), 900));
    }

    /** 수용 기준 줄 수: "추가:" 기능마다 한 줄 + 판단 지점이 있으면 한 줄(판단 지점이 여럿이어도 한 줄로 묶는다) */
    static int expectedAcceptance(BlueprintDto bp) {
        long added = nz(bp.api()).stream().filter(a -> a != null && a.strip().startsWith("추가")).count();
        return (int) added + (nz(bp.judgments()).isEmpty() ? 0 : 1);
    }

    /** 모델이 쓴 티켓 초안 + 코드가 정하는 칸 + 배경(description)으로 만든 티켓. 초안이 없으면 null */
    static TicketDto build(BlueprintDto bp, String fallbackTitle, DevWritingDto w) {
        TicketDraft t = w.ticket();
        if (t == null) return null;
        String priority = t.priority() == null ? "" : t.priority().strip();
        List<String> links = nz(t.links()).stream().filter(l -> l != null && !l.isBlank()).map(String::strip).distinct().sorted().toList(); // 이름순: 순서로 근거가 드러나지 않게
        return new TicketDto(keyOf(bp.code()), blank(t.title()) ? fallbackTitle : t.title().strip(), STATUS, PRIORITIES.contains(priority) ? priority : "보통",
                t.requester() == null ? "" : t.requester().strip(), ASSIGNEE, DUE, nz(w.description()), clean(t.acceptance()), links);
    }

    /** 작성 결과의 티켓 초안에서 설계도 자료 경로에 없는 링크를 버린다 */
    static TicketDraft sanitized(DevOutputBlueprintDto plan, TicketDraft t) {
        if (t == null) return null;
        List<String> paths = ArtifactService.pathsOf(plan);
        return new TicketDraft(t.title(), t.priority(), t.requester(), clean(t.acceptance()), nz(t.links()).stream().filter(paths::contains).distinct().toList());
    }

    private static List<String> clean(List<String> l) {
        return nz(l).stream().filter(s -> s != null && !s.isBlank()).map(String::strip).toList();
    }

    /** 티켓 글(검사와 노출 품질 게이트 입력용): 제목, 배경, 수용 기준 */
    static String text(TicketDto t) {
        if (t == null) return "";
        return t.title() + "\n" + String.join("\n", nz(t.background())) + "\n" + String.join("\n", nz(t.acceptance()));
    }

    /** 작성 결과에서 모델이 쓴 티켓 글(제목과 수용 기준; 배경은 설명과 같아 뺀다) */
    static String draftText(TicketDraft t) {
        return t == null ? "" : (t.title() == null ? "" : t.title()) + "\n" + String.join("\n", nz(t.acceptance()));
    }

    /**
     * 티켓 검사: 요청자 모양("이름(팀)"), 수용 기준 줄 수와 길이(추가 기능마다 한 줄 + 판단 지점 한 줄), 판단 지점 줄의 "PR 설명",
     * 결함 클래스 이름이나 화살표 예가 없음, 링크는 설계도 자료 경로이고 근거 자료만 모아 놓지 않음(어느 것이 근거인지 드러남)
     */
    static GenCheckResultDto check(DevOutputBlueprintDto plan, BlueprintDto bp, DevWritingDto w) {
        List<String> bad = new ArrayList<>();
        TicketDraft t = w.ticket();
        if (t == null) return new GenCheckResultDto(TICKET_CHECK, false, "업무 티켓(ticket)이 없습니다").withStages("WRITING");
        if (blank(t.title())) bad.add("제목이 없음");
        if (t.requester() == null || !REQUESTER.matcher(t.requester().strip()).matches()) bad.add("요청자는 \"박민호(운영지원팀)\" 꼴이어야 함: " + t.requester());
        List<String> acceptance = clean(t.acceptance());
        int want = expectedAcceptance(bp);
        if (acceptance.size() < want || acceptance.size() > want + 1) bad.add("수용 기준은 \"추가:\" 기능마다 한 줄과 판단 지점 한 줄, 모두 " + want + "줄이어야 함(지금 " + acceptance.size() + "줄)");
        for (String a : acceptance) {
            if (a.length() < 8 || a.length() > 140) bad.add("수용 기준 한 줄은 8~140자여야 함: " + a);
            if (a.contains("→")) bad.add("수용 기준에 입력→출력 예를 쓰지 않음: " + a);
        }
        if (!nz(bp.judgments()).isEmpty() && acceptance.stream().noneMatch(a -> JUDGMENT_TAILS.stream().anyMatch(a::contains))) {
            bad.add("판단 지점은 \"…처리 방식을 정해 " + tailFor(bp.code()) + "에 남긴다\" 꼴의 한 줄로 적어야 함(" + JUDGMENT_TAILS + " 중 하나가 들어감)");
        }
        for (String cls : DevBlueprintService.flawClasses(bp)) {
            if (acceptance.stream().anyMatch(a -> Pattern.compile("(?<!\\w)" + Pattern.quote(cls) + "(?!\\w)").matcher(a).find())) bad.add("수용 기준에 결함 클래스 " + cls + " 이름이 있음");
        }
        List<String> paths = ArtifactService.pathsOf(plan);
        List<String> links = nz(t.links());
        if (links.size() < MIN_LINKS || !paths.containsAll(links)) bad.add("links 는 업무 자료 경로 " + MIN_LINKS + "개 이상이고 모두 설계도 자료 경로여야 함: " + links);
        else {
            Set<String> evidence = ArtifactService.evidencePaths(bp);
            boolean onlyEvidence = links.stream().allMatch(evidence::contains);
            if (onlyEvidence && paths.size() > evidence.size()) bad.add("links 가 근거 자료만 모았습니다. 헷갈리는 자료나 배경 자료를 섞어 어느 것이 근거인지 드러나지 않게 하세요");
        }
        if (bad.isEmpty()) return new GenCheckResultDto(TICKET_CHECK, true, "업무 티켓: 요청자, 수용 기준 " + acceptance.size() + "줄, 링크 " + links.size() + "개가 틀에 맞습니다.");
        return new GenCheckResultDto(TICKET_CHECK, false, String.join(" / ", bad.subList(0, Math.min(5, bad.size())))).withStages("WRITING");
    }

    /** 작성 입력에 붙는 줄 */
    static String writingLine(BlueprintDto bp, List<DevOutputBlueprintDto.Artifact> artifacts) {
        StringBuilder sb = new StringBuilder("\n업무 티켓(코드가 정함): fill `ticket` = {title, priority, requester, acceptance, links}. ")
                .append("title: a short work-ticket title of what to build (not the task's exam wording). priority: one of 낮음, 보통, 높음. ")
                .append("requester: a person of the business side as \"박민호(운영지원팀)\" (name, then the team in parentheses). ")
                .append("acceptance: a checklist of exactly ").append(expectedAcceptance(bp)).append(" lines: one line per \"추가:\" feature saying what it must do for the user, in business words ")
                .append("(no class names of existing code, no inputs and outputs, no \"→\"); ")
                .append(nz(bp.judgments()).isEmpty() ? "" : "plus one line for the judgment points that says the choice is written down in \"" + tailFor(bp.code())
                        + "\" (your own wording, e.g. \"…는 어떻게 할지 정해 " + tailFor(bp.code()) + "에 한 줄로 남긴다\"; never the stock ending \"…처리 방식을 정하고 PR 설명에 적는다\" unless the place above is PR 설명). ")
                .append("Never name where the flaw is or how to fix it, never hint at a rule the artifacts settle. ")
                .append("links: 2 or more artifact paths from this list, mixing the ones that matter with the ones that do not, so the list does not show which is evidence: ");
        sb.append(String.join(", ", artifacts.stream().map(DevOutputBlueprintDto.Artifact::path).toList())).append(".\n");
        return sb.toString();
    }
}
