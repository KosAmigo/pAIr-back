package com.pair.domain.exam.service;

import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.company.repository.CompanyRepository;
import com.pair.domain.exam.dto.VisionServerRequestResponse;
import com.pair.domain.exam.dto.VisionServerRequestStateResponse;
import com.pair.domain.exam.dto.VisionServerRequestStateResponse.State;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.entity.VisionServerRequest;
import com.pair.domain.exam.repository.VisionServerRequestRepository;

/**
 * 추론 서버 켜기 요청. 서버 추론 감독 회차를 만들면 자동으로 쌓이고, 서버가 준비됨이 되면 모두 처리됨이 된다.
 * 회차 취소·감독 해제·시험 종료 시각 경과 때 요청은 사라진다. 서버를 켜고 끄는 일은 VisionServerService 가 그대로 맡는다.
 */
@Service
public class VisionServerRequestService {

    private final VisionServerRequestRepository requests;
    private final CompanyRepository companies;
    private final Clock clock;

    public VisionServerRequestService(VisionServerRequestRepository requests, CompanyRepository companies, Clock clock) {
        this.requests = requests;
        this.companies = companies;
        this.clock = clock;
    }

    /** 회차를 만들거나 고치거나 취소한 뒤 부른다 (회차 저장과 같은 트랜잭션). 요청이 있어야 하는 회차면 만들고, 아니면 지운다 */
    @Transactional
    public void sync(ExamSession s) {
        boolean wanted = s.isServerVision() && s.getCanceledAt() == null;
        if (wanted) {
            if (!requests.existsBySessionId(s.getId())) requests.save(new VisionServerRequest(s.getId(), clock.instant()));
        } else {
            requests.deleteBySessionId(s.getId());
        }
    }

    @Transactional(readOnly = true)
    public List<VisionServerRequestResponse> listForAdmin() {
        List<VisionServerRequestRepository.Row> rows = requests.findActive(clock.instant());
        if (rows.isEmpty()) return List.of();
        Map<Long, String> names = new HashMap<>();
        companies.findAllById(rows.stream().map(VisionServerRequestRepository.Row::getCompanyId).distinct().toList())
                .forEach(c -> names.put(c.getId(), c.getName()));
        return rows.stream().map(r -> new VisionServerRequestResponse(r.getSessionId(), names.get(r.getCompanyId()), r.getTitle(),
                r.getStartsAt(), r.getRequestedAt(), r.getHandledAt() != null)).toList();
    }

    /** 매니저 회차 화면: 요청이 없으면 NONE, 대기 중이면 WAITING, 처리됨이면 READY */
    @Transactional(readOnly = true)
    public VisionServerRequestStateResponse stateOf(Long sessionId) {
        return new VisionServerRequestStateResponse(requests.findBySessionId(sessionId)
                .map(r -> r.isHandled() ? State.READY : State.WAITING).orElse(State.NONE));
    }

    /** 대기 중인 요청이 있는지 (없으면 추론 서버 상태를 굳이 묻지 않는다) */
    @Transactional(readOnly = true)
    public boolean hasPending() {
        return requests.existsByHandledAtIsNull();
    }

    /** 서버가 준비됨이 되었을 때: 대기 중인 요청을 모두 처리됨으로 */
    @Transactional
    public int markAllHandled() {
        return requests.markAllHandled(clock.instant());
    }

    /** 시험 종료 시각이 지난 회차의 요청을 지운다 */
    @Transactional
    public int purgeEnded() {
        return requests.deleteEnded(clock.instant());
    }
}
