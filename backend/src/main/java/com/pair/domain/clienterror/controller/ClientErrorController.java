package com.pair.domain.clienterror.controller;

import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.clienterror.dto.ClientErrorRequest;
import com.pair.domain.clienterror.service.ClientErrorService;
import com.pair.global.security.ClientIpResolver;

import jakarta.servlet.http.HttpServletRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/** 브라우저에서 잡은 오류를 받는다. 로그인 없이 부를 수 있고, 받으면 204 만 돌려준다(프런트는 응답을 보지 않는다). */
@Tag(name = "클라이언트 오류", description = "브라우저에서 잡은 오류 수집")
@RestController
@RequestMapping("/api/client-errors")
@Validated
@RequiredArgsConstructor
public class ClientErrorController {

    private final ClientErrorService errors;
    private final ClientIpResolver clientIp;

    @Operation(summary = "브라우저 오류 보고(로그인 불필요)")
    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void report(@Valid @RequestBody ClientErrorRequest request, HttpServletRequest http) {
        errors.report(request, clientIp.resolve(http));
    }
}
