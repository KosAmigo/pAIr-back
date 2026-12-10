package com.pair.global.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * API 명세(Swagger UI) 설정. 전체 명세는 /v3/api-docs, 묶음별 명세는 /v3/api-docs/{묶음 이름}.
 * /internal/** (서버끼리 부르는 API)는 application.yml 의 springdoc.paths-to-exclude 로 명세에서 뺀다.
 * 켜고 끄는 값은 PAIR_SWAGGER_ENABLED (운영은 false).
 */
@Configuration
public class OpenApiConfig {

    private static final String BEARER = "bearerAuth";

    @Bean
    public OpenAPI pairOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("pAIr API")
                        .description("AI 활용 역량 진단 플랫폼 pAIr 백엔드 API 명세")
                        .version("v1"))
                .components(new Components().addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }

    @Bean
    public GroupedOpenApi authGroup() {
        return group("1-auth", "/api/auth/**", "/api/company-invites/**", "/api/company-inquiries/**");
    }

    @Bean
    public GroupedOpenApi attemptGroup() {
        return group("2-attempt", "/api/attempts/**", "/api/tasks/**", "/api/task-issues/**", "/api/checkpoints/**",
                "/api/credits/**", "/api/rankings/**", "/api/recommendations/**", "/api/notifications/**",
                "/api/client-errors/**");
    }

    @Bean
    public GroupedOpenApi entryGroup() {
        return group("3-entry", "/api/entry/**", "/api/time", "/api/announcements/**");
    }

    @Bean
    public GroupedOpenApi consoleGroup() {
        return group("4-console", "/api/console/**");
    }

    @Bean
    public GroupedOpenApi adminGroup() {
        return group("5-admin", "/api/admin/**", "/api/grader/**");
    }

    private static GroupedOpenApi group(String name, String... paths) {
        return GroupedOpenApi.builder().group(name).pathsToMatch(paths).build();
    }
}
