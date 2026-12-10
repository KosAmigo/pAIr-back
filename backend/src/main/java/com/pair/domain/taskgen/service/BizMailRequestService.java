package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.task.dto.DeliverableDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 회신 메일 과제(MAIL_REPLY)의 받은 메일은 무엇을 알려 달라는 요청 문단이 있어야 한다(18차 local-vacc: 받은 메일에 요청이 한 줄도 없어
 * 설명이 답할 항목을 직접 알려 줬다). 요청은 항목 이름만 말하고 값, 판단, 답은 말하지 않는다. 모델을 부르지 않는다
 */
final class BizMailRequestService {

    private BizMailRequestService() {}

    static final String CHECK = "회신 메일 과제의 받은 메일에 요청이 있음";

    /** 다시 쓸 때 주는 말 */
    static final String NOTE = "[받은 메일 요청] 이 메일은 응시자가 회신할 받은 메일이다. 맺음 한 문장 바로 앞에 요청 문단을 하나 쓴다: 회신에서 알려 달라는 항목(월보에 올릴 실적, 필요한 예산 같은 항목 이름)을 "
            + "\"~를 회신해 주시기 바랍니다\"처럼 쓴다. 이 요청 문단은 \"독자에게 하는 요청 금지\" 규칙의 예외다. 요청에는 값, 계산 방법, 판단, 답을 쓰지 않고 항목 이름만 쓴다.";

    private static final Pattern REQUEST = Pattern.compile("회신|회답|알려\\s?주|보내\\s?주|부탁\\s?드립니다|요청\\s?드립니다|요청합니다|바랍니다|주시기|주십시오|주세요|문의\\s?드립니다");

    /** 회신 메일 과제인가 */
    static boolean replyTask(DeliverableDto deliverable) {
        return deliverable != null && "MAIL_REPLY".equals(deliverable.kind());
    }

    /** 받은 메일로 보는 문서: 필요한 문서 중 메일 종류 */
    static List<BlueprintDto.Doc> received(BlueprintDto bp) {
        Map<String, String> kinds = DocKindService.assign(bp.docs());
        return nz(bp.docs()).stream().filter(d -> "메일".equals(kinds.get(d.path())) && nz(bp.neededFiles()).contains(d.path())).toList();
    }

    /** 이 문서를 쓸 때 입력에 붙일 요청 안내. 회신 메일 과제의 받은 메일이 아니면 빈 글 */
    static String noteFor(DeliverableDto deliverable, BlueprintDto bp, String path) {
        return replyTask(deliverable) && received(bp).stream().anyMatch(d -> d.path().equals(path)) ? NOTE : "";
    }

    /** 요청 말이 본문(머리 정보 뒤)에 있는가 */
    static boolean hasRequest(List<String> pages) {
        StringBuilder body = new StringBuilder();
        boolean first = true;
        for (String page : nz(pages)) {
            String text = page == null ? "" : page;
            if (first) {
                String[] parts = text.split("\\R\\s*\\R", 2);
                text = parts.length < 2 ? "" : parts[1];
                first = false;
            }
            body.append(text).append('\n');
        }
        return REQUEST.matcher(BizRecordTableService.stripped(body.toString())).find();
    }

    /** 요청이 없는 받은 메일의 설계도 문서 번호들(회신 메일 과제가 아니면 빈 목록) */
    static List<Integer> missing(DeliverableDto deliverable, BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        List<Integer> out = new ArrayList<>();
        if (!replyTask(deliverable)) return out;
        for (var mail : received(bp)) {
            var d = nz(docs).stream().filter(x -> mail.path().equals(x.path())).findFirst().orElse(null);
            if (d != null && !hasRequest(d.pages())) out.add(nz(bp.docs()).indexOf(mail));
        }
        return out;
    }

    /** 회신 메일 과제의 받은 메일에 요청이 없으면 실패(작성 다시). 다른 과제는 통과 */
    static GenCheckResultDto check(DeliverableDto deliverable, BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        List<Integer> bad = missing(deliverable, bp, docs);
        if (bad.isEmpty()) return new GenCheckResultDto(CHECK, true, "받은 메일에 요청 문단이 있거나 회신 메일 과제가 아닙니다.");
        List<String> names = bad.stream().map(i -> BizCheckService.titleOf(bp.docs().get(i).path())).toList();
        return new GenCheckResultDto(CHECK, false, names + " 에 응시자에게 알려 달라는 요청 문단이 없습니다. " + NOTE);
    }
}
