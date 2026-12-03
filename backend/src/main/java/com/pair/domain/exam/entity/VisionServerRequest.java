package com.pair.domain.exam.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 추론 서버 켜기 요청 1건. 서버 추론 감독 회차마다 하나이고, 서버가 준비됨이 되면 처리됨(handledAt)이 된다. */
@Entity
@Table(name = "vision_server_requests")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class VisionServerRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "request_id")
    private Long id;

    @Column(name = "session_id", nullable = false, unique = true)
    private Long sessionId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "handled_at")
    private Instant handledAt;

    /** 회차 생성자에게 서버 준비 메일을 보낸 시각. 비어 있으면 아직 안 보냈다(실패 포함) */
    @Column(name = "notified_at")
    private Instant notifiedAt;

    public VisionServerRequest(Long sessionId, Instant createdAt) {
        this.sessionId = sessionId;
        this.createdAt = createdAt;
    }

    public boolean isHandled() { return handledAt != null; }
}
