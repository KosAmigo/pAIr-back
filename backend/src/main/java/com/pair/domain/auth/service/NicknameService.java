package com.pair.domain.auth.service;

import com.pair.domain.auth.dto.NicknameAvailabilityResponse;
import com.pair.domain.auth.repository.AuthAccountRepository;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 닉네임 규칙 (pAIr-docs 기획/자가진단_MMR_티어_기획안.md): 앞뒤 공백을 지운 2~12자, 한글·영문·숫자·밑줄(_)만.
 * 중복은 대소문자를 무시해 검사한다(key = 소문자). 운영자로 오해할 이름은 막는다.
 */
@Service
public class NicknameService {

    private static final Pattern ALLOWED = Pattern.compile("[가-힣A-Za-z0-9_]{2,12}");
    private static final Set<String> RESERVED = Set.of("admin", "administrator", "관리자", "운영자", "운영진", "pair", "페어", "system", "시스템");

    private final AuthAccountRepository accounts;

    public NicknameService(AuthAccountRepository accounts) {
        this.accounts = accounts;
    }

    /** 앞뒤 공백을 지운다 */
    public static String normalize(String nickname) {
        return nickname == null ? "" : nickname.strip();
    }

    /** 중복 검사용 값 */
    public static String key(String nickname) {
        return normalize(nickname).toLowerCase(Locale.ROOT);
    }

    /** 형식이 틀리면 이유를, 맞으면 null */
    public static String formatProblem(String nickname) {
        String n = normalize(nickname);
        if (n.isEmpty()) return "닉네임을 입력해 주세요.";
        if (!ALLOWED.matcher(n).matches()) return "닉네임은 2~12자의 한글, 영문, 숫자, 밑줄(_)만 쓸 수 있습니다.";
        if (RESERVED.contains(key(n))) return "쓸 수 없는 닉네임입니다.";
        return null;
    }

    /** 형식과 중복을 함께 본다. exceptUserId 는 본인(지금 닉네임을 그대로 다시 고르는 경우) */
    @Transactional(readOnly = true)
    public NicknameAvailabilityResponse check(String nickname, Long exceptUserId) {
        String problem = formatProblem(nickname);
        if (problem != null) return new NicknameAvailabilityResponse(false, problem);
        boolean taken = accounts.findIdByNicknameKey(key(nickname))
                .filter(id -> !id.equals(exceptUserId))
                .isPresent();
        return taken
                ? new NicknameAvailabilityResponse(false, "이미 사용 중인 닉네임입니다.")
                : new NicknameAvailabilityResponse(true, null);
    }
}
