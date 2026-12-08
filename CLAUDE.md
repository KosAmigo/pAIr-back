# pAIr-back Rules

## Git
- Before starting: `git status` must be clean (otherwise ask the user), then `git fetch` and `git pull`.
- Branch from the latest `develop`: `feat|fix|refactor|docs|test|chore/<short-english-name>`. No PRs.
- When done, merge into develop yourself: push your branch, check its CI is green (`gh run list --branch <branch>`), then `git switch develop && git pull && git merge --no-ff <branch> && ./gradlew build && git push`. If the build or CI fails, don't merge or push. Locally `build` runs only fast tests; CI (GitHub Actions) runs all tests on every push to any branch. If develop CI goes red, fix it right away.
- No direct commits on `develop` (merge commits only). Never touch `main`. Never rebase or force-push pushed commits; update a branch with `git merge origin/develop`.
- Commit/push only when the user asks. Message: `type: 한국어 요약` + a blank line + 2–4 bullets. No Co-Authored-By.
- Never commit `.env`, `pilot-data/`, build output or secrets.

## Package structure (MUST)
Enforced by `global/config/PackageRulesConfig`: a violation fails `./gradlew classes`/`build`, so IntelliJ ▶ fails before running (keep IntelliJ's default "Build and run using: Gradle"), and it also stops `PairApplication` at startup. Never weaken the check: don't edit `PackageRulesConfig` to pass, and don't set `PACKAGE_RULES_ENABLED=false` (production only). If a class fits no rule, ask the user. Background: pAIr-docs `설계/백엔드_패키지_구조.md`.

```
com.pair
├─ PairApplication
├─ global/   config/ error/ security/
├─ infra/    ai/ sandbox/ storage/ payment/ mail/ xlsx/
└─ domain/<feature>/   controller/ service/ dto/ repository/ entity/ exception/
```
- Only these folders. No classes directly in `domain/<feature>/`, no empty folders. A new `domain/<feature>/` is fine; new folders under `global/` or `infra/` need a team decision.
- Folder name = class suffix, for EVERY class in the folder with no exceptions (interfaces, helpers, schedulers too):

| Folder | Class name |
| --- | --- |
| `controller/` | `XxxController` |
| `service/` | `XxxService` |
| `dto/` | `XxxRequest` / `XxxResponse` for API, `XxxDto` for other data |
| `repository/` | `XxxRepository` (Xxx = what it stores, without `Dto`) |
| `entity/` | plain noun (no `Record`/`Entity`), always `@Table(name = ...)`; entity enums too |
| `exception/` | `XxxException` |
| `global/config/` | `XxxConfig` / `XxxProperties` |
| `global/error/` | `XxxException` / `XxxExceptionHandler` |

- Has logic → `service/`. Data only → `dto/`. One type per file.
- Used by one feature → that feature's folder. Shared exceptions → `global/error/`. External-call failures → `infra/<area>/`. Interceptors/resolvers → `global/security/`. Config/properties → `global/config/`.
- Name = singular noun + suffix (`EditProposalService`, not `EditProposals`). An entity keeps the plain name; clashing data gets `Dto` (`Attempt` vs `AttemptStateDto`).
- Renames must not change `@Table` names or JSON field names.
- Tests mirror the main package. Name: `<TargetClass or scenario>Test`; multi-layer: `XxxIntegrationTest`.

## Code
- Java 21, Spring Boot. API requests and responses use `dto/` types.
- Put transactions on service methods. Watch for N+1 queries.
- AI model calls go through `infra/ai/ModelClient` (`json(...)` for structured output, `text(...)` for plain text). Pass the model name, prompt, max tokens and effort; it picks the vendor from the name (`claude-*` → Anthropic, `gpt-*` → OpenAI) and returns token counts. Keep model names in settings, not code, so switching models is a config change. Don't add new per-vendor clients or call Spring AI chat models directly. Exceptions: streaming (`AssistantClient`) and the OpenAI Batch API (`BatchClient`). Need a new vendor or call type? Extend `ModelClient`.

### Errors
- Expected business errors (the user can see the message) are thrown from the `global/error` `BusinessException` tree: `BadRequestException` (400), `NotFoundException` (404), `UnauthorizedException`, `ForbiddenException`, `ConflictException`, `TooManyRequestsException`, or `CodedException` (own status). `ApiExceptionHandler` turns them into `{"message","code"}` (+ `Retry-After` when known).
- A domain gives names to its errors in `domain/<f>/exception/`: "not found" = `XxxNotFoundException extends NotFoundException` (code `TASK_NOT_FOUND`), a broken business rule = a named subclass (`ExamAlreadyStartedException extends ConflictException`). A plain input-format error may use `new BadRequestException("message")`. `code` is UPPER_SNAKE; never rename a code the frontend branches on.
- Internal invariant violations (missing config, serialization failure, unreachable branch) stay JDK exceptions (`IllegalStateException`); they are not business errors. `ApiExceptionHandler` turns every JDK exception (`IllegalArgumentException`, `IllegalStateException`, `NoSuchElementException` too) into a 500 with a generic message and an `errorId` (details only in the log), so a JDK exception that a user can trigger shows up as a server error. Anything a user's input, permission or state can cause must be a `BusinessException`, also in `infra/` and `global/` (e.g. `XlsxFormatException`, `SandboxInputException`); `ExceptionRulesTest` counts only `domain/**/controller|service`, so check those other folders yourself.
- Do not add `throw new IllegalArgumentException/IllegalStateException/NoSuchElementException` or bare `.orElseThrow()` in `domain/**/controller|service`. `ExceptionRulesTest` counts them per file against `src/test/resources/exception-baseline.txt` (fails when it grows, and when it shrinks without the baseline). Regenerate after removing some: `UPDATE_EXCEPTION_BASELINE=true ./gradlew cleanTest test --tests '*ExceptionRulesTest'` (PowerShell: `$env:UPDATE_EXCEPTION_BASELINE='true'`); if the baseline file conflicts in a merge, take either side and regenerate it.

### Code hygiene
Rules for IntelliJ warnings. The shared profile is `backend/qodana-profile.xml` (import it in IntelliJ: Settings > Inspections > Import Profile; `.idea` is not committed); CI Qodana reports new warnings.
- Leave no unused import, parameter, field or method in code you changed. When you remove a feature, remove its callers and test helpers too.
- Before writing a new helper, look for an existing one that does the same job (start with the same feature's `service/`) and use it.
- Don't write the same code (more than 3 lines) twice; extract it into a method the second time.
- No parameter that always gets the same value. No defensive code for cases that cannot happen (always-true/false conditions).
- Always pass a `RoundingMode` to `BigDecimal` `divide`/`setScale`. Divide by 100 with `movePointLeft(2)`.
- Check values that may be null (`peekFirst`, `Map.get`, external responses) before use. Never call `Optional.get()` without a check.
- Close resources with try-with-resources. No `System.out` or `printStackTrace` in production code; use a logger.
- Use Java 21 style: `getFirst()`/`getLast()`, `isEmpty()`, method references, `<>`.
- Logging: `@Slf4j`.
- Constructor injection: `private final` fields + `@RequiredArgsConstructor` (keep a hand-written constructor only when it does more than assign). Field `@Autowired` fails the build (see the table below).
- Entities: `@Getter` + `@NoArgsConstructor(access = PROTECTED)` only; never `@Data`/`@Setter`/`@EqualsAndHashCode`/`@ToString` on entities.
- Don't call a `@Transactional` method from the same class (the transaction won't apply).
- Before you finish, changed files must have no new warnings under the shared profile.

### Rule ↔ what enforces it
A rule that nothing enforces is only advice. When a mistake repeats, enforce it at the highest level that works (structure → types → check → test) and put the rule here. Checks that scan sources keep an allow-list of old violations and fail only on new ones; an error message names what to do instead.

| Rule | Enforced by |
| --- | --- |
| Package folders and class-name suffixes | `PackageRulesConfig` (build, startup, `ArchitectureTest`) |
| Spring-context tests carry `@Tag("slow")` | `ArchitectureTest` |
| `@Scheduled` jobs carry `@SchedulerLock` (per-server jobs go in `PER_SERVER_JOBS` with a reason) | `ArchitectureTest` |
| Flyway file name `V<n>__snake.sql`, unique number | `MigrationFilesTest` |
| No duplicate import line | `SourceHygieneTest` |
| No field `@Autowired` (constructor injection) | `SourceHygieneTest` |
| No unused import | `SourceHygieneTest` |
| Call-limit windows (login, IP, chat, run) live only in `global/security/RateCounter` (Redis in prod; no new `peekFirst()` copies) | `SourceHygieneTest` |
| No new JDK exception throw / bare `orElseThrow()` in `domain/**/controller\|service` (per-file baseline) | `ExceptionRulesTest` |
| No batch ids (`g33`) in comments; history lives in commit messages | `CommentRulesTest` |
| Unused code (except imports), duplicate code, null/`Optional` checks, `RoundingMode`, `@Transactional` self-call | Qodana report in CI only (not enforced; Error Prone/NullAway proposed, would affect every build) |
| Everything else in this file | judgment, no check |

## DB migrations (Flyway) (MUST)
Summary for people: pAIr-docs `설계/DB_마이그레이션_규칙.md`.

Old code always runs on the new schema for a while: the auto-rollback image after a failed deploy, and teammates' local servers on older branches (local servers share the RDS and apply migrations on startup). JPA uses `ddl-auto: validate`, so an entity column missing from the DB stops the server. Rule: **right after a migration, the schema must work with both the previous code and the new code.**
- Safe in one migration: new table, new column that is nullable or has a default, new index, adding a value to a CHECK, filling data.
- Never in one step. Split into separate deploys (each step reaches develop → main → production before the next):
  - Drop column: (1) code stops reading/writing it, and `DROP NOT NULL` if it has no default → (2) `DROP COLUMN`.
  - Add NOT NULL: (1) add nullable column, code always writes it, backfill old rows → (2) `SET NOT NULL`.
  - Rename column: (1) add the new column, write both, read new with fallback to old, backfill, `DROP NOT NULL` on old → (2) code uses only the new column → (3) `DROP COLUMN` old. Never merge (2) and (3).
  - Remove a CHECK value: (1) code stops using it, update old rows → (2) recreate the CHECK without it.
  - Don't rename tables or narrow a column type in place (copy to a new table/column as in rename). No DOWN migrations; fix with a new migration.
- At the top of a step-1 migration, write a comment naming the next step (e.g. `-- 2차: V?? 에서 category DROP 예정`). If a change needs splitting, tell the user before writing it.
- Number = highest on develop + 1; check again right before merging into develop. A lower number must reach develop before a higher one, or Flyway marks it `ignored` and every server fails validation. Never edit or renumber a migration that RDS already has.
- Before running a branch with a new migration against the RDS, apply V1..latest on a fresh Docker `pgvector/pgvector:pg16` and pass `*PostgresTest`, then push it, so the RDS never gets a migration that isn't in git. H2 tests don't run Flyway, so they don't check migrations.
- Big tables (`chat_turns`, `proctor_events`, …): a plain `CREATE INDEX` blocks writes. Ask the user before adding one.

## Tests (keep the build fast)
Summary for people: pAIr-docs `설계/백엔드_테스트와_빌드.md`.
- Spring integration tests extend a shared base in `global/config`: `ExamIntegrationTest` (dev header auth) or `BearerIntegrationTest` (Bearer token auth). They share one Spring context, so don't add `@MockitoBean`, `@DynamicPropertySource`, `@TestPropertySource`, `properties=` or `@ActiveProfiles` to a subclass: any difference starts a new context and slows every build. Set per-test mock behaviour with `when(...)` in `@BeforeEach`.
- Need a mock bean or property the bases don't have? Add it to the base only if most tests can share it; otherwise ask the user first.
- Shared contexts share the H2 data. Don't depend on rows other tests left (e.g. counting all tasks); clean or filter your own data.
- Tag slow tests `@Tag("slow")`: Spring contexts (the bases already have it), real JVM/code runs, anything over ~10s.
- Don't change `src/test/resources/spring.properties` (context cache 64: closing a context drops the shared H2 tables) or the test memory/fork settings in `build.gradle` without asking.

## API spec (Swagger)
- springdoc: UI `/swagger-ui.html`, spec `/v3/api-docs`. Every controller has `@Tag` and every public handler `@Operation(summary = ...)` (Korean). `/internal/**` is excluded (`springdoc.paths-to-exclude`). Groups live in `global/config/OpenApiConfig`; a new URL prefix needs a group there.
- On/off: `PAIR_SWAGGER_ENABLED` (default true locally, `false` in `docker-compose.prod.yml`). Auth interceptors only cover `/api/**`, so the spec paths stay open; don't widen them.
- Export openapi.json: `./gradlew test --tests '*OpenApiIntegrationTest' -PopenapiOut=build/openapi/openapi.json` (run from `backend/`).

## Finishing a task
- Add tests for new or changed business logic.
- Run `./gradlew build` before merging and report changed files and results briefly. Locally it skips `@Tag("slow")` (about 1 min); CI runs everything. To run all tests locally: `./gradlew fullTest` (about 5 min), or IntelliJ's shared run configs in `.run/` (빠른 빌드 / 전체 테스트 / 서버 실행). Running one slow test directly (IntelliJ ▶ or `--tests`) still runs it.
- Read only the files the task needs. Don't add docs or extra agents unless needed. Ask before large refactors.
