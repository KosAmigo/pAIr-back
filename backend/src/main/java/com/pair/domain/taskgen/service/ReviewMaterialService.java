package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.pair.domain.agent.dto.ReviewMaterialDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;

/**
 * 생성 중인 초안에서 검수 에이전트가 읽을 글을 만든다(응시자에게 보이는 것만: 설명, 요구사항, 업무 티켓, 보이는 파일, 문항과 보기, 후속 질문).
 * 숨은 테스트, 정답 표시, 체크리스트는 넣지 않는다. 글 이름은 task/ 로 시작하는 가짜 파일로 둔다
 */
final class ReviewMaterialService {

    static final String DESCRIPTION = "task/description.md";
    static final String REQUIREMENTS = "task/requirements.md";
    static final String TICKET = "task/ticket.md";
    static final String QUESTIONS = "task/questions.md";
    static final String FOLLOW_UP = "task/follow-up.md";

    private ReviewMaterialService() {
    }

    static ReviewMaterialDto of(DevDraftDto d) {
        Map<String, String> files = new LinkedHashMap<>();
        common(files, d.description(), d.requirements());
        if (d.ticket() != null) files.put(TICKET, TicketService.text(d.ticket()));
        nz(d.files()).forEach(f -> files.put(f.path(), f.content() == null ? "" : f.content()));
        if (d.taskFollowUp() != null && !d.taskFollowUp().isBlank()) files.put(FOLLOW_UP, d.taskFollowUp());
        return new ReviewMaterialDto(files);
    }

    /** 관련 적은 자료는 뺀다(classic 입력과 같다) */
    static ReviewMaterialDto of(BizDraftDto draft, BlueprintDto bp) {
        BizDraftDto d = FillerService.withoutFillers(draft, bp);
        Map<String, String> files = new LinkedHashMap<>();
        common(files, d.description(), d.requirements());
        for (var doc : nz(d.documents())) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < nz(doc.pages()).size(); i++) sb.append("--- ").append(i + 1).append("쪽 ---\n").append(doc.pages().get(i)).append('\n');
            files.put(doc.path(), sb.toString());
        }
        nz(d.csvFiles()).forEach(f -> files.put(f.path(), f.content() == null ? "" : f.content()));
        StringBuilder qs = new StringBuilder();
        int n = 0;
        for (var q : nz(d.questions())) {
            qs.append("[문항 ").append(++n).append("] ").append(q.content()).append('\n');
            int c = 0;
            for (var ch : nz(q.choices())) qs.append("  보기").append(++c).append(' ').append(ch.content()).append('\n');
        }
        if (!qs.isEmpty()) files.put(QUESTIONS, qs.toString());
        if (nz(d.followUps()).size() > 2) files.put(FOLLOW_UP, d.followUps().get(2));
        return new ReviewMaterialDto(files);
    }

    private static void common(Map<String, String> files, List<String> description, List<String> requirements) {
        files.put(DESCRIPTION, String.join("\n", nz(description)));
        files.put(REQUIREMENTS, String.join("\n", nz(requirements)));
    }
}
