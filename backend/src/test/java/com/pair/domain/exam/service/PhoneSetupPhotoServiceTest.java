package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.entity.EnvCheckPhoto;
import com.pair.domain.exam.entity.ExamParticipant;

class PhoneSetupPhotoServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private VisionRelayService relay;
    private EnvCheckPhotoService photos;
    private PhoneSetupPhotoService service;
    private ExamParticipant participant;

    @BeforeEach
    void setUp() {
        relay = mock(VisionRelayService.class);
        photos = mock(EnvCheckPhotoService.class);
        service = new PhoneSetupPhotoService(relay, photos);
        participant = mock(ExamParticipant.class);
        when(participant.getId()).thenReturn(7L);
    }

    private JsonNode env(String phone) throws Exception {
        return json.readTree("{\"pc\": {\"passed\": true}, \"phone\": " + phone + "}");
    }

    @Test
    @DisplayName("휴대폰 점검을 통과하지 못하면 마지막 휴대폰 사진을 PHONE_SETUP 으로 남긴다")
    void storesLastPhoneWhenPhoneFailed() throws Exception {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1};
        when(relay.latestCheckPhone(7L)).thenReturn(Optional.of(jpeg));

        boolean stored = service.captureIfFailed(participant, env("{\"passed\": false}"));

        assertThat(stored).isTrue();
        verify(photos).storeServerPhoto(participant, EnvCheckPhoto.Stage.PHONE_SETUP, jpeg);
    }

    @Test
    @DisplayName("휴대폰 점검을 통과했거나 휴대폰 항목이 없으면 사진을 남기지 않는다")
    void skipsWhenPhonePassedOrMissing() throws Exception {
        assertThat(service.captureIfFailed(participant, env("{\"passed\": true}"))).isFalse();
        assertThat(service.captureIfFailed(participant, env("null"))).isFalse();
        assertThat(service.captureIfFailed(participant, json.readTree("{\"stage\": \"consent\"}"))).isFalse();
        verify(relay, never()).latestCheckPhone(any(Long.class));
    }

    @Test
    @DisplayName("받은 휴대폰 사진이 없거나 저장이 실패해도 예외 없이 false 를 돌려준다 (입장을 막지 않는다)")
    void neverThrows() throws Exception {
        when(relay.latestCheckPhone(7L)).thenReturn(Optional.empty());
        assertThat(service.captureIfFailed(participant, env("{\"passed\": false}"))).isFalse();

        when(relay.latestCheckPhone(7L)).thenReturn(Optional.of(new byte[] {1}));
        when(photos.storeServerPhoto(any(), any(), any())).thenThrow(new IllegalStateException("s3 down"));
        assertThat(service.captureIfFailed(participant, env("{\"passed\": false}"))).isFalse();
    }
}
