package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.dto.VisionEventRequest;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.entity.ProctorEvent;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ProctorEventRepository;

/** 추론 서버 이벤트의 boxes 저장: 처음 이벤트는 그대로 저장, 마무리(final) 이벤트는 박스를 덮어쓴다 */
class VisionEventBoxServiceTest {

    static final Instant NOW = Instant.parse("2026-12-01T01:00:00Z");
    static final String KEY = "AAAAAAAAAAAAAAAAAAAAAA";
    static final String CLIENT_ID = "v0123456789abcdef0123456789abcdef";

    final ObjectMapper json = new ObjectMapper();
    ExamParticipantRepository participants = mock(ExamParticipantRepository.class);
    ProctorEventRepository events = mock(ProctorEventRepository.class);
    ParticipantProgressService progress = mock(ParticipantProgressService.class);
    VisionSessionService vision = mock(VisionSessionService.class);
    ExamParticipant participant = mock(ExamParticipant.class);
    ExamSession session = mock(ExamSession.class);
    VisionRelayService relay = mock(VisionRelayService.class);
    VisionEventService service;
    ProctorEvent saved;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new VisionEventService(participants, events, progress, vision, json, clock, mock(PlatformTransactionManager.class),
                relay);
        when(participants.findByVisionKey(KEY)).thenReturn(Optional.of(participant));
        when(participant.getId()).thenReturn(7L);
        when(participant.getSession()).thenReturn(session);
        when(session.getEndsAt()).thenReturn(NOW.plusSeconds(3600));
        when(vision.isActive(session)).thenReturn(true);
        when(progress.of(participant)).thenReturn(new ParticipantProgressService.Progress(NOW.minusSeconds(1800), null, Map.of(), Map.of(), List.of()));
        when(events.countByParticipantId(7L)).thenReturn(0L);
        when(events.saveAndFlush(any(ProctorEvent.class))).thenAnswer(inv -> {
            saved = inv.getArgument(0);
            return saved;
        });
        when(events.findByParticipantIdAndClientId(7L, CLIENT_ID)).thenAnswer(inv -> Optional.ofNullable(saved));
    }

    private VisionEventRequest request(String detailJson, boolean isFinal, int durationMs) throws Exception {
        return new VisionEventRequest(CLIENT_ID, KEY, "TABLET", "PHONE_CAM", NOW.minusSeconds(60).toEpochMilli(), durationMs, 0.9,
                json.readTree(detailJson), isFinal, "r1");
    }

    private static String box(long recvMs) {
        return "{\"recvMs\":%d,\"x0\":0.1,\"y0\":0.1,\"x1\":0.4,\"y1\":0.4,\"score\":0.8}".formatted(recvMs);
    }

    @Test
    @DisplayName("새 이벤트의 박스는 detail 에 저장되고 이상한 박스는 버려진다")
    void storesValidBoxesOnly() throws Exception {
        service.receive(request("{\"label\":\"tablet\",\"boxes\":[" + box(1000) + ",{\"recvMs\":2,\"x0\":2,\"y0\":0,\"x1\":3,\"y1\":1,\"score\":1}]}", false, 3000));
        assertThat(EventBoxService.read(json, saved.getDetail())).extracting(b -> b.recvMs()).containsExactly(1000L);
        assertThat(json.readTree(saved.getDetail()).path("label").asText()).isEqualTo("tablet");
    }

    @Test
    @DisplayName("마무리(final) 이벤트가 오면 먼저 저장된 박스를 구간 전체 박스로 덮어쓴다")
    void finalEventOverwritesBoxes() throws Exception {
        service.receive(request("{\"label\":\"tablet\",\"boxes\":[" + box(1000) + "]}", false, 3000));
        service.receive(request("{\"label\":\"tablet\",\"boxes\":[" + box(1000) + "," + box(2000) + "," + box(3000) + "]}", true, 9000));
        assertThat(EventBoxService.read(json, saved.getDetail())).extracting(b -> b.recvMs()).containsExactly(1000L, 2000L, 3000L);
        assertThat(saved.getDurationMs()).isEqualTo(9000);
        assertThat(json.readTree(saved.getDetail()).path("rulesVersion").asText()).isEqualTo("r1");
    }

    @Test
    @DisplayName("final 이 아닌 재전송은 박스를 바꾸지 않는다")
    void nonFinalResendKeepsBoxes() throws Exception {
        service.receive(request("{\"label\":\"tablet\",\"boxes\":[" + box(1000) + "]}", false, 3000));
        service.receive(request("{\"label\":\"tablet\",\"boxes\":[" + box(5000) + "]}", false, 4000));
        assertThat(EventBoxService.read(json, saved.getDetail())).extracting(b -> b.recvMs()).containsExactly(1000L);
    }

    @Test
    @DisplayName("final 에 박스가 없으면 기존 박스를 지우지 않는다")
    void finalWithoutBoxesKeepsOld() throws Exception {
        service.receive(request("{\"label\":\"tablet\",\"boxes\":[" + box(1000) + "]}", false, 3000));
        service.receive(request("{\"label\":\"tablet\"}", true, 9000));
        assertThat(EventBoxService.read(json, saved.getDetail())).hasSize(1);
    }

    @Test
    @DisplayName("응시자 화면에 같은 사건을 열림 → 늘어남 → 닫힘으로 알리고, 길이가 그대로인 재전송은 알리지 않는다")
    void notifiesIncidentPhases() throws Exception {
        service.receive(request("{\"label\":\"tablet\"}", false, 3000));
        service.receive(request("{\"label\":\"tablet\"}", false, 3000));
        service.receive(request("{\"label\":\"tablet\"}", false, 5000));
        service.receive(request("{\"label\":\"tablet\"}", true, 9000));
        org.mockito.ArgumentCaptor<VisionEventService.IncidentNotice> sent = org.mockito.ArgumentCaptor.forClass(VisionEventService.IncidentNotice.class);
        org.mockito.Mockito.verify(relay, org.mockito.Mockito.times(3)).notifyIncident(sent.capture());
        assertThat(sent.getAllValues()).extracting(VisionEventService.IncidentNotice::phase).containsExactly("open", "update", "close");
        assertThat(sent.getAllValues()).extracting(VisionEventService.IncidentNotice::durationMs).containsExactly(3000, 5000, 9000);
        assertThat(sent.getAllValues()).extracting(VisionEventService.IncidentNotice::clientId).containsOnly(CLIENT_ID);
    }
}
