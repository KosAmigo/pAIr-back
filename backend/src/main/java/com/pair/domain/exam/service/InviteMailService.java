package com.pair.domain.exam.service;

import com.pair.domain.exam.dto.InvitesCreatedDto;
import com.pair.domain.exam.dto.SessionNoticeDto;
import com.pair.global.security.InviteTokenService;
import com.pair.infra.mail.IcsBuilder;
import com.pair.infra.mail.MailClient;
import com.pair.infra.mail.MailLayout;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;


import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.global.config.ExamProperties;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamParticipantRepository;

/**
 * 회차 메일: 초대(등록 즉시·다시 보내기), 변경·취소 안내, 시작 하루 전 알림.
 * 초대·안내는 트랜잭션이 커밋된 뒤(AFTER_COMMIT)에 별도 스레드(@Async)에서 보낸다.
 * 그래서 1000명을 올려도 업로드 응답은 바로 돌아오고, 메일 서버가 느리거나 죽어도 등록은 남는다.
 * 초대 결과(SENT/FAILED)는 대상자마다 짧은 트랜잭션으로 저장한다. 실패한 초대는 콘솔에서 다시 보낼 수 있다.
 * 입장 토큰 원문은 DB 에 없어서 초대 메일에만 링크가 들어간다. 안내·알림 메일은 "초대 메일의 링크"를 가리킨다.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class InviteMailService {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(KST);
    /** 응시자가 시작 몇 분 전까지 들어와 환경을 세팅해야 하는지 (운영 규칙). 안내 문구와 입장 가능 시각이 이 값으로 정해진다 */
    private static final Duration ENTRY_LEAD = Duration.ofMinutes(30);

    private final MailClient mail;
    private final ExamParticipantRepository participants;
    private final TransactionTemplate tx;
    private final ExamProperties props;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onInvitesCreated(InvitesCreatedDto event) {
        for (InvitesCreatedDto.Invite invite : event.invites()) sendInvite(invite);
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSessionNotice(SessionNoticeDto event) {
        for (Long id : event.participantIds()) {
            Mail msg = tx.execute(status -> participants.findById(id)
                    .map(p -> notice(p, event.kind())).orElse(null));
            if (msg != null) trySend(msg, id, "안내");
        }
    }

    /** 하루 전 알림. 스케줄러 스레드에서 바로 부른다 (발송 시각은 이미 잡아 둠) */
    public void sendReminders(List<Long> participantIds) {
        for (Long id : participantIds) {
            Mail msg = tx.execute(status -> participants.findById(id).map(this::reminder).orElse(null));
            if (msg != null) trySend(msg, id, "알림");
        }
    }

    void sendInvite(InvitesCreatedDto.Invite invite) {
        Long id = invite.participantId();
        Mail msg = tx.execute(status -> participants.findById(id)
                // 그 사이 다시 보내기로 토큰이 바뀌었으면 옛 링크는 보내지 않는다
                .filter(p -> p.getInviteTokenHash().equals(InviteTokenService.hash(invite.token())))
                .map(p -> invite(p, invite.token())).orElse(null));
        if (msg == null) return;
        String error = trySend(msg, id, "초대");
        tx.executeWithoutResult(status -> participants.recordInviteResult(id, InviteTokenService.hash(invite.token()),
                error == null ? ExamParticipant.InviteStatus.SENT : ExamParticipant.InviteStatus.FAILED,
                ExamParticipant.trimInviteError(error)));
    }

    /** @return 실패하면 오류 문구, 성공하면 null */
    private String trySend(Mail msg, Long participantId, String kind) {
        try {
            mail.send(props.mailFrom(), msg.to(), msg.subject(), msg.text(), msg.html(), msg.calendar(), msg.calendarMethod());
            return null;
        } catch (MailException e) {
            // 메일 주소는 개인정보라 로그에 남기지 않는다
            log.warn("{} 메일 발송 실패: participantId={} ({})", kind, participantId, e.getClass().getSimpleName());
            return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
    }

    /** 보낼 메일 한 통: 받는 주소, 제목, 글자 본문, HTML 본문, (있으면) 일정 파일과 그 method */
    record Mail(String to, String subject, String text, String html, byte[] calendar, String calendarMethod) {
        Mail withCalendar(ExamSession s, boolean canceled) {
            Instant now = Instant.now();
            // 같은 회차의 일정 파일끼리는 sequence 가 큰 쪽이 최신이다. 시각(초)이면 다시 보내기·변경·취소 순서가 맞는다
            var event = new IcsBuilder.Event("session-" + s.getId() + "@pair", s.getTitle(), calendarNote(s),
                    s.getStartsAt(), s.getEndsAt(), (int) now.getEpochSecond(), canceled, (int) ENTRY_LEAD.toMinutes());
            return new Mail(to, subject, text, html, IcsBuilder.build(event, now), IcsBuilder.method(event));
        }
    }

    private static String calendarNote(ExamSession s) {
        return "시험 시작 30분 전부터 초대 메일의 링크로 입장할 수 있습니다. (입장 가능 시각: " + entryOpensAt(s) + ")";
    }

    Mail invite(ExamParticipant p, String token) {
        ExamSession s = p.getSession();
        String url = entryUrl(token);
        String when = WHEN.format(s.getStartsAt()) + " ~ " + WHEN.format(s.getEndsAt()) + " (한국 시간)";
        String text = """
                %s님, 안녕하세요.

                %s 시험에 초대되었습니다.
                시험 시간: %s

                아래 링크로 입장하세요. 링크는 본인에게만 발급되었으니 다른 사람과 공유하지 마세요.
                이 메일을 다시 받았다면 이전 메일의 링크는 더 이상 쓸 수 없습니다.
                %s

                %s
                """.formatted(p.getName(), s.getTitle(), when, url, entryGuide(s).text());
        String html = MailLayout.html(s.getTitle() + " 시험에 초대되었습니다", p.getName() + "님, 안녕하세요.",
                withGuide(List.of("아래 단추로 시험에 입장하세요."), s),
                facts(s, when),
                new MailLayout.Button("시험 입장하기", url),
                List.of("입장 링크는 본인에게만 발급되었습니다. 다른 사람과 공유하지 마세요.",
                        "이 메일을 다시 받았다면 이전 메일의 링크는 더 이상 쓸 수 없습니다."));
        return message(p, "[pAIr] " + s.getTitle() + " 시험 안내", text, html).withCalendar(s, false);
    }

    /** 응시자가 입장해 환경을 세팅해야 하는 시각 (시작 시각 − 30분) */
    private static String entryOpensAt(ExamSession s) {
        return WHEN.format(s.getStartsAt().minus(ENTRY_LEAD)) + " (한국 시간)";
    }

    /** 시험 시간 표와 입장 가능 시각 표. 글자 본문의 안내(entryGuide)와 같은 값이다 */
    private static List<MailLayout.Fact> facts(ExamSession s, String when) {
        return List.of(new MailLayout.Fact("시험 시간", when), new MailLayout.Fact("입장 가능 시각 (시작 30분 전)", entryOpensAt(s)));
    }

    private static List<String> withGuide(List<String> lead, ExamSession s) {
        List<String> all = new ArrayList<>(lead);
        all.addAll(entryGuide(s).lines());
        return List.copyOf(all);
    }

    /** 입장 안내 문구. 글자 본문(text)과 HTML 이 같은 줄을 쓰도록 한 곳에서 만든다. HTML 은 입장 가능 시각을 표(facts)로 따로 보여 준다 */
    private record EntryGuide(String opensAt, List<String> lines) {
        String text() {
            return "입장 가능 시각: " + opensAt + " (시험 시작 30분 전)\n" + String.join("\n", lines);
        }
    }

    /**
     * 시작 30분 전까지 입장해 환경을 세팅하라는 안내. 절차는 프런트 입장 화면(Entry.tsx)과 같다.
     * 감독 없음: 정보 확인·동의 후 대기실. 감독(서버 추론 끔): 같은 흐름에 전체 화면·이탈 기록.
     * 서버 추론 감독: 웹캠·휴대폰 보조 캠 연결과 환경 점검(귀·손목 사진, 책상)까지 마쳐야 시작할 수 있다.
     */
    private static EntryGuide entryGuide(ExamSession s) {
        String opens = entryOpensAt(s);
        if (s.isProctoring() && s.isServerVision()) {
            return new EntryGuide(opens, List.of(
                    "시험 시작 30분 전까지 입장해 주세요. 입장 후 감독 동의, 웹캠과 휴대폰 보조 캠 연결, 응시 환경 점검(귀·손목 사진, 책상)을 마쳐야 시험을 시작할 수 있습니다.",
                    "준비물: 웹캠이 있는 PC(크롬 권장), 카메라가 있는 휴대폰, 휴대폰 거치대.",
                    "휴대폰은 입장 화면의 QR 코드로 연결합니다. 휴대폰이 연결되지 않으면 시험을 시작할 수 없습니다. 이어폰·스마트워치 착용 여부는 점검 때 찍는 귀·손목 사진으로 확인합니다."));
        }
        if (s.isProctoring()) {
            return new EntryGuide(opens, List.of(
                    "시험 시작 30분 전까지 입장해 주세요. 입장 후 응시자 정보 확인과 필수 동의를 마치고 대기실에서 기다리면 됩니다.",
                    "시험 중에는 전체 화면을 유지해 주세요. 다른 탭이나 창으로 이동하면 이탈로 기록됩니다."));
        }
        return new EntryGuide(opens, List.of(
                "시험 시작 30분 전까지 입장해 주세요. 입장 후 응시자 정보 확인과 필수 동의를 마치고 대기실에서 기다리면, 시작 시각에 시험 화면으로 이동합니다."));
    }

    Mail notice(ExamParticipant p, SessionNoticeDto.Kind kind) {
        ExamSession s = p.getSession();
        String when = WHEN.format(s.getStartsAt()) + " ~ " + WHEN.format(s.getEndsAt()) + " (한국 시간)";
        return switch (kind) {
            case CHANGED -> message(p, "[pAIr] " + s.getTitle() + " 시험 일정 변경 안내", """
                    %s님, 안녕하세요.

                    %s 시험 내용이 바뀌었습니다.
                    바뀐 시험 시간: %s

                    입장은 처음 받은 초대 메일의 링크를 그대로 쓰면 됩니다.

                    %s
                    """.formatted(p.getName(), s.getTitle(), when, entryGuide(s).text()),
                    MailLayout.html(s.getTitle() + " 시험 일정이 변경되었습니다", p.getName() + "님, 안녕하세요.",
                            withGuide(List.of("시험 내용이 바뀌었습니다."), s),
                            List.of(new MailLayout.Fact("바뀐 시험 시간", when),
                                    new MailLayout.Fact("입장 가능 시각 (시작 30분 전)", entryOpensAt(s))), null,
                            List.of("입장은 처음 받은 초대 메일의 링크를 그대로 쓰면 됩니다.")))
                    .withCalendar(s, false);
            case CANCELED -> message(p, "[pAIr] " + s.getTitle() + " 시험 취소 안내", """
                    %s님, 안녕하세요.

                    %s 시험(%s 시작 예정)이 취소되었습니다.
                    초대 메일의 입장 링크는 더 이상 쓸 수 없습니다.
                    """.formatted(p.getName(), s.getTitle(), WHEN.format(s.getStartsAt())),
                    MailLayout.html(s.getTitle() + " 시험이 취소되었습니다", p.getName() + "님, 안녕하세요.",
                            List.of(s.getTitle() + " 시험(" + WHEN.format(s.getStartsAt()) + " 시작 예정)이 취소되었습니다."),
                            List.of(), null, List.of("초대 메일의 입장 링크는 더 이상 쓸 수 없습니다.")))
                    .withCalendar(s, true);
        };
    }

    Mail reminder(ExamParticipant p) {
        ExamSession s = p.getSession();
        String when = WHEN.format(s.getStartsAt()) + " ~ " + WHEN.format(s.getEndsAt()) + " (한국 시간)";
        return message(p, "[pAIr] 내일 " + s.getTitle() + " 시험이 있습니다", """
                %s님, 안녕하세요.

                %s 시험이 곧 시작합니다.
                시험 시간: %s

                초대 메일의 입장 링크로 들어오세요. 링크를 찾을 수 없으면 시험 담당자에게 다시 보내 달라고 요청하세요.

                %s
                """.formatted(p.getName(), s.getTitle(), when, entryGuide(s).text()),
                MailLayout.html("내일 " + s.getTitle() + " 시험이 있습니다", p.getName() + "님, 안녕하세요.",
                        withGuide(List.of(s.getTitle() + " 시험이 곧 시작합니다."), s),
                        facts(s, when), null,
                        List.of("초대 메일의 입장 링크로 들어오세요. 링크를 찾을 수 없으면 시험 담당자에게 다시 보내 달라고 요청하세요.")));
    }

    private Mail message(ExamParticipant p, String subject, String text, String html) {
        return new Mail(p.getEmail(), subject, text, html, null, null);
    }

    String entryUrl(String token) {
        String base = props.entryBaseUrl().endsWith("/") ? props.entryBaseUrl().substring(0, props.entryBaseUrl().length() - 1)
                : props.entryBaseUrl();
        // 프론트 라우트는 /entry (App.tsx). 토큰은 쿼리로 넘긴다
        return base + "/entry?invite=" + token;
    }
}
