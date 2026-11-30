package com.pair.domain.exam.service;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.exam.entity.EnvCheckPhoto;
import com.pair.domain.exam.entity.ExamParticipant;

/**
 * 서버 추론 회차의 휴대폰 점검 미통과 기록 (2026-11-30).
 * 응시자가 휴대폰 점검(키보드·마우스·두 손 인식)을 통과하지 못한 채 점검 결과를 저장하면,
 * 점검 중 서버가 받은 마지막 휴대폰 사진을 점검 사진(PHONE_SETUP)으로 남겨 기업 감독관이 콘솔에서 확인하게 한다.
 * 사진을 남기지 못해도 입장은 막지 않는다 (점검 결과는 그대로 저장되고 콘솔 "점검 미통과" 에 나온다).
 */
@Service
public class PhoneSetupPhotoService {
    private static final Logger log = LoggerFactory.getLogger(PhoneSetupPhotoService.class);

    private final VisionRelayService relay;
    private final EnvCheckPhotoService photos;

    public PhoneSetupPhotoService(VisionRelayService relay, EnvCheckPhotoService photos) {
        this.relay = relay;
        this.photos = photos;
    }

    /** 점검 결과(envCheck)의 휴대폰 항목이 통과하지 못했으면 마지막 휴대폰 사진을 남긴다. @return 남겼는지 */
    public boolean captureIfFailed(ExamParticipant p, JsonNode envCheck) {
        if (!phoneFailed(envCheck)) return false;
        Optional<byte[]> image = relay.latestCheckPhone(p.getId());
        if (image.isEmpty()) {
            log.info("휴대폰 점검 미통과 사진 없음 (대상자 {}): 점검 중 받은 휴대폰 사진이 없습니다", p.getId());
            return false;
        }
        try {
            photos.storeServerPhoto(p, EnvCheckPhoto.Stage.PHONE_SETUP, image.get());
            return true;
        } catch (RuntimeException e) {
            log.warn("휴대폰 점검 미통과 사진 저장 실패 (대상자 {}): {}", p.getId(), e.getClass().getSimpleName());
            return false;
        }
    }

    /** 점검 결과 JSON 의 phone.passed 가 false 인지 (휴대폰 항목이 없으면 미통과로 보지 않는다) */
    static boolean phoneFailed(JsonNode envCheck) {
        JsonNode phone = envCheck == null ? null : envCheck.path("phone");
        return phone != null && phone.isObject() && phone.has("passed") && !phone.path("passed").asBoolean(true);
    }
}
