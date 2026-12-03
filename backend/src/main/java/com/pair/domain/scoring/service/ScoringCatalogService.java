package com.pair.domain.scoring.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.entity.PromptVersion;
import com.pair.domain.scoring.repository.PromptVersionRepository;
import com.pair.domain.scoring.entity.RubricCheck;
import com.pair.domain.scoring.repository.RubricCheckRepository;
import com.pair.domain.scoring.entity.RubricItem;
import com.pair.domain.scoring.repository.RubricItemRepository;

/**
 * 코드의 채점 기준(RubricService)을 DB 의 채점 기준 테이블에 맞춘다. 항목, 체크는 시작할 때 한 번 upsert 한다.
 * 프롬프트 버전은 PromptVersionStateRepository 가 DB 에 직접 저장하므로 여기서는 version_id 조회만 한다.
 */
@Slf4j
@Component
public class ScoringCatalogService {

    private static final int SYNC_ATTEMPTS = 3;

    private final RubricItemRepository items;
    private final RubricCheckRepository checks;
    private final PromptVersionRepository versions;
    private final TransactionTemplate tx;

    private Map<String, Long> checkIds;

    public ScoringCatalogService(RubricItemRepository items, RubricCheckRepository checks,
                          PromptVersionRepository versions,
                          PlatformTransactionManager txManager) {
        this.items = items;
        this.checks = checks;
        this.versions = versions;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        syncRubric();
    }

    /**
     * 서버(또는 같은 DB 를 쓰는 컨텍스트)가 여럿 동시에 뜨면 빈 DB 에 같은 행을 함께 넣다 한쪽이 중복 키로 실패한다.
     * 이때는 먼저 넣은 쪽의 행이 이미 커밋돼 있으므로 다시 읽어 고치면 된다.
     */
    public synchronized void syncRubric() {
        for (int attempt = 1; ; attempt++) {
            try {
                checkIds = syncOnce();
                return;
            } catch (DataIntegrityViolationException raced) {
                if (attempt >= SYNC_ATTEMPTS) throw raced;
                log.info("루브릭 동기화가 다른 서버와 겹쳐 다시 시도합니다 ({}/{})", attempt, SYNC_ATTEMPTS);
            }
        }
    }

    private Map<String, Long> syncOnce() {
        return tx.execute(status -> {
            for (int i = 0; i < RubricService.ITEMS.size(); i++) {
                RubricService.Item it = RubricService.ITEMS.get(i);
                RubricItem rec = items.findById(it.key()).orElse(null);
                if (rec == null) items.save(new RubricItem(it.key(), it.name(), it.max(), i));
                else rec.update(it.name(), it.max(), i);
            }
            items.flush();
            Map<String, Long> map = new HashMap<>();
            List<Check> all = new ArrayList<>(RubricService.CHECKS);
            all.addAll(AdditiveRubricService.all());
            for (Check c : all) {
                String track = c.track().name();
                RubricCheck rec = checks.findByCodeAndTrack(c.code(), track).orElse(null);
                if (rec == null) rec = new RubricCheck(c.item(), c.code(), track, c.method().name(), c.points(), c.label());
                else rec.update(c.item(), c.method().name(), c.points(), c.label());
                map.put(RubricService.key(c), checks.save(rec).getId());
            }
            return map;
        });
    }

    /** 아직 맞추지 않았으면 먼저 맞춘다. */
    public synchronized long checkId(String key) {
        if (checkIds == null) syncRubric();
        Long id = checkIds.get(key);
        if (id == null) throw new IllegalArgumentException("알 수 없는 체크: " + key);
        return id;
    }

    /** name(버전 id)으로 행 id 를 찾는다. */
    public long versionId(PromptVersionStateDto v) {
        return versions.findFirstByNameOrderByIdAsc(v.id()).map(PromptVersion::getId)
                .orElseThrow(() -> new IllegalStateException("DB 에 없는 프롬프트 버전입니다: " + v.id()));
    }
}
