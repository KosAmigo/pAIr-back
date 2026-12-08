package com.pair.domain.exam.entity;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.pair.domain.exam.exception.ExamSessionStateException;
import com.pair.global.error.BadRequestException;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

/** 실전 시험 회차. 시작·종료 시각은 서버 시각 기준이다. */
@Entity
@Table(name = "exam_sessions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ExamSession {

    /** CANCELED: 시작 전에 취소한 회차. 시각과 상관없이 입장·시작이 막힌다 */
    public enum Phase { UPCOMING, LIVE, ENDED, CANCELED }

    /** 채점 방식. BATCH: Batch API(비용 절반, 최대 10분 늦게), IMMEDIATE: 바로 호출(결과가 빠르고 정가) */
    public enum ScoringMode { BATCH, IMMEDIATE }

    /**
     * 빠른 구성의 중점. competencies 는 채점 rubric 의 역량 key (과제 settings.competencies 와 같은 값).
     * 균형(BALANCE)은 선호하는 역량이 없다
     */
    public enum Focus {
        BALANCE("균형", "전반적인 AI 협업 능력", List.of()),
        VERIFY("검증", "AI 답을 그대로 믿지 않고 확인하는 사람", List.of("control", "delegation")),
        DECOMPOSE("분해", "큰 일을 나눠 차근차근 푸는 사람", List.of("decomposition", "usage")),
        JUDGE("판단", "맡길 일과 직접 할 일을 가려내는 사람", List.of("delegation", "control")),
        DELIVER("완성", "끝까지 돌아가는 결과물을 만드는 사람", List.of("delivery", "usage"));

        private final String label;
        private final String description;
        private final List<String> competencies;

        Focus(String label, String description, List<String> competencies) {
            this.label = label;
            this.description = description;
            this.competencies = competencies;
        }

        public String label() {
            return label;
        }

        public String description() {
            return description;
        }

        public List<String> competencies() {
            return competencies;
        }
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "session_id")
    private Long id;

    @Column(name = "company_id", nullable = false)
    private Long companyId;

    @Column(nullable = false, length = 100)
    private String title;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(name = "ends_at", nullable = false)
    private Instant endsAt;

    @Column(nullable = false)
    private boolean proctoring;

    /** 서버 추론 감독 사용 회차인지. 백엔드 스위치(pair.vision.enabled)도 켜져 있어야 실제로 쓴다 */
    @ColumnDefault("false")  // 운영 V29 의 DEFAULT FALSE 와 맞춤. 테스트 H2 스키마(엔티티로 생성)에서 컬럼을 빼고 INSERT 해도 되게 한다
    @Column(name = "server_vision", nullable = false)
    private boolean serverVision;

    @ColumnDefault("'BATCH'")  // 운영 V48 DEFAULT 와 동일
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "scoring_mode", nullable = false, length = 10)
    private ScoringMode scoringMode = ScoringMode.BATCH;

    /** 빠른 구성에서 고른 중점. 직접 골라 만든 회차는 null */
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(length = 16)
    private Focus focus;

    /** 실전 응시자 본인에게 강점 요약을 보여 줄지. null 은 false(기본은 보이지 않음) */
    @Column(name = "candidate_summary_visible")
    private Boolean candidateSummaryVisible;

    /** 만든 회원 (같은 회사 MANAGER 또는 관리자) */
    @Column(name = "created_by", nullable = false)
    private Long createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    /** 시작 전 취소 시각. 회차는 지우지 않고 기록을 남긴다 */
    @Column(name = "canceled_at")
    private Instant canceledAt;

    /** 마지막으로 올린 대상자 CSV 원본의 저장 위치 */
    @Column(name = "participants_csv_key")
    private String participantsCsvKey;

    /** 회차 과제 (tasks.task_id 와 순서). 화면에는 TaskCatalogService 로 code 를 붙여 보여 준다 */
    @ElementCollection
    @CollectionTable(name = "exam_session_tasks", joinColumns = @JoinColumn(name = "session_id"))
    private final Set<SessionTask> tasks = new HashSet<>();

    public ExamSession(Long companyId, String title, Instant startsAt, Instant endsAt, boolean proctoring,
            List<Long> taskIds, Long createdBy, Instant createdAt) {
        this.companyId = companyId;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        update(title, startsAt, endsAt, proctoring, taskIds);
    }

    public void update(String title, Instant startsAt, Instant endsAt, boolean proctoring, List<Long> taskIds) {
        if (!endsAt.isAfter(startsAt)) throw new BadRequestException("종료 시각은 시작 시각보다 뒤여야 합니다.");
        if (taskIds == null || taskIds.isEmpty()) throw new BadRequestException("과제를 하나 이상 골라 주세요.");
        if (taskIds.stream().distinct().count() != taskIds.size()) throw new BadRequestException("같은 과제를 두 번 넣을 수 없습니다.");
        this.title = title;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.proctoring = proctoring;
        if (!taskIds.equals(getTaskIds())) {
            // 바뀐 행만 지우고 넣는다 (Hibernate 는 지우기를 넣기보다 먼저 해서 (회차, 순서) 유일 검사에 걸리지 않는다)
            Set<SessionTask> next = new HashSet<>();
            for (int i = 0; i < taskIds.size(); i++) next.add(new SessionTask(taskIds.get(i), (short) (i + 1)));
            this.tasks.retainAll(next);
            this.tasks.addAll(next);
        }
    }

    public Phase phase(Instant now) {
        if (canceledAt != null) return Phase.CANCELED;
        if (closedAt != null) return Phase.ENDED;
        if (now.isBefore(startsAt)) return Phase.UPCOMING;
        if (now.isBefore(endsAt)) return Phase.LIVE;
        return Phase.ENDED;
    }

    public void close(Instant at) {
        this.closedAt = at;
    }

    /** 시작 전에만 취소할 수 있다 (DB 에도 canceled_at < starts_at 검사가 있다) */
    public void cancel(Instant at) {
        if (canceledAt != null) throw new ExamSessionStateException("이미 취소한 회차입니다.");
        if (!at.isBefore(startsAt)) throw new ExamSessionStateException("시작한 회차는 취소할 수 없습니다.");
        this.canceledAt = at;
    }

    public void recordParticipantsCsv(String key) {
        this.participantsCsvKey = key;
    }

    /** 업로드한 대상자 원본 파일을 지운 뒤 키를 비운다 */
    public void clearParticipantsCsv() {
        this.participantsCsvKey = null;
    }

    public void changeServerVision(boolean enabled) {
        this.serverVision = enabled;
    }

    public void changeScoringMode(ScoringMode mode) {
        this.scoringMode = mode;
    }

    public void changeFocus(Focus focus) {
        this.focus = focus;
    }

    public void changeCandidateSummaryVisible(boolean visible) {
        this.candidateSummaryVisible = visible;
    }

    public boolean isCandidateSummaryVisible() {
        return Boolean.TRUE.equals(candidateSummaryVisible);
    }

    public List<Long> getTaskIds() {
        return tasks.stream().sorted(Comparator.comparingInt(SessionTask::sortOrder)).map(SessionTask::taskId).toList();
    }
}
