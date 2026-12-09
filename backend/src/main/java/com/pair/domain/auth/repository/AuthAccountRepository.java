package com.pair.domain.auth.repository;

import com.pair.domain.auth.entity.AuthAccount;
import java.util.Collection;
import java.util.Optional;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

/** 회원 이메일을 대소문자 구분 없이 조회하고 중복 가입을 확인한다. */
public interface AuthAccountRepository extends JpaRepository<AuthAccount, Long> {
    /** 탈퇴한 지 cutoff 이전이고 응시 기록을 아직 비우지 않은 회원(오래된 탈퇴부터) */
    @Query("select a from AuthAccount a where a.memberStatus = 'WITHDRAWN' and a.deletedAt <= :cutoff and a.recordsPurgedAt is null order by a.deletedAt")
    java.util.List<AuthAccount> findWithdrawnDue(@org.springframework.data.repository.query.Param("cutoff") java.time.Instant cutoff,
            org.springframework.data.domain.Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<AuthAccount> findByEmailIgnoreCase(String email);
    boolean existsByEmailIgnoreCase(String email);

    /** 닉네임 중복 검사: key 는 소문자(NicknameService.key) */
    @Query("select a.id from AuthAccount a where a.nicknameKey = :key")
    Optional<Long> findIdByNicknameKey(@Param("key") String key);

    /** 이메일은 소문자로 넘긴다. */
    @Query("select a.email from AuthAccount a where lower(a.email) in :emails order by a.id")
    List<String> findRegisteredEmails(@Param("emails") Collection<String> emails);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AuthAccount a where lower(a.email) in :emails order by a.id")
    List<AuthAccount> lockByEmailIn(@Param("emails") Collection<String> emails);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AuthAccount a where a.id = :id")
    Optional<AuthAccount> lockById(@Param("id") Long id);

    @Query("select a.companyId from AuthAccount a where a.id = :id")
    Optional<Long> findCompanyIdById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AuthAccount a where a.companyId = :companyId order by a.id")
    List<AuthAccount> lockByCompanyId(@Param("companyId") Long companyId);

    List<AuthAccount> findByCompanyIdOrderByRoleAscNameAsc(Long companyId);

    /** 회사의 탈퇴하지 않은 매니저·감독관 id (앱 안 알림을 받을 사람) */
    @Query("select a.id from AuthAccount a where a.companyId = :companyId and a.deletedAt is null and a.memberStatus = 'ACTIVE' "
            + "and a.role in (com.pair.global.security.CurrentUser.Role.MANAGER, com.pair.global.security.CurrentUser.Role.PROCTOR)")
    List<Long> findActiveSupervisorIds(@Param("companyId") Long companyId);

    /** 서버 상태 알림을 받을 관리자(탈퇴하지 않은 ADMIN) */
    @Query("select a.id from AuthAccount a where a.deletedAt is null and a.memberStatus = 'ACTIVE' "
            + "and a.role = com.pair.global.security.CurrentUser.Role.ADMIN")
    List<Long> findActiveAdminIds();

    /** 관리자 통계: 탈퇴하지 않은 계정 수를 역할별로 */
    @SuppressWarnings("unused") // 스프링 데이터가 구현하는 조회 결과 인터페이스
    interface RoleCount {
        com.pair.global.security.CurrentUser.Role getRole();
        long getCount();
    }

    @org.springframework.data.jpa.repository.Query("select a.role as role, count(a) as count from AuthAccount a where a.memberStatus <> 'WITHDRAWN' group by a.role")
    java.util.List<RoleCount> countActiveByRole();

    /** 관리자 통계: 기간 안에 가입한 일반 회원 수 */
    @org.springframework.data.jpa.repository.Query("""
            select count(a) from AuthAccount a
            where a.role = com.pair.global.security.CurrentUser.Role.USER and a.createdAt >= :from and a.createdAt < :to
            """)
    long countNewUsersBetween(@org.springframework.data.repository.query.Param("from") java.time.Instant from, @org.springframework.data.repository.query.Param("to") java.time.Instant to);

    /** 관리자 통계: 기간 안에 탈퇴한(회사 삭제로 정리된 멤버 포함) 계정 수 */
    @org.springframework.data.jpa.repository.Query("select count(a) from AuthAccount a where a.memberStatus = 'WITHDRAWN' and a.deletedAt >= :from and a.deletedAt < :to")
    long countWithdrawnBetween(@org.springframework.data.repository.query.Param("from") java.time.Instant from, @org.springframework.data.repository.query.Param("to") java.time.Instant to);

    /** 관리자 회원 목록: 탈퇴하지 않은 계정을 역할·이름/이메일 검색으로 거르고 최근 가입 순으로 */
    @org.springframework.data.jpa.repository.Query(value = """
            select a from AuthAccount a
            where a.memberStatus <> 'WITHDRAWN' and a.role in :roles
              and (lower(a.name) like :pattern or lower(a.email) like :pattern)
            order by a.createdAt desc, a.id desc
            """,
            countQuery = """
            select count(a) from AuthAccount a
            where a.memberStatus <> 'WITHDRAWN' and a.role in :roles
              and (lower(a.name) like :pattern or lower(a.email) like :pattern)
            """)
    org.springframework.data.domain.Page<AuthAccount> searchMembers(
            @org.springframework.data.repository.query.Param("roles") java.util.Collection<com.pair.global.security.CurrentUser.Role> roles,
            @org.springframework.data.repository.query.Param("pattern") String pattern, org.springframework.data.domain.Pageable pageable);
}
