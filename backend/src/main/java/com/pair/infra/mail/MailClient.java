package com.pair.infra.mail;

import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;

/**
 * MIME 을 만들다 실패하면 {@link MailPreparationException}, 보내다 실패하면 Spring 의 MailException 을 그대로 던진다.
 * 실패 처리(기록, 재시도, 예외 바꾸기)는 부르는 쪽이 정한다.
 */
@Component
@RequiredArgsConstructor
public class MailClient {

    private final JavaMailSender mail;

    public void send(String from, String to, String subject, String text, String html) {
        send(from, to, subject, text, html, null, null);
    }

    /** calendar 가 있으면 일정 파일(.ics)을 붙인다. method 는 {@link IcsBuilder#method} 값(PUBLISH, CANCEL) */
    public void send(String from, String to, String subject, String text, String html, byte[] calendar, String method) {
        try {
            MimeMessage mime = mail.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mime, true, "UTF-8");
            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(text, html);
            helper.addInline(MailLayout.LOGO_CID, MailLayout.LOGO, "image/png");
            if (calendar != null) {
                helper.addAttachment("pAIr-exam.ics", new ByteArrayResource(calendar), IcsBuilder.CONTENT_TYPE + method);
            }
            mail.send(mime);
        } catch (MessagingException e) {
            throw new MailPreparationException(e);
        }
    }
}
