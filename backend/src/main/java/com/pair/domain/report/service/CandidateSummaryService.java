package com.pair.domain.report.service;

import java.util.ArrayList;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.exception.AttemptNotFoundException;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.report.dto.CandidateSummaryResponse;
import com.pair.global.error.ConflictException;
import com.pair.global.error.ForbiddenException;

/**
 * 실전 응시자 본인에게 주는 요약(역량별 강점 한 줄). 기업이 회차에서 켠 경우에만 준다. 리포트 본문, 점수, 순위, 감점은 주지 않는다.
 * 호출한 사람이 이 응시의 응시자인지는 AttemptOwnerInterceptor(초대 토큰)가 이미 확인한다.
 */
@Service
@RequiredArgsConstructor
public class CandidateSummaryService {

    private final AttemptRepository attempts;
    private final ExamParticipantRepository participants;
    private final AttemptStateRepository store;

    @Transactional(readOnly = true)
    public CandidateSummaryResponse summary(long attemptId) {
        Attempt a = attempts.findById(attemptId).orElseThrow(() -> new AttemptNotFoundException("없는 응시입니다: " + attemptId));
        ExamParticipant p = a.getMode() == Attempt.Mode.LIVE && a.getParticipantId() != null
                ? participants.findById(a.getParticipantId()).orElse(null) : null;
        if (p == null) throw new ForbiddenException("실전 응시자만 볼 수 있습니다.");
        if (!p.getSession().isCandidateSummaryVisible()) throw new ForbiddenException("이 시험은 응시자에게 결과 요약을 보여 주지 않습니다.");
        if (a.getStatus() != AttemptStateDto.Status.DONE) throw new ConflictException("채점이 끝나면 볼 수 있습니다.");
        return summaryOf(store.readReport(String.valueOf(attemptId)));
    }

    /** 리포트의 evaluationText.byCompetency 를 역량 순서대로. 문장이 없으면(모델 실패, 옛 응시) 빈 목록 */
    static CandidateSummaryResponse summaryOf(JsonNode report) {
        List<CandidateSummaryResponse.Entry> out = new ArrayList<>();
        if (report != null) {
            JsonNode lines = report.path("evaluationText").path("byCompetency");
            for (JsonNode it : report.path("items")) {
                JsonNode line = lines.path(it.path("key").asText());
                if (line.isTextual() && !line.asText().isBlank()) out.add(new CandidateSummaryResponse.Entry(it.path("key").asText(), line.asText()));
            }
        }
        return new CandidateSummaryResponse(out);
    }
}
