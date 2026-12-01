package com.pair.global.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pair.global.error.ForbiddenException;
import org.junit.jupiter.api.Test;

class CurrentUserTest {

    @Test
    void 관리자는_통과한다() {
        assertThatCode(() -> new CurrentUser(1L, CurrentUser.Role.ADMIN, null).requireAdmin()).doesNotThrowAnyException();
    }

    @Test
    void 관리자가_아니면_403_예외() {
        assertThatThrownBy(() -> new CurrentUser(2L, CurrentUser.Role.USER, null).requireAdmin())
                .isInstanceOf(ForbiddenException.class).hasMessage("관리자 권한이 필요합니다.");
        assertThatThrownBy(() -> new CurrentUser(3L, CurrentUser.Role.MANAGER, 9L).requireAdmin()).isInstanceOf(ForbiddenException.class);
    }
}
