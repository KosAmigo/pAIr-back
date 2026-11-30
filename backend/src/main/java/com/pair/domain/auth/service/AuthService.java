package com.pair.domain.auth.service;

import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.dto.LoginRequest;
import com.pair.domain.auth.dto.NicknameAvailabilityResponse;
import com.pair.domain.auth.dto.NicknameUpdateRequest;
import com.pair.domain.auth.dto.RankingSettingRequest;
import com.pair.domain.auth.dto.PasswordChangeRequest;
import com.pair.domain.auth.dto.ProfileUpdateRequest;
import com.pair.domain.auth.dto.SignupRequest;
import com.pair.domain.auth.dto.UserResponse;
import com.pair.domain.auth.dto.WithdrawalRequest;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.entity.RefreshSession;
import com.pair.domain.auth.exception.EmailVerificationException;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.auth.repository.RefreshSessionRepository;
import com.pair.domain.company.entity.Company;
import com.pair.domain.company.repository.CompanyRepository;
import com.pair.global.error.ConflictException;
import com.pair.global.error.ForbiddenException;
import com.pair.global.error.UnauthorizedException;
import com.pair.global.security.CurrentUser;
import com.pair.global.security.JwtTokens;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.global.security.InviteTokenService;
import com.pair.domain.credit.service.CreditService;
import com.pair.domain.exam.repository.ExamSessionRepository;

/** 계정 생성·비밀번호 검증과 JWT 발급, 확인, 재발급 및 폐기를 처리한다. */
@Service
public class AuthService {

    private static final PasswordEncoder PASSWORD_ENCODER = new BCryptPasswordEncoder(12);

    private final AuthAccountRepository accounts;
    private final RefreshSessionRepository sessions;
    private final JwtTokens tokens;
    private final CreditService credits;
    private final EmailVerificationService emailVerification;
    private final ExamSessionRepository examSessions;
    private final WithdrawnEmailHashService withdrawnEmailHasher;
    private final CompanyRepository companies;
    private final TransactionTemplate tx;
    private final NicknameService nicknames;

    public AuthService(AuthAccountRepository accounts, RefreshSessionRepository sessions, JwtTokens tokens,
            CreditService credits, EmailVerificationService emailVerification, ExamSessionRepository examSessions,
            WithdrawnEmailHashService withdrawnEmailHasher, CompanyRepository companies, TransactionTemplate tx,
            NicknameService nicknames) {
        this.tx = tx;
        this.nicknames = nicknames;
        this.accounts = accounts;
        this.sessions = sessions;
        this.tokens = tokens;
        this.credits = credits;
        this.emailVerification = emailVerification;
        this.examSessions = examSessions;
        this.withdrawnEmailHasher = withdrawnEmailHasher;
        this.companies = companies;
    }

    public void requestEmailVerification(String email) {
        String normalizedEmail = normalizeEmail(email);
        if (accounts.existsByEmailIgnoreCase(normalizedEmail)) throw new ConflictException("이미 가입된 이메일입니다.");
        emailVerification.sendCode(normalizedEmail);
    }

    /** 계정 확인만 짧은 트랜잭션으로 하고, 메일 발송은 트랜잭션 밖에서 한다. */
    public void requestOnboardingEmailVerification(String accessToken) {
        JwtTokens.VerifiedToken jwt = requireAccess(accessToken);
        String email = tx.execute(status -> {
            AuthAccount account = lockCurrentAccount(jwt);
            if (account.isEmailVerified()) throw new ConflictException("이메일 인증이 이미 완료되었습니다.");
            return account.getEmail();
        });
        emailVerification.sendOnboardingCode(email);
    }

    @Transactional(noRollbackFor = EmailVerificationException.class)
    public void verifyOnboardingEmail(String accessToken, String code) {
        AuthAccount account = lockCurrentAccount(requireAccess(accessToken));
        if (account.isEmailVerified()) throw new ConflictException("이메일 인증이 이미 완료되었습니다.");
        EmailVerificationService.ConsumeResult verification = emailVerification.consume(account.getEmail(), code);
        if (verification != EmailVerificationService.ConsumeResult.CONSUMED) {
            throw new EmailVerificationException(verification.message());
        }
        account.markEmailVerified();
    }

    /** 인증된 이메일로 일반 회원을 생성하고 로그인 상태로 사용할 세션 토큰을 발급한다. */
    @Transactional(noRollbackFor = EmailVerificationException.class)
    public AuthResponse signup(SignupRequest request) {
        requireBcryptLength(request.password());
        String email = normalizeEmail(request.email());
        if (accounts.existsByEmailIgnoreCase(email)) throw new ConflictException("이미 가입된 이메일입니다.");
        // 닉네임은 인증번호를 쓰기 전에 검사해, 닉네임만 틀렸을 때 인증번호를 다시 받지 않게 한다
        boolean hasNickname = request.nickname() != null && !request.nickname().isBlank();
        if (hasNickname) requireAvailableNickname(request.nickname(), null);
        EmailVerificationService.ConsumeResult verification = emailVerification.consume(email, request.code());
        if (verification != EmailVerificationService.ConsumeResult.CONSUMED) {
            throw new EmailVerificationException(verification.message());
        }

        AuthAccount account = accounts.findByEmailIgnoreCase(withdrawnEmailHasher.hash(email)).orElse(null);
        boolean newAccount = account == null;
        String passwordHash = PASSWORD_ENCODER.encode(request.password());
        if (newAccount) {
            account = new AuthAccount(email, request.name().trim(), passwordHash);
        } else {
            account.reactivate(email, request.name().trim(), passwordHash);
        }
        if (hasNickname) account.changeNickname(NicknameService.normalize(request.nickname()), NicknameService.key(request.nickname()));
        try {
            account = accounts.saveAndFlush(account);
        } catch (DataIntegrityViolationException e) {
            // 위 검사 뒤에 같은 닉네임이 먼저 들어온 경우
            if (hasNickname && !nicknames.check(request.nickname(), null).available()) {
                throw new ConflictException("이미 사용 중인 닉네임입니다.");
            }
            throw new ConflictException("이미 가입된 이메일입니다.");
        }
        if (newAccount) credits.grantSignup(account.getId());
        return createSession(account);
    }

    /** 이메일과 BCrypt 비밀번호를 확인해 인증 실패 여부와 관계없이 같은 오류를 반환한다. */
    @Transactional
    public AuthResponse login(LoginRequest request) {
        String email = normalizeEmail(request.email());
        if (request.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new UnauthorizedException("이메일 또는 비밀번호가 올바르지 않습니다.");
        }
        AuthAccount account = accounts.findByEmailIgnoreCase(email)
                .filter(AuthAccount::isActive)
                .filter(a -> PASSWORD_ENCODER.matches(request.password(), a.getPasswordHash()))
                .orElseThrow(() -> new UnauthorizedException("이메일 또는 비밀번호가 올바르지 않습니다."));
        return createSession(account);
    }

    /** Access Token을 검증하고 현재 회원 상태와 권한, 토큰이 속한 로그인 세션이 살아 있는지를 DB에서 확인한다. */
    @Transactional(readOnly = true)
    public Optional<AuthAccount> findAccount(String token) {
        return tokens.verify(token, "access")
                .flatMap(jwt -> accounts.findById(jwt.userId())
                        .filter(a -> isCurrent(a, jwt)));
    }

    @Transactional(readOnly = true)
    public Optional<UserResponse> findUser(String token) {
        return findAccount(token).map(this::userResponse);
    }

    /** Refresh Token을 원자적으로 교체한다. */
    @Transactional
    public AuthResponse refresh(String refreshToken) {
        JwtTokens.VerifiedToken jwt = tokens.verify(refreshToken, "refresh")
                .orElseThrow(() -> new UnauthorizedException("유효하지 않은 리프레시 토큰입니다."));
        AuthAccount account = accounts.lockById(jwt.userId()).filter(AuthAccount::isActive)
                .orElseThrow(() -> new UnauthorizedException("유효하지 않은 리프레시 토큰입니다."));
        Instant now = Instant.now();
        String replacement = tokens.refresh(account.getId(), jwt.sessionId(), now);
        int updated = sessions.rotate(jwt.sessionId(), account.getId(), InviteTokenService.hash(refreshToken),
                InviteTokenService.hash(replacement), now, now.plus(JwtTokens.REFRESH_LIFETIME));
        if (updated != 1) throw new UnauthorizedException("유효하지 않은 리프레시 토큰입니다.");
        return response(account, jwt.sessionId(), replacement, now);
    }

    /** 현재 Refresh Token과 로그인 세션을 폐기한다. 그 세션의 Access Token도 바로 쓸 수 없고, 다른 기기의 세션은 그대로다. */
    @Transactional
    public void logout(String refreshToken) {
        JwtTokens.VerifiedToken jwt = tokens.verify(refreshToken, "refresh")
                .orElseThrow(() -> new UnauthorizedException("유효하지 않은 리프레시 토큰입니다."));
        if (sessions.revoke(jwt.sessionId(), jwt.userId(), InviteTokenService.hash(refreshToken), Instant.now()) != 1) {
            throw new UnauthorizedException("유효하지 않은 리프레시 토큰입니다.");
        }
    }

    @Transactional
    public void changePassword(String accessToken, PasswordChangeRequest request) {
        JwtTokens.VerifiedToken jwt = requireAccess(accessToken);
        AuthAccount account = lockCurrentAccount(jwt);
        requirePassword(account, request.currentPassword());
        requireBcryptLength(request.newPassword());
        // 현재 비밀번호는 위에서 확인했으므로 문자열 비교로 충분하다. 메일로 받은 임시 비밀번호를 그대로 쓰면 변경 의무를 피하게 된다
        if (request.newPassword().equals(request.currentPassword())) {
            throw new IllegalArgumentException("새 비밀번호는 현재 비밀번호와 달라야 합니다.");
        }
        account.changePassword(PASSWORD_ENCODER.encode(request.newPassword()));
        sessions.revokeAll(account.getId());
    }

    /** 내 정보 수정: 이름만 바꾼다. 로그인은 유지되고 바뀐 회원 정보를 돌려준다 */
    @Transactional
    public UserResponse updateProfile(String accessToken, ProfileUpdateRequest request) {
        JwtTokens.VerifiedToken jwt = requireAccess(accessToken);
        AuthAccount account = lockCurrentAccount(jwt);
        String name = request.name().trim();
        if (name.isEmpty()) throw new IllegalArgumentException("이름을 입력해 주세요.");
        account.rename(name);
        return userResponse(account);
    }

    /** 닉네임을 쓸 수 있는지(가입 화면·마이페이지). 로그인했으면 본인 지금 닉네임은 쓸 수 있다고 본다 */
    public NicknameAvailabilityResponse checkNickname(String nickname, String accessToken) {
        Long me = accessToken == null ? null : tokens.verify(accessToken, "access").map(JwtTokens.VerifiedToken::userId).orElse(null);
        return nicknames.check(nickname, me);
    }

    /** 닉네임 정하기·바꾸기 */
    @Transactional
    public UserResponse updateNickname(String accessToken, NicknameUpdateRequest request) {
        AuthAccount account = lockCurrentAccount(requireAccess(accessToken));
        requireAvailableNickname(request.nickname(), account.getId());
        account.changeNickname(NicknameService.normalize(request.nickname()), NicknameService.key(request.nickname()));
        try {
            accounts.saveAndFlush(account);
        } catch (DataIntegrityViolationException e) {
            throw new ConflictException("이미 사용 중인 닉네임입니다.");
        }
        return userResponse(account);
    }

    /** 랭킹 공개 동의. 일반 회원만, 공개하려면 닉네임이 있어야 한다 */
    @Transactional
    public UserResponse updateRanking(String accessToken, RankingSettingRequest request) {
        AuthAccount account = lockCurrentAccount(requireAccess(accessToken));
        if (account.getRole() != CurrentUser.Role.USER) throw new ForbiddenException("랭킹은 일반 회원만 참여할 수 있습니다.");
        if (request.rankingPublic() && account.getNickname() == null) {
            throw new ConflictException("랭킹을 공개하려면 먼저 닉네임을 정해 주세요.");
        }
        account.changeRankingPublic(request.rankingPublic());
        return userResponse(account);
    }

    private void requireAvailableNickname(String nickname, Long exceptUserId) {
        NicknameAvailabilityResponse r = nicknames.check(nickname, exceptUserId);
        if (r.available()) return;
        if (NicknameService.formatProblem(nickname) != null) throw new IllegalArgumentException(r.message());
        throw new ConflictException(r.message());
    }

    @Transactional
    public void withdraw(String accessToken, WithdrawalRequest request) {
        JwtTokens.VerifiedToken jwt = requireAccess(accessToken);
        accounts.findCompanyIdById(jwt.userId()).ifPresent(accounts::lockByCompanyId);
        AuthAccount account = lockCurrentAccount(jwt);
        requirePassword(account, request.currentPassword());
        if (account.getRole() == CurrentUser.Role.ADMIN) {
            throw new ForbiddenException("관리자 계정은 탈퇴할 수 없습니다.");
        }
        Instant now = Instant.now();
        if (account.getCompanyId() != null
                && examSessions.existsByCompanyIdAndCanceledAtIsNullAndEndsAtAfter(account.getCompanyId(), now)) {
            throw new ConflictException("예정 또는 진행 중인 회사 회차가 있어 탈퇴할 수 없습니다.");
        }
        if (account.getRole() == CurrentUser.Role.MANAGER) {
            throw new ForbiddenException("매니저는 먼저 위임하거나 관리자에게 교체를 요청해야 합니다.");
        }
        withdrawAccount(account, now);
    }

    /**
     * 계정을 탈퇴 처리한다: 이메일을 탈퇴 해시로 바꿔 같은 이메일로 다시 가입·기업 계정 발급을 할 수 있게 하고
     * (그때 이 행이 되살아난다), 비밀번호를 무효로 바꾸고 로그인 세션을 모두 끊는다.
     * 권한·회차 검사는 부르는 쪽이 한다 (본인 탈퇴, 관리자의 회사 삭제).
     */
    @Transactional
    public void withdrawAccount(AuthAccount account, Instant now) {
        String anonymousEmail = withdrawnEmailHasher.hash(normalizeEmail(account.getEmail()));
        // 탈퇴 해시 행이 이미 따로 있는 계정(중복 생성된 기존 데이터)은 무작위 주소로 익명화한다
        if (accounts.existsByEmailIgnoreCase(anonymousEmail)) {
            anonymousEmail = "withdrawn+" + InviteTokenService.next() + "@invalid.local";
        }
        emailVerification.removeForEmail(account.getEmail());
        account.withdraw(anonymousEmail, PASSWORD_ENCODER.encode(InviteTokenService.next()), now);
        sessions.revokeAll(account.getId());
    }

    private JwtTokens.VerifiedToken requireAccess(String accessToken) {
        return tokens.verify(accessToken, "access")
                .orElseThrow(() -> new UnauthorizedException("로그인이 필요합니다."));
    }

    private AuthAccount lockCurrentAccount(JwtTokens.VerifiedToken jwt) {
        return accounts.lockById(jwt.userId())
                .filter(a -> isCurrent(a, jwt))
                .orElseThrow(() -> new UnauthorizedException("로그인이 필요합니다."));
    }

    /** 활성 계정이고, 토큰 버전이 같고, 토큰의 로그인 세션이 폐기·만료되지 않았는지 */
    private boolean isCurrent(AuthAccount account, JwtTokens.VerifiedToken jwt) {
        return account.isActive() && account.getTokenVersion() == jwt.tokenVersion()
                && sessions.existsBySessionIdAndUserIdAndExpiresAtAfter(jwt.sessionId(), account.getId(), Instant.now());
    }

    private void requirePassword(AuthAccount account, String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72
                || !PASSWORD_ENCODER.matches(password, account.getPasswordHash())) {
            throw new UnauthorizedException("현재 비밀번호가 올바르지 않습니다.");
        }
    }

    private AuthResponse createSession(AuthAccount account) {
        Instant now = Instant.now();
        sessions.deleteExpired(now);
        String sessionId = InviteTokenService.next();
        String refreshToken = tokens.refresh(account.getId(), sessionId, now);
        sessions.save(new RefreshSession(sessionId, account.getId(), InviteTokenService.hash(refreshToken),
                now, now.plus(JwtTokens.REFRESH_LIFETIME)));
        return response(account, sessionId, refreshToken, now);
    }

    private AuthResponse response(AuthAccount account, String sessionId, String refreshToken, Instant now) {
        return new AuthResponse(tokens.access(account.getId(), account.getTokenVersion(), sessionId, now), refreshToken,
                JwtTokens.ACCESS_LIFETIME.toSeconds(), userResponse(account));
    }

    private UserResponse userResponse(AuthAccount account) {
        String companyName = account.getCompanyId() == null ? null : companies.findById(account.getCompanyId())
                .map(Company::getName)
                .orElseThrow(() -> new IllegalStateException("회원의 회사를 찾을 수 없습니다: " + account.getCompanyId()));
        return UserResponse.from(account, companyName);
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static void requireBcryptLength(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("비밀번호는 UTF-8 기준 72바이트 이하여야 합니다.");
        }
    }
}
