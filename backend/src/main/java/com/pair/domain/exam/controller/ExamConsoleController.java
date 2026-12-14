package com.pair.domain.exam.controller;

import com.pair.domain.exam.dto.ClipResponse;
import com.pair.domain.exam.dto.EnvCheckFailureResponse;
import com.pair.domain.exam.dto.EnvCheckResponse;
import com.pair.domain.exam.dto.RestoreAllResponse;
import com.pair.domain.exam.dto.NoticeRequest;
import com.pair.domain.exam.dto.NoticeResponse;
import com.pair.domain.exam.dto.RetentionResponse;
import com.pair.domain.exam.service.ConsoleAccessService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.pair.domain.exam.service.AutoSubmitService;
import com.pair.domain.exam.service.ExamConsoleActionService;
import com.pair.domain.exam.service.ExamSessionService;
import com.pair.domain.exam.service.ParticipantWorkbookService;
import com.pair.domain.exam.service.ProctorService;
import com.pair.domain.exam.service.SessionResultService;
import com.pair.domain.exam.dto.AddParticipantsRequest;
import com.pair.domain.exam.dto.AddParticipantsResponse;
import com.pair.domain.exam.dto.ParticipantResponse;
import com.pair.domain.exam.dto.ProctorEventResponse;
import com.pair.domain.exam.dto.BulkReviewRequest;
import com.pair.domain.exam.dto.ReviewRequest;
import com.pair.domain.exam.dto.SessionDetailResponse;
import com.pair.domain.exam.dto.ExamSessionRequest;
import com.pair.domain.exam.dto.SessionSummaryResponse;
import com.pair.global.error.BadRequestException;
import com.pair.global.security.CurrentUser;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

/**
 * 기업 콘솔 API: 회차 생성·수정·취소, 대상자(CSV), 진행 현황, 결과, 감독 이벤트·사진·판정.
 * 로그인 사용자(CurrentUser)의 회사 회차만 다룬다 (ConsoleAccessService). 관리자는 모든 회사.
 * MANAGER 는 관리·결과까지, PROCTOR 는 보기·감독(이벤트·사진·판정)만.
 */
@Tag(name = "기업 콘솔: 회차", description = "회차 생성, 수정, 취소, 대상자, 감독 이벤트, 결과 조회")
@RestController
@RequestMapping("/api/console/sessions")
@Validated
public class ExamConsoleController {

    /** 사이트가 주는 대상자 양식. 엑셀에서 한글이 깨지지 않게 UTF-8 BOM 을 붙인다 */
    static final String PARTICIPANTS_TEMPLATE = "\uFEFF이름,이메일\r\n홍길동,hong@example.com\r\n";

    private final ExamSessionService sessions;
    private final ExamConsoleActionService actions;
    private final SessionResultService results;
    private final ProctorService proctor;
    private final com.pair.domain.exam.service.EnvCheckService envCheck;
    private final com.pair.domain.exam.service.NoticeService notices;
    private final ConsoleAccessService access;
    private final com.pair.domain.exam.service.SnapshotRetentionService retention;
    private final com.pair.domain.exam.service.SessionAiCostService aiCosts;
    private final com.pair.domain.exam.service.EvidenceClipService clips;
    private final com.pair.domain.exam.service.EnvCheckPhotoService envPhotos;
    private final com.pair.domain.exam.service.VisionServerRequestService visionRequests;

    public ExamConsoleController(ExamSessionService sessions, ExamConsoleActionService actions, SessionResultService results, ProctorService proctor,
            ConsoleAccessService access,
            com.pair.domain.exam.service.EnvCheckService envCheck, com.pair.domain.exam.service.NoticeService notices,
            com.pair.domain.exam.service.SnapshotRetentionService retention, com.pair.domain.exam.service.EvidenceClipService clips,
            com.pair.domain.exam.service.SessionAiCostService aiCosts,
            com.pair.domain.exam.service.EnvCheckPhotoService envPhotos,
            com.pair.domain.exam.service.VisionServerRequestService visionRequests) {
        this.actions = actions;
        this.visionRequests = visionRequests;
        this.envPhotos = envPhotos;
        this.retention = retention;
        this.aiCosts = aiCosts;
        this.clips = clips;
        this.envCheck = envCheck;
        this.notices = notices;
        this.sessions = sessions;
        this.results = results;
        this.proctor = proctor;
        this.access = access;
    }

    /** 내 회사 회차. 관리자는 companyId 를 넣으면 그 회사, 안 넣으면 전체 */
    @Operation(summary = "내 회사 회차 목록 (관리자는 회사 지정 가능)")
    @GetMapping
    public List<SessionSummaryResponse> list(CurrentUser user, @RequestParam(required = false) Long companyId) {
        access.requireConsole(user);
        if (user.isAdmin()) return companyId == null ? sessions.listAll() : sessions.list(companyId);
        return sessions.list(user.companyId());
    }

    @Operation(summary = "회차 생성")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SessionSummaryResponse create(CurrentUser user, @Valid @RequestBody ExamSessionRequest req) {
        access.requireSessionCreation(user);
        return actions.create(user, req.withCompany(access.companyFor(user, req.companyId())));
    }

    @Operation(summary = "회차 상세 조회")
    @GetMapping("/{sessionId}")
    public SessionDetailResponse detail(CurrentUser user, @PathVariable Long sessionId) {
        access.requireSession(user, sessionId);
        return sessions.detail(sessionId);
    }

    /** 읽기 전용: 이 회차의 추론 서버 준비 대기 상태 (NONE / WAITING / READY) */
    @Operation(summary = "추론 서버 준비 대기 상태 조회")
    @GetMapping("/{sessionId}/vision-server-request")
    public com.pair.domain.exam.dto.VisionServerRequestStateResponse visionServerRequest(CurrentUser user, @PathVariable Long sessionId) {
        access.requireSession(user, sessionId);
        return visionRequests.stateOf(sessionId);
    }

    @Operation(summary = "회차 수정 (매니저 이상)")
    @PutMapping("/{sessionId}")
    public SessionSummaryResponse update(CurrentUser user, @PathVariable Long sessionId, @Valid @RequestBody ExamSessionRequest req) {
        access.requireManager(user);
        access.requireSession(user, sessionId);
        return actions.update(user, sessionId, req.withCompany(access.companyFor(user, req.companyId())));
    }

    /** 시작 전 취소. 지우지 않고 canceled_at 을 남기며 대상자에게 안내 메일을 보낸다 */
    @Operation(summary = "시작 전 회차 취소 (대상자에게 안내 메일)")
    @PostMapping("/{sessionId}/cancel")
    public SessionSummaryResponse cancel(CurrentUser user, @PathVariable Long sessionId) {
        manage(user, sessionId);
        return actions.cancel(user, sessionId);
    }

    @Operation(summary = "대상자 추가")
    @PostMapping("/{sessionId}/participants")
    public AddParticipantsResponse addParticipants(CurrentUser user, @PathVariable Long sessionId,
            @Valid @RequestBody AddParticipantsRequest req) {
        manage(user, sessionId);
        return actions.addParticipants(user, sessionId, req.participants());
    }

    /** 대상자 CSV 업로드. dryRun=true 면 저장하지 않고 미리 보기(들어갈 인원, 거절 사유)만 돌려준다 */
    @Operation(summary = "대상자 CSV, 엑셀 업로드 (dryRun 미리보기)")
    @PostMapping(value = "/{sessionId}/participants/csv", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public AddParticipantsResponse importCsv(CurrentUser user, @PathVariable Long sessionId, @RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue = "false") boolean dryRun) {
        manage(user, sessionId);
        if (file == null || file.isEmpty()) throw new BadRequestException("파일이 비어 있습니다.");
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        if (!name.endsWith(".csv") && !name.endsWith(".xlsx")) throw new BadRequestException("CSV(.csv) 또는 엑셀(.xlsx) 파일만 올릴 수 있습니다. 양식을 내려받아 써 주세요.");
        try {
            return actions.importCsv(user, sessionId, file.getBytes(), dryRun);
        } catch (IOException e) {
            throw new BadRequestException("파일을 읽지 못했습니다.");
        }
    }

    /** 대상자 CSV 양식 내려받기 (공개 양식이라 로그인 없이도 받는다) */
    @Operation(summary = "대상자 CSV 양식 내려받기")
    @GetMapping("/participants-template.csv")
    public ResponseEntity<byte[]> participantsTemplate() {
        ContentDisposition cd = ContentDisposition.attachment().filename("participants-template.csv", StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(PARTICIPANTS_TEMPLATE.getBytes(StandardCharsets.UTF_8));
    }

    /** 꾸민 엑셀 양식 (기본 양식). CSV 양식은 그대로 둔다 */
    @Operation(summary = "대상자 엑셀 양식 내려받기")
    @GetMapping("/participants-template.xlsx")
    public ResponseEntity<byte[]> participantsTemplateXlsx() {
        return xlsx("대상자_양식.xlsx", ParticipantWorkbookService.participantsTemplate());
    }

    @Operation(summary = "대상자 삭제")
    @org.springframework.web.bind.annotation.DeleteMapping("/{sessionId}/participants/{participantId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeParticipant(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long participantId) {
        manage(user, sessionId);
        actions.removeParticipant(user, sessionId, participantId);
    }

    @Operation(summary = "대상자 초대 메일 재발송")
    @PostMapping("/{sessionId}/participants/{participantId}/invite")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void resendInvite(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long participantId) {
        manage(user, sessionId);
        actions.resendInvite(user, sessionId, participantId);
    }

    /**
     * 연결 유예를 넘겨 만료된 응시자의 입장 링크를 되살린다 (매니저·감독관·관리자). 시험 시간은 연장하지 않는다.
     * 되살린 사람과 시각은 감독 이벤트(LINK_RESTORED)로 남는다.
     */
    @Operation(summary = "만료된 응시자 입장 링크 복구")
    @PostMapping("/{sessionId}/participants/{participantId}/restore-link")
    public ParticipantResponse restoreLink(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long participantId) {
        access.requireSession(user, sessionId);
        return actions.restoreLink(user, sessionId, participantId);
    }

    /**
     * 진행 중인 회차에서 만료됐고 아직 제출하지 않은 응시자의 링크를 한꺼번에 되살린다 (매니저·감독관·관리자). 한 명 복구와 권한·기록이 같다.
     */
    @Operation(summary = "만료된 응시자 링크 일괄 복구")
    @PostMapping("/{sessionId}/restore-links")
    public RestoreAllResponse restoreLinks(CurrentUser user, @PathVariable Long sessionId) {
        access.requireSession(user, sessionId);
        return actions.restoreLinks(user, sessionId);
    }

    /** 회차 전체 감독 이벤트 (시간순) */
    @Operation(summary = "회차 전체 감독 이벤트 목록")
    @GetMapping("/{sessionId}/events")
    public List<ProctorEventResponse> sessionEvents(CurrentUser user, @PathVariable Long sessionId) {
        access.requireSession(user, sessionId);
        return proctor.eventsOfSession(sessionId);
    }

    @Operation(summary = "응시자별 감독 이벤트 목록")
    @GetMapping("/{sessionId}/participants/{participantId}/events")
    public List<ProctorEventResponse> events(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long participantId) {
        access.requireSession(user, sessionId);
        return proctor.eventsOf(sessionId, participantId);
    }

    /** 담당자 판정 (OK 문제 없음 / SUSPECT 부정 의심). 판정자는 로그인한 사람. 자동 탈락은 없다 */
    @Operation(summary = "감독 이벤트 판정 (문제 없음/부정 의심)")
    @PutMapping("/{sessionId}/events/{eventId}/review")
    public ProctorEventResponse review(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long eventId,
            @Valid @RequestBody ReviewRequest req) {
        access.requireSession(user, sessionId);
        return proctor.review(sessionId, eventId, req.review(), req.note(), user.userId());
    }

    /** 묶음 판정: 가까이 이어진 이벤트들에 같은 판정을 한 번에. 브라우저 이벤트는 건너뛰고 바뀐 카메라 이벤트만 돌려준다 */
    @Operation(summary = "감독 이벤트 묶음 판정")
    @PutMapping("/{sessionId}/events/review")
    public List<ProctorEventResponse> reviewAll(CurrentUser user, @PathVariable Long sessionId, @Valid @RequestBody BulkReviewRequest req) {
        access.requireSession(user, sessionId);
        return proctor.reviewAll(sessionId, req.eventIds(), req.review(), req.note(), user.userId());
    }

    @Operation(summary = "감독 이벤트 스냅샷 이미지")
    @GetMapping(value = "/{sessionId}/events/{eventId}/snapshot", produces = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> snapshot(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long eventId) {
        access.requireSession(user, sessionId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(proctor.snapshot(sessionId, eventId));
    }

    /** 이벤트의 증거 구간 (앞 8초·뒤 4초 사진 목록, 시간순). 완료된 회차에서도 볼 수 있다 */
    @Operation(summary = "이벤트 증거 구간 사진 목록")
    @GetMapping("/{sessionId}/events/{eventId}/clip")
    public ClipResponse clip(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long eventId) {
        access.requireSession(user, sessionId);
        clips.promoteIfDue(sessionId, eventId); // 서버 추론 회차: 승격 시각이 지났으면 지금 승격한다
        return clips.clipOf(sessionId, eventId);
    }

    @Operation(summary = "증거 구간 사진 이미지")
    @GetMapping(value = "/{sessionId}/events/{eventId}/clip/{frameId}/image", produces = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> clipImage(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long eventId,
            @PathVariable Long frameId) {
        access.requireSession(user, sessionId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(clips.frameImage(sessionId, eventId, frameId));
    }

    /** 회차의 이벤트별 증거 사진 수 ({이벤트 번호: 장수}). 타임라인에서 증거 구간이 있는 이벤트를 표시한다 */
    @Operation(summary = "이벤트별 증거 사진 수")
    @GetMapping("/{sessionId}/clips")
    public java.util.Map<Long, Long> clipCounts(CurrentUser user, @PathVariable Long sessionId) {
        access.requireSession(user, sessionId);
        return clips.countsOfSession(sessionId);
    }

    /** 감독 사진 보관 현황 (삭제 예정 시각, 연장 가능 여부, 연장 이력). 감독관도 볼 수 있다 */
    @Operation(summary = "감독 사진 보관 현황 조회")
    @GetMapping("/{sessionId}/retention")
    public RetentionResponse retention(CurrentUser user, @PathVariable Long sessionId) {
        access.requireSession(user, sessionId);
        return retention.view(sessionId);
    }

    /** 감독 사진 보관 연장: 서버 추론 회차는 삭제 예정 1일 전부터 3일씩, 아니면 2일 전부터 7일씩 최대 2번. 감독관·매니저 모두 가능, 누가 했는지 이력에 남는다 */
    @Operation(summary = "감독 사진 보관 기간 연장")
    @PostMapping("/{sessionId}/retention/extend")
    public RetentionResponse extendRetention(CurrentUser user, @PathVariable Long sessionId) {
        access.requireSession(user, sessionId);
        return actions.extendRetention(user, sessionId);
    }

    /** 종료된 회차에서 채점으로 넘어가지 못한 응시를 다시 넘긴다 (자동 제출이 포기한 건 복구) */
    @Operation(summary = "채점 못 넘어간 응시 재전달 (매니저 이상)")
    @PostMapping("/{sessionId}/rescue")
    public AutoSubmitService.RescueResult rescue(CurrentUser user, @PathVariable Long sessionId) {
        manage(user, sessionId);
        return actions.rescue(user, sessionId);
    }

    /** 대상자의 환경 점검 사진 목록 (귀 왼쪽·오른쪽, 손목). 감독관도 볼 수 있다 */
    @Operation(summary = "응시자 환경 점검 사진 목록")
    @GetMapping("/{sessionId}/participants/{participantId}/env-check/photos")
    public List<com.pair.domain.exam.dto.EnvCheckPhotoResponse> envCheckPhotos(CurrentUser user, @PathVariable Long sessionId,
            @PathVariable Long participantId) {
        access.requireSession(user, sessionId);
        return envPhotos.photosOf(sessionId, participantId);
    }

    @Operation(summary = "환경 점검 사진 이미지")
    @GetMapping(value = "/{sessionId}/env-check/photos/{photoId}/image", produces = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> envCheckPhotoImage(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long photoId) {
        access.requireSession(user, sessionId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(envPhotos.image(sessionId, photoId));
    }

    /** 대상자의 환경 점검 결과 (진행 중이면 실시간, 아니면 저장된 결과). 아직 없으면 204. 감독관도 볼 수 있다 */
    @Operation(summary = "응시자 환경 점검 결과 (없으면 204)")
    @GetMapping("/{sessionId}/participants/{participantId}/env-check")
    public ResponseEntity<EnvCheckResponse> envCheck(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long participantId) {
        access.requireSession(user, sessionId);
        EnvCheckResponse view = envCheck.view(sessionId, participantId);
        return view == null ? ResponseEntity.noContent().build() : ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }

    /** 환경 점검에 실패한 항목이 있는데도 입장한 응시자 모음 ("점검 미통과 입장자" 탭). 감독관도 볼 수 있다 */
    @Operation(summary = "환경 점검 미통과 입장자 목록")
    @GetMapping("/{sessionId}/env-check-failures")
    public List<EnvCheckFailureResponse> envCheckFailures(CurrentUser user, @PathVariable Long sessionId) {
        access.requireSession(user, sessionId);
        return envCheck.failuresOf(sessionId);
    }

    /** 응시자에게 안내 메시지 보내기 (시험 전·중). 감독관도 보낼 수 있다 */
    @Operation(summary = "응시자에게 안내 메시지 전송")
    @PostMapping("/{sessionId}/participants/{participantId}/notices")
    @ResponseStatus(HttpStatus.CREATED)
    public NoticeResponse sendNotice(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long participantId,
            @Valid @RequestBody NoticeRequest req) {
        access.requireSession(user, sessionId);
        return notices.send(sessionId, participantId, req.message(), user.userId());
    }

    /** 보낸 안내 메시지와 읽음 여부 */
    @Operation(summary = "보낸 안내 메시지와 읽음 여부")
    @GetMapping("/{sessionId}/participants/{participantId}/notices")
    public List<NoticeResponse> noticesOf(CurrentUser user, @PathVariable Long sessionId, @PathVariable Long participantId) {
        access.requireSession(user, sessionId);
        return notices.listOf(sessionId, participantId);
    }

    /** 회차 AI 비용(채팅·채점 토큰과 추정 금액). 관리자만 본다 (기업은 무료로 쓰므로 원가를 보여 주지 않는다) */
    @Operation(summary = "회차 AI 비용 조회 (관리자 전용)")
    @GetMapping("/{sessionId}/ai-cost")
    public com.pair.domain.exam.dto.SessionAiCostResponse aiCost(CurrentUser user, @PathVariable Long sessionId) {
        if (!user.isAdmin()) throw new com.pair.global.error.ForbiddenException("관리자만 볼 수 있습니다.");
        access.requireSession(user, sessionId);
        return aiCosts.cost(sessionId);
    }

    @Operation(summary = "회차 결과 조회 (매니저 이상)")
    @GetMapping("/{sessionId}/results")
    public SessionResultService.Result results(CurrentUser user, @PathVariable Long sessionId) {
        manage(user, sessionId);
        return results.result(sessionId);
    }

    @Operation(summary = "회차 결과 CSV 다운로드")
    @GetMapping("/{sessionId}/results.csv")
    public ResponseEntity<byte[]> csv(CurrentUser user, @PathVariable Long sessionId) {
        manage(user, sessionId);
        ContentDisposition cd = ContentDisposition.attachment()
                .filename("session-" + sessionId + "-results.csv", StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(results.csv(sessionId).getBytes(StandardCharsets.UTF_8));
    }

    @Operation(summary = "회차 결과 엑셀 다운로드")
    @GetMapping("/{sessionId}/results.xlsx")
    public ResponseEntity<byte[]> resultsXlsx(CurrentUser user, @PathVariable Long sessionId) {
        manage(user, sessionId);
        return xlsx("session-" + sessionId + "-results.xlsx", results.xlsx(sessionId));
    }

    private static ResponseEntity<byte[]> xlsx(String filename, byte[] body) {
        ContentDisposition cd = ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(body);
    }

    private void manage(CurrentUser user, Long sessionId) {
        access.requireManager(user);
        access.requireSession(user, sessionId);
    }
}
