package com.pair.domain.auth.service;

import java.time.Instant;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import com.pair.domain.auth.entity.UserConsent;
import com.pair.domain.auth.exception.ConsentRequiredException;
import com.pair.domain.auth.repository.UserConsentRepository;

/** 이용약관·개인정보 처리방침 동의를 남긴다(일반 가입, 기업 초대 수락, 기업 담당자 온보딩). 버전은 화면이 보낸 그대로 */
@Service
@RequiredArgsConstructor
public class UserConsentService {

    private final UserConsentRepository consents;

    /** 버전이 비어 있으면 동의하지 않은 것으로 보고 거부한다. 부르는 쪽 트랜잭션에 함께 묶인다 */
    public void record(Long userId, String termsVersion, String privacyVersion) {
        if (isBlank(termsVersion) || isBlank(privacyVersion)) {
            throw new ConsentRequiredException();
        }
        consents.save(new UserConsent(userId, termsVersion.trim(), privacyVersion.trim(), Instant.now()));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
