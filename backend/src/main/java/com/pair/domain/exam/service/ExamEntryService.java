package com.pair.domain.exam.service;

import com.pair.global.security.InviteTokenService;
import com.pair.domain.exam.exception.LinkExpiredException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import com.pair.domain.exam.exception.ExamParticipantStateException;
import com.pair.domain.exam.exception.ExamSessionStateException;
import com.pair.domain.exam.exception.InviteLinkInvalidException;
import com.pair.global.error.BadRequestException;
import com.pair.global.error.NotFoundException;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.service.AttemptDeadlineService;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.global.config.PairProperties;
import com.pair.domain.company.entity.Company;
import com.pair.domain.company.repository.CompanyRepository;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.entity.ProctorConsent;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ProctorConsentRepository;
import com.pair.domain.exam.dto.ConsentRequest;
import com.pair.domain.exam.dto.EntryInfoResponse;
import com.pair.domain.exam.dto.TaskStatusDto;
import com.pair.domain.task.service.TaskCatalogService;
import com.pair.domain.task.entity.Task;

/**
 * 응시자 입장 흐름: 링크(초대 토큰) → 시험 정보 → 동의·환경 점검 → 대기실 → 시작 → 과제별 제출.
 * 토큰은 해시로 바꿔 찾는다 (DB 에는 해시만 있다).
 * 시작 가능 여부는 서버 시각으로만 판단한다. 응시자 PC 시계가 틀려도 모두 같은 순간에 시작한다.
 */
@Service
@RequiredArgsConstructor
public class ExamEntryService {

    private static final int MAX_ENV_CHECK_CHARS = 20_000;
    /** 서버 추론을 끈 감독 회차(브라우저 이벤트만 기록)의 동의 문구 버전. 프론트 consentText.ts 의 CONSENT_VERSION_BROWSER 와 같다 */
    public static final String BROWSER_CONSENT_VERSION = "b1";
    /** 감독을 끈 회차: 보여 줄 동의 문구가 없다 */
    public static final String NO_PROCTORING_CONSENT_VERSION = "none";

    private final ExamParticipantRepository participants;
    private final ProctorConsentRepository consents;
    private final AttemptSubmitService attempts;
    private final AttemptRegistryService registry;
    private final ParticipantProgressService progress;
    private final ConnectionGraceService grace;
    private final TaskCatalogService catalog;
    private final CompanyRepository companies;
    private final PairProperties props;
    private final ObjectMapper json;
    private final Clock clock;
    private final VisionSessionService vision;
    private final PhoneSetupPhotoService phoneSetupPhotos;

    @Transactional(readOnly = true)
    public EntryInfoResponse info(String token) {
        return view(participants.requireByInviteToken(token), clock.instant());
    }

    @Transactional
    public EntryInfoResponse consent(String token, ConsentRequest req) {
        Instant now = clock.instant();
        ExamParticipant p = participants.requireByInviteToken(token);
        requireNotEnded(p.getSession(), now);
        if (!progress.of(p).started()) vision.requireReadyToEnter(p.getSession());
        if (vision.isActive(p.getSession()) && !VisionSessionService.CONSENT_VERSION.equals(req.consentVersion())) {
            throw new com.pair.global.error.CodedException(org.springframework.http.HttpStatus.BAD_REQUEST, "CONSENT_VERSION_MISMATCH",
                    "서버 추론 감독 회차는 동의 문구 v3 에 동의해야 합니다.");
        }
        String env;
        try {
            env = json.writeValueAsString(req.envCheck());
        } catch (JsonProcessingException e) {
            throw new BadRequestException("환경 점검 결과를 읽지 못했습니다.");
        }
        if (env.length() > MAX_ENV_CHECK_CHARS) throw new BadRequestException("환경 점검 결과가 너무 깁니다.");
        // 다시 점검하면 최신 결과로 바꾼다
        consents.save(new ProctorConsent(p.getId(), req.consentVersion(), env, now));
        // 서버 추론 회차: 휴대폰 점검을 통과하지 못한 채 저장하면 마지막 휴대폰 사진을 감독관용 점검 사진으로 남긴다 (입장은 막지 않는다)
        if (vision.isActive(p.getSession())) phoneSetupPhotos.captureIfFailed(p, req.envCheck());
        return view(p, now);
    }

    /**
     * 대기실 입장. 시작 전에는 들어와 기다릴 수 있다.
     * 시험을 시작한 뒤 나갔다가 다시 들어오는 것은 마지막 연결 뒤 5분(유예) 안에만 된다. 넘으면 링크가 만료된다.
     */
    @Transactional(noRollbackFor = LinkExpiredException.class)
    public EntryInfoResponse enter(String token) {
        Instant now = clock.instant();
        ExamParticipant p = lock(token);
        requireNotEnded(p.getSession(), now);
        boolean started = progress.of(p).started();
        if (!started) vision.requireReadyToEnter(p.getSession()); // 이미 시작한 응시자는 추론 서버가 끊겨도 유예 안에 돌아올 수 있어야 한다
        if (started) grace.touch(p, now);
        p.markEntered(now);
        return view(p, now);
    }

    /** 시험 시작. 과제마다 응시를 만든다. 두 번 눌러도 응시는 한 번만 만든다 (행 잠금). 이미 시작했다면 유예 안의 재입장으로 본다 */
    @Transactional(noRollbackFor = LinkExpiredException.class)
    public EntryInfoResponse start(String token) {
        Instant now = clock.instant();
        ExamParticipant p = lock(token);
        ExamSession s = p.getSession();
        ParticipantProgressService.Progress pr = progress.of(p);
        if (!pr.started()) vision.requireReadyToEnter(s); // 서버 추론 회차는 추론 서버가 준비돼야 시작한다 (이미 시작한 응시자의 재입장은 막지 않는다)
        switch (s.phase(now)) {
            case UPCOMING -> throw new ExamSessionStateException("아직 시작 시각이 아닙니다.");
            case ENDED -> throw new ExamSessionStateException("이미 끝난 시험입니다.");
            case CANCELED -> throw new ExamSessionStateException("취소된 시험입니다.");
            case LIVE -> { }
        }
        if (pr.finished()) throw new ExamParticipantStateException("이미 제출했습니다.");
        if (s.isProctoring() && !consents.existsById(p.getId())) {
            throw new ExamParticipantStateException("감독 동의와 환경 점검을 먼저 마쳐 주세요.");
        }
        if (pr.started()) grace.touch(p, now); // 다시 들어온 경우: 유예 안이면 이어 가고, 넘으면 만료
        else p.markSeen(now);
        p.markEntered(now);
        // 과제마다 응시 행(DB)을 만들고 그 ID 로 작업 파일을 만든다. 이미 있는 과제는 건너뛴다 (대상자 행 잠금으로 한 번만)
        var have = pr.records().stream().map(Attempt::getTaskId).collect(java.util.stream.Collectors.toSet());
        for (Long taskId : s.getTaskIds()) {
            if (have.contains(taskId)) continue;
            Task t = catalog.require(taskId);
            Attempt r = registry.save(Attempt.live(p.getId(), taskId, props.assistant().model(), now));
            attempts.prepare(r, catalog.definitionCode(t));
        }
        return view(p, now);
    }

    /**
     * 시험 화면이 10초마다 보내는 연결 신호. 유예(5분)를 넘겨 돌아오면 링크를 만료시키고 expired=true 로 알린다.
     * 시작 전·제출 후·끝난 시험의 신호는 무시한다.
     */
    @Transactional
    public Heartbeat heartbeat(String token) {
        Instant now = clock.instant();
        ExamParticipant p = lock(token);
        ParticipantProgressService.Progress pr = progress.of(p);
        ExamSession.Phase phase = p.getSession().phase(now);
        if (phase != ExamSession.Phase.LIVE || !pr.started() || pr.finished()) return new Heartbeat(ConnectionGraceService.isExpired(p, pr.started(), pr.finished(), now, grace.serverStartedAt()));
        try {
            grace.touch(p, now);
            return new Heartbeat(false);
        } catch (LinkExpiredException e) {
            return new Heartbeat(true); // 만료 기록은 touch 가 남겼고, 예외는 여기서 잡으므로 되돌리지 않는다
        }
    }

    /** expired: 유예를 넘겨 링크가 만료됨 (화면은 안내를 띄운다) */
    public record Heartbeat(boolean expired) {}

    /**
     * 과제 하나 직접 제출. 제출한 과제부터 채점을 시작한다(팀원 1 채점 큐).
     * 모든 과제를 제출하면 대상자도 제출 완료로 본다. 종료 시각이 지나면 스케줄러가 남은 과제를 대신 제출하므로 막는다.
     */
    @Transactional
    public EntryInfoResponse submitTask(String token, String taskId) {
        Instant now = clock.instant();
        ExamParticipant p = lock(token);
        ParticipantProgressService.Progress pr = progress.of(p);
        requireSubmittable(p, pr, now);
        String attemptId = pr.attempts().get(taskId);
        if (attemptId == null) throw new NotFoundException("EXAM_TASK_NOT_FOUND", "이 시험의 과제가 아닙니다.");
        if (!pr.finished()) {
            attempts.submitOne(attemptId);
            registry.markSubmitted(attemptId, now);
        }
        return view(p, now);
    }

    /** 남은 과제를 모두 직접 제출 (시험 끝내기) */
    @Transactional
    public EntryInfoResponse submit(String token) {
        Instant now = clock.instant();
        ExamParticipant p = lock(token);
        ParticipantProgressService.Progress pr = progress.of(p);
        requireSubmittable(p, pr, now);
        if (pr.finished()) return view(p, now);
        submitAll(attempts, registry, pr, now);
        return view(p, now);
    }

    /** 남은 과제를 모두 제출한다 (파일, DB). 직접 제출과 종료 시각 자동 제출이 같이 쓴다 */
    static void submitAll(AttemptSubmitService attempts, AttemptRegistryService registry, ParticipantProgressService.Progress pr, Instant now) {
        var open = pr.records().stream().filter(r -> !r.isSubmitted()).map(r -> String.valueOf(r.getId())).toList();
        // 실패한 응시는 제출됨으로 표시하지 않는다(다음 자동 제출 시도가 다시 받는다)
        attempts.submitAll(open).forEach(id -> registry.markSubmitted(id, now));
    }

    private static void requireSubmittable(ExamParticipant p, ParticipantProgressService.Progress pr, Instant now) {
        if (!pr.started()) throw new ExamParticipantStateException("시작하지 않은 시험입니다.");
        if (!pr.finished() && p.getSession().phase(now) == ExamSession.Phase.ENDED) {
            throw new ExamParticipantStateException("종료 시각이 지나 자동 제출을 기다리는 중입니다.");
        }
    }

    private ExamParticipant lock(String token) {
        if (!InviteTokenService.looksValid(token)) throw new InviteLinkInvalidException();
        return participants.lockByInviteTokenHash(InviteTokenService.hash(token)).orElseThrow(InviteLinkInvalidException::new);
    }

    private static void requireNotEnded(ExamSession s, Instant now) {
        if (s.phase(now) == ExamSession.Phase.CANCELED) throw new ExamSessionStateException("취소된 시험입니다.");
        if (s.phase(now) == ExamSession.Phase.ENDED) throw new ExamSessionStateException("이미 끝난 시험입니다.");
    }

    /** 취소됐거나, 종료 시각 + 유예(마지막 저장을 보내는 시간)가 지났다. 이 뒤의 입장 정보에는 이름·이메일·회사명을 싣지 않는다 */
    static boolean isOver(ExamSession s, Instant now) {
        return switch (s.phase(now)) {
            case CANCELED -> true;
            case ENDED -> now.isAfter(s.getEndsAt().plus(AttemptDeadlineService.GRACE));
            case UPCOMING, LIVE -> false;
        };
    }

    private EntryInfoResponse view(ExamParticipant p, Instant now) {
        ExamSession s = p.getSession();
        ParticipantProgressService.Progress pr = progress.of(p);
        List<String> codes = catalog.codesInOrder(s.getTaskIds());
        List<TaskStatusDto> tasks = codes.stream()
                .map(code -> new TaskStatusDto(code, pr.attempts().get(code), pr.submitted().getOrDefault(code, false)))
                .toList();
        boolean serverVision = vision.isRequired(s);
        boolean serverVisionReady = serverVision && vision.isServerReady();
        boolean linkExpired = s.phase(now) == ExamSession.Phase.LIVE && ConnectionGraceService.isExpired(p, pr.started(), pr.finished(), now, grace.serverStartedAt());
        // 끝난(취소된) 시험의 링크는 공용 PC 브라우저 기록에 남아 있을 수 있으므로 개인정보를 내려 주지 않는다
        boolean over = isOver(s, now);
        // 입장권·대기실·시험 화면 머리의 회사 이름 (응시자 한 명당 한 번 조회)
        String companyName = over ? null : companies.findById(s.getCompanyId()).map(Company::getName).orElse(null);
        return new EntryInfoResponse(s.getTitle(), companyName, over ? null : p.getName(), over ? null : p.getEmail(), s.getStartsAt(), s.getEndsAt(), now, s.phase(now), s.isProctoring(),
                consents.existsById(p.getId()), pr.startedAt(), pr.submittedAt(), codes, pr.attempts(), tasks, linkExpired,
                serverVision, serverVisionReady, requiredConsentVersion(s, serverVision));
    }

    /** 이 회차가 요구하는 동의 문구 버전: 서버 추론 v3, 브라우저 이벤트만 b1, 감독 없음 none */
    private static String requiredConsentVersion(ExamSession s, boolean serverVision) {
        if (serverVision) return VisionSessionService.CONSENT_VERSION;
        return s.isProctoring() ? BROWSER_CONSENT_VERSION : NO_PROCTORING_CONSENT_VERSION;
    }
}
