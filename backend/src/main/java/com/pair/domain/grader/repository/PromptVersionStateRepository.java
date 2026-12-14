package com.pair.domain.grader.repository;

import com.pair.domain.grader.dto.PromptVersionStateDto;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.pair.domain.grader.exception.PromptVersionNotFoundException;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.scoring.service.RubricService;
import com.pair.global.error.BadRequestException;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.ScoringCatalogService;
import com.pair.domain.scoring.service.ScoringPromptService;
import com.pair.domain.scoring.entity.PromptCheckHint;
import com.pair.domain.scoring.repository.PromptCheckHintRepository;
import com.pair.domain.scoring.entity.PromptVersion;
import com.pair.domain.scoring.repository.PromptVersionRepository;

/**
 * - 버전 한 개 = prompt_versions 한 행. 한 번 저장한 버전은 고치지 않고 새 버전으로 저장한다.
 * - 실제 채점에 쓸 버전 = is_active 인 행 하나(활성 변경은 한 트랜잭션에서 기존 활성 끄기 → 새로 켜기).
 */
@Slf4j
@Component
public class PromptVersionStateRepository {

    public static final String DEFAULT_ID = "v3_가산식";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(ZoneId.of("Asia/Seoul"));
    private static final int TITLE_MAX = 100;

    private final PromptVersionRepository versions;
    private final PromptCheckHintRepository hints;
    private final ScoringCatalogService catalog;
    private final TransactionTemplate tx;

    public PromptVersionStateRepository(PromptVersionRepository versions, PromptCheckHintRepository hints,
                       ScoringCatalogService catalog, PlatformTransactionManager txManager) {
        this.versions = versions;
        this.hints = hints;
        this.catalog = catalog;
        this.tx = new TransactionTemplate(txManager);
    }

    public static PromptVersionStateDto builtin() {
        Map<String, PromptVersionStateDto.CheckPrompt> checks = new LinkedHashMap<>();
        for (RubricService.Check c : RubricService.CHECKS) checks.put(RubricService.key(c), new PromptVersionStateDto.CheckPrompt(c.judgeHint(), c.points()));
        return new PromptVersionStateDto(DEFAULT_ID, "기본 (가산식)", "가산식 채점의 코드 기본값(ScoringPromptService.ADDITIVE_JUDGE_SYSTEM 과 같은 글)",
                Instant.parse("2026-12-12T00:00:00Z"), null, ScoringPromptService.ADDITIVE_JUDGE_SYSTEM, checks);
    }

    /**
     * 내장 기본 버전(v3_가산식)이 없으면 넣는다. 활성이 없거나 활성이 옛 감점식 버전이면 기본(없으면 가장 오래된) 버전을 활성으로 한다.
     * 옛 감점식 버전(v2_기본 등)은 지난 채점 기록이 참조하므로 지우지 않는다.
     * LegacyPromptImportService 가져오기가 먼저 돈 뒤에 실행된다.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        ensureDefaults();
    }

    /**
     * 서버 두 대가 같은 DB 로 동시에 뜰 수 있다(블루그린). 둘 다 같은 기본 버전을 넣거나 서로 다른 행을 활성으로 올리려다
     * 한쪽이 유일 인덱스(활성 하나)에 걸리면, 그건 다른 서버가 먼저 끝낸 것이므로 다시 읽어 확인한다.
     * 서버 시작이 이 일 때문에 실패하면 안 되어서, 두 번째도 실패하면 기록만 남기고 넘어간다(활성이 없으면 active() 가 기본 버전을 쓴다).
     */
    public synchronized void ensureDefaults() {
        try {
            ensureOnce();
        } catch (DataAccessException e) {
            log.info("다른 서버가 먼저 기본 프롬프트 버전을 맞춘 것으로 보고 다시 확인합니다: {}", e.getMostSpecificCause().getMessage());
            try {
                ensureOnce();
            } catch (DataAccessException again) {
                log.warn("기본 프롬프트 버전 확인을 마치지 못했습니다(서버는 계속 시작합니다): {}", again.getMostSpecificCause().getMessage());
            }
        }
    }

    private void ensureOnce() {
        Map<String, Long> ids = checkIds();
        tx.executeWithoutResult(s -> {
            if (!versions.existsByName(DEFAULT_ID)) insertRow(builtin(), ids);
            List<PromptVersion> active = versions.findByActiveTrue();
            if (active.isEmpty() || ScoringPromptService.isLegacy(active.getFirst().getJudgeSystem())) {
                PromptVersion target = versions.findFirstByNameOrderByIdAsc(DEFAULT_ID)
                        .orElseGet(() -> versions.findAllByOrderByCreatedAtAscIdAsc().stream().findFirst().orElse(null));
                if (target != null) {
                    for (PromptVersion other : active) other.setActive(false);
                    versions.flush(); // 부분 유니크 인덱스(활성 하나)에 걸리지 않게 끄기를 먼저 반영
                    target.setActive(true);
                }
            }
        });
    }

    public List<PromptVersionStateDto> list() {
        List<PromptVersion> recs = versions.findAllByOrderByCreatedAtAscIdAsc();
        Map<Long, String> names = new HashMap<>();
        for (PromptVersion r : recs) names.put(r.getId(), r.getName());
        Map<Long, String> keyById = keyById();
        Map<Long, Map<Long, String>> hintsByVersion = new HashMap<>();
        for (PromptCheckHint h : hints.findAll()) {
            hintsByVersion.computeIfAbsent(h.getVersionId(), k -> new HashMap<>()).put(h.getCheckId(), h.getHint());
        }
        List<PromptVersionStateDto> out = new ArrayList<>();
        for (PromptVersion r : recs) {
            out.add(toVersion(r, names.get(r.getParentVersionId()), hintsByVersion.getOrDefault(r.getId(), Map.of()), keyById));
        }
        return out;
    }

    public PromptVersionStateDto get(String id) {
        PromptVersion r = versions.findFirstByNameOrderByIdAsc(id == null ? "" : id)
                .orElseThrow(() -> new PromptVersionNotFoundException(id));
        return toVersion(r);
    }

    /** id 는 "날짜-시각_이름", 같은 이름이 있으면 뒤에 -2, -3 을 붙인다. */
    public synchronized PromptVersionStateDto create(PromptVersionStateDto draft) {
        String name = clean(draft.name());
        if (name.isEmpty()) throw new BadRequestException("버전 이름을 입력하세요.");
        if (draft.judgeSystem() == null || draft.judgeSystem().isBlank()) throw new BadRequestException("공통 채점 규칙이 비어 있습니다.");
        Instant now = Instant.now();
        String base = STAMP.format(now) + "_" + name;
        String id = base;
        for (int i = 2; versions.existsByName(id); i++) id = base + "-" + i;
        Map<String, PromptVersionStateDto.CheckPrompt> checks = new LinkedHashMap<>();
        for (RubricService.Check c : RubricService.CHECKS) {
            String k = RubricService.key(c);
            PromptVersionStateDto.CheckPrompt p = draft.checks() == null ? null : draft.checks().get(k);
            int points = c.points();
            String hint = c.method() == RubricService.Method.JUDGE ? (p == null || p.hint() == null || p.hint().isBlank() ? c.judgeHint() : p.hint().trim()) : null;
            checks.put(k, new PromptVersionStateDto.CheckPrompt(hint, points));
        }
        String title = draft.name().trim();
        PromptVersionStateDto v = new PromptVersionStateDto(id, title.length() > TITLE_MAX ? title.substring(0, TITLE_MAX) : title,
                draft.note() == null ? "" : draft.note().trim(), now, draft.parent(), draft.judgeSystem().trim(), checks);
        insert(v);
        return get(id);
    }

    /** 활성 행이 없으면 기본 버전 id. */
    public String activeId() {
        List<PromptVersion> active = versions.findByActiveTrue();
        return active.isEmpty() ? DEFAULT_ID : active.getFirst().getName();
    }

    public PromptVersionStateDto active() {
        List<PromptVersion> active = versions.findByActiveTrue();
        if (!active.isEmpty()) return toVersion(active.getFirst());
        try {
            return get(DEFAULT_ID);
        } catch (PromptVersionNotFoundException e) {
            return builtin();
        }
    }

    /** 한 트랜잭션에서 기존 활성을 먼저 끄고 새로 켠다. */
    public synchronized void setActive(String id) {
        tx.executeWithoutResult(s -> {
            PromptVersion rec = versions.findFirstByNameOrderByIdAsc(id == null ? "" : id)
                    .orElseThrow(() -> new PromptVersionNotFoundException(id));
            for (PromptVersion other : versions.findByActiveTrue()) {
                if (!other.getId().equals(rec.getId())) other.setActive(false);
            }
            versions.flush(); // 부분 유니크 인덱스(활성 하나)에 걸리지 않게 끄기를 먼저 반영
            rec.setActive(true);
        });
    }

    public boolean exists(String id) {
        return versions.existsByName(id);
    }

    public boolean hasActive() {
        return !versions.findByActiveTrue().isEmpty();
    }

    /** 옛 파일 가져오기용: id, 생성 시각을 그대로 두고 DB 에 넣는다. */
    public synchronized void insert(PromptVersionStateDto v) {
        Map<String, Long> ids = checkIds();
        tx.executeWithoutResult(s -> insertRow(v, ids));
    }

    /** 활성은 건드리지 않는다. 트랜잭션 안에서 부른다. */
    private void insertRow(PromptVersionStateDto v, Map<String, Long> checkIds) {
        Long parentId = v.parent() == null ? null
                : versions.findFirstByNameOrderByIdAsc(v.parent()).map(PromptVersion::getId).orElse(null);
        String title = v.name() == null || v.name().isBlank() ? null
                : v.name().length() > TITLE_MAX ? v.name().substring(0, TITLE_MAX) : v.name();
        PromptVersion rec = versions.save(new PromptVersion(v.id(), title, v.note(), parentId,
                v.judgeSystem() == null ? "" : v.judgeSystem(), false, v.createdAt() == null ? Instant.now() : v.createdAt()));
        for (Check c : v.apply(RubricService.CHECKS)) {
            if (c.method() != RubricService.Method.JUDGE || c.judgeHint() == null || c.judgeHint().isBlank()) continue;
            hints.save(new PromptCheckHint(rec.getId(), checkIds.get(RubricService.key(c)), c.judgeHint()));
        }
    }

    private PromptVersionStateDto toVersion(PromptVersion r) {
        String parent = r.getParentVersionId() == null ? null
                : versions.findById(r.getParentVersionId()).map(PromptVersion::getName).orElse(null);
        Map<Long, String> hintByCheck = new HashMap<>();
        for (PromptCheckHint h : hints.findByVersionId(r.getId())) hintByCheck.put(h.getCheckId(), h.getHint());
        return toVersion(r, parent, hintByCheck, keyById());
    }

    /** 체크는 기준표 전체를 키 순서로 채우고, 판정 기준은 행에서, 배점은 기준표에서 가져온다. */
    private static PromptVersionStateDto toVersion(PromptVersion r, String parentName, Map<Long, String> hintByCheck,
                                           Map<Long, String> keyById) {
        Map<String, String> hintByKey = new HashMap<>();
        hintByCheck.forEach((checkId, hint) -> {
            String key = keyById.get(checkId);
            if (key != null) hintByKey.put(key, hint);
        });
        Map<String, PromptVersionStateDto.CheckPrompt> checks = new LinkedHashMap<>();
        for (Check c : RubricService.CHECKS) {
            String k = RubricService.key(c);
            checks.put(k, new PromptVersionStateDto.CheckPrompt(c.method() == RubricService.Method.JUDGE ? hintByKey.get(k) : null, c.points()));
        }
        String title = r.getTitle() == null || r.getTitle().isBlank() ? r.getName() : r.getTitle();
        return new PromptVersionStateDto(r.getName(), title, r.getNote(), r.getCreatedAt(), parentName, r.getJudgeSystem(), checks);
    }

    /** 트랜잭션 밖에서 부른다. 기준표가 DB 에 없으면 먼저 맞춘다. */
    private Map<String, Long> checkIds() {
        Map<String, Long> ids = new HashMap<>();
        for (Check c : RubricService.CHECKS) ids.put(RubricService.key(c), catalog.checkId(RubricService.key(c)));
        return ids;
    }

    private Map<Long, String> keyById() {
        Map<Long, String> out = new HashMap<>();
        checkIds().forEach((k, id) -> out.put(id, k));
        return out;
    }

    /** 한글·영문·숫자·-·_ 만 남기고 공백은 - 로. */
    public static String clean(String s) {
        if (s == null) return "";
        String t = s.trim().replaceAll("\\s+", "-").replaceAll("[^0-9A-Za-z가-힣_\\-]", "");
        return t.length() > 30 ? t.substring(0, 30) : t;
    }
}
