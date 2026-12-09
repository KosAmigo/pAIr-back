package com.pair.domain.exam.service;

import com.pair.infra.storage.SnapshotStorage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import com.pair.domain.exam.exception.ExamParticipantNotFoundException;
import com.pair.domain.exam.exception.ExamSessionStateException;
import com.pair.domain.exam.exception.PhotoUploadInProgressException;
import com.pair.domain.exam.exception.ProctorPhotoDeletedException;
import com.pair.domain.exam.exception.ProctorPhotoNotFoundException;
import com.pair.global.error.BadRequestException;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.exam.dto.EnvCheckPhotoRequest;
import com.pair.domain.exam.dto.EnvCheckPhotoResponse;
import com.pair.domain.exam.entity.EnvCheckPhoto;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.EnvCheckPhotoRepository;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.exam.repository.SnapshotRetentionExtensionRepository;

/**
 * 환경 점검 사진(귀 왼쪽·오른쪽, 손목): 이어폰·스마트워치는 자동으로 분석하지 않고 감독관이 사진으로 확인한다.
 * 점검 화면이 찍은 사진을 올리면 대상자·단계마다 한 장을 두고, 다시 찍으면 덮어쓴다.
 * 시험 시작 전(입장 단계)에 올리므로 시작 여부는 묻지 않는다. 시험이 끝난 뒤(잠깐의 여유 제외)에는 받지 않는다.
 * 보관 기간은 감독 사진과 같다 (SnapshotRetentionService: 서버 추론 회차는 종료 후 3일, 아니면 7일, 연장 횟수만큼 늘어난다. 지나면 파일만 지우고 기록은 남긴다).
 */
@Service
@RequiredArgsConstructor
public class EnvCheckPhotoService {
    private static final Duration LATE_GRACE = Duration.ofMinutes(5);
    private static final int PURGE_BATCH = 500;

    private final ExamParticipantRepository participants;
    private final EnvCheckPhotoRepository photos;
    private final SnapshotValidationService validator;
    private final SnapshotStorage storage;
    private final SnapshotRetentionService retention;
    private final ExamSessionRepository sessions;
    private final SnapshotRetentionExtensionRepository extensions;
    private final Clock clock;

    @Transactional
    public EnvCheckPhotoResponse upload(String token, EnvCheckPhotoRequest req) {
        Instant now = clock.instant();
        ExamParticipant p = participants.requireByInviteToken(token);
        ExamSession s = p.getSession();
        if (!s.isProctoring()) throw new ExamSessionStateException("감독을 쓰지 않는 회차입니다.");
        if (s.getCanceledAt() != null) throw new ExamSessionStateException("취소된 회차입니다.");
        if (now.isAfter(s.getEndsAt().plus(LATE_GRACE))) throw new ExamSessionStateException("끝난 시험의 점검 사진은 받지 않습니다.");

        if (req.stage() == EnvCheckPhoto.Stage.PHONE_SETUP) throw new BadRequestException("휴대폰 점검 사진은 서버가 남깁니다.");
        return store(p, req.stage(), validator.decode(req.image()), now);
    }

    /**
     * 서버가 받은 사진을 점검 사진으로 남긴다 (휴대폰 점검 미통과로 저장할 때의 PHONE_SETUP).
     * 따로 커밋한다(REQUIRES_NEW): 저장이 실패해도 부른 쪽(동의 저장)이 롤백되지 않게. 사진은 서버가 받은 JPEG 그대로라 다시 검증하지 않는다.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public EnvCheckPhotoResponse storeServerPhoto(ExamParticipant p, EnvCheckPhoto.Stage stage, byte[] jpeg) {
        return store(p, stage, jpeg, clock.instant());
    }

    private EnvCheckPhotoResponse store(ExamParticipant p, EnvCheckPhoto.Stage stage, byte[] jpeg, Instant now) {
        EnvCheckPhoto f = photos.findByParticipantIdAndStage(p.getId(), stage).orElse(null);
        try {
            if (f == null) f = photos.saveAndFlush(new EnvCheckPhoto(p.getId(), stage, now));
            else f.replace(jpeg.length, now);
        } catch (org.springframework.dao.DataIntegrityViolationException raced) {
            throw new PhotoUploadInProgressException("같은 점검 사진을 다른 요청이 올리는 중입니다. 잠시 뒤 다시 시도해 주세요.");
        }
        // 파일 올리기가 실패하면 예외 → 기록도 롤백되어 주인 없는 기록이 남지 않는다
        String key = SnapshotStorage.envCheckKeyOf(p.getSession().getId(), f.getId());
        storage.put(key, jpeg);
        f.attachFile(key, jpeg.length);
        return EnvCheckPhotoResponse.from(f);
    }

    /** 콘솔: 대상자의 점검 사진 목록 (찍은 순서) */
    @Transactional(readOnly = true)
    public List<EnvCheckPhotoResponse> photosOf(Long sessionId, Long participantId) {
        ExamParticipant p = participants.findById(participantId)
                .filter(x -> x.getSession().getId().equals(sessionId))
                .orElseThrow(ExamParticipantNotFoundException::new);
        return photos.findByParticipantIdOrderByIdAsc(p.getId()).stream().map(EnvCheckPhotoResponse::from).toList();
    }

    /** 콘솔: 사진 보기. 다른 회차 번호로는 볼 수 없고, 보관 기간이 지나 지운 사진은 ProctorPhotoDeletedException */
    @Transactional(readOnly = true)
    public byte[] image(Long sessionId, Long photoId) {
        EnvCheckPhoto f = photos.findById(photoId).orElseThrow(() -> new ProctorPhotoNotFoundException("없는 사진입니다."));
        ExamParticipant p = participants.findById(f.getParticipantId()).orElseThrow(ExamParticipantNotFoundException::new);
        if (!p.getSession().getId().equals(sessionId)) throw new ProctorPhotoNotFoundException("없는 사진입니다.");
        if (f.getDeletedAt() != null) throw new ProctorPhotoDeletedException();
        return storage.get(f.getStorageKey()).orElseThrow(() -> new ProctorPhotoNotFoundException("사진 파일이 없습니다."));
    }

    /** 회차 종료 뒤 보관 기간(회차별 기본 일수, 연장 반영)이 지난 점검 사진 파일을 지우고 기록만 남긴다. @return 지운 장수 */
    @Transactional
    public int purgeExpired() {
        Instant now = clock.instant();
        // 서버 추론 회차는 보관이 더 짧아서 가장 짧은 기본 일수로 후보 회차를 모은 뒤 회차별 삭제 예정 시각으로 거른다 (ProctorService.purgeExpiredSnapshots 와 같다)
        Instant baseBefore = now.minus(Duration.ofDays(retention.shortestBaseDays()));
        int total = 0;
        for (Long sessionId : photos.findSessionIdsWithLive(baseBefore)) {
            ExamSession ended = sessions.findById(sessionId).orElse(null);
            if (ended == null || retention.expiryOf(ended, extensions.findBySessionIdOrderBySeqAsc(sessionId).size()).isAfter(now)) continue;
            List<EnvCheckPhoto> batch;
            do {
                batch = photos.findLiveOfSession(sessionId, PageRequest.of(0, PURGE_BATCH));
                for (EnvCheckPhoto f : batch) {
                    storage.delete(f.getStorageKey());
                    f.markDeleted(now);
                }
                photos.flush();
                total += batch.size();
            } while (batch.size() == PURGE_BATCH);
        }
        return total;
    }
}
