package com.pair.domain.exam.service;

import com.pair.domain.exam.exception.ExamSessionNotFoundException;
import com.pair.global.error.BadRequestException;
import com.pair.global.error.NotFoundException;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import com.pair.domain.company.repository.CompanyRepository;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.global.security.CurrentUser;
import com.pair.global.security.CurrentUser.Role;
import com.pair.global.error.ForbiddenException;

/**
 * 기업 콘솔 권한 확인 (회사 분리).
 * MANAGER: 자기 회사 회차를 만들고 고치고 결과를 본다. PROCTOR: 자기 회사 회차의 감독(이벤트·사진·판정)만. ADMIN: 모든 회사 회차를 관리한다.
 * 다른 회사의 회차는 있는지조차 알리지 않도록 404 로 막는다.
 */
@Component
@RequiredArgsConstructor
public class ConsoleAccessService {

    private final ExamSessionRepository sessions;
    private final CompanyRepository companies;

    /** 회차 생성은 회사 매니저만 가능 */
    public void requireSessionCreation(CurrentUser user) {
        if (user.role() != Role.MANAGER) throw new ForbiddenException("회차 생성 권한이 없습니다.");
    }

    /** 회차 고치기·대상자·결과 */
    public void requireManager(CurrentUser user) {
        if (user.role() != Role.MANAGER && user.role() != Role.ADMIN) throw new ForbiddenException("회차 관리 권한이 없습니다.");
    }

    /** 회차 보기·감독 */
    public void requireConsole(CurrentUser user) {
        if (user.role() == Role.USER) throw new ForbiddenException("기업 콘솔 권한이 없습니다.");
    }

    /** 이 회차가 내 회사 것인지 (관리자는 통과) */
    public void requireSession(CurrentUser user, Long sessionId) {
        requireConsole(user);
        Long company = sessions.findCompanyIdById(sessionId).orElseThrow(() -> new ExamSessionNotFoundException(sessionId));
        if (!user.belongsTo(company)) throw new ExamSessionNotFoundException(sessionId);
    }

    /** 요청에 적힌 회사 대신 로그인한 회사로. 관리자만 회사를 골라 넣을 수 있다 */
    public Long companyFor(CurrentUser user, Long requested) {
        if (user.isAdmin()) {
            if (requested == null) throw new BadRequestException("관리자는 companyId 를 넣어야 합니다.");
            // 삭제한 회사에는 회차를 새로 만들거나 옮기지 않는다
            if (companies.findById(requested).filter(c -> !c.isDeleted()).isEmpty()) {
                throw new NotFoundException("COMPANY_NOT_FOUND", "회사를 찾을 수 없습니다: " + requested);
            }
            return requested;
        }
        return user.companyId();
    }
}
