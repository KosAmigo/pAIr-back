package com.pair.domain.scoring.service;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import com.pair.domain.task.dto.MaterialFileDto;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.domain.task.service.TaskCatalogService;
import com.pair.global.config.PairProperties;

/**
 * 비개발 과제를 공개(OPEN)할 때 자료 조각 임베딩을 미리 DB 에 채운다. 그래야 첫 채점부터 제출 문장만 임베딩하면 된다.
 * 실패해도 공개에는 영향이 없다(경고만 남기고, 채점할 때 ReferenceDocService 가 다시 채운다).
 * 채점이 rag 를 쓰지 않을 과제(자료가 기준 이하이거나 설정이 full)는 채우지 않는다.
 */
@Service
public class TaskChunkIndexService {

    private static final Logger log = LoggerFactory.getLogger(TaskChunkIndexService.class);

    private final TaskCatalogService catalog;
    private final TaskDefRepository tasks;
    private final ReferenceDocService referenceDocs;
    private final PairProperties props;

    public TaskChunkIndexService(TaskCatalogService catalog, TaskDefRepository tasks, ReferenceDocService referenceDocs,
            PairProperties props) {
        this.catalog = catalog;
        this.tasks = tasks;
        this.referenceDocs = referenceDocs;
        this.props = props;
    }

    /** 별도 스레드에서 채운다. 공개 트랜잭션이 커밋된 뒤에 부른다 */
    @Async
    public void indexAsync(String taskCode) {
        try {
            index(taskCode);
        } catch (RuntimeException e) {
            log.warn("과제 {} 자료 조각을 미리 채우지 못했습니다(채점할 때 다시 채웁니다): {}", taskCode, e.toString());
        }
    }

    /** 채운 조각 수를 돌려준다(채우지 않았으면 0). 실패하면 예외 */
    public int index(String taskCode) {
        Task t = catalog.require(taskCode);
        String def = catalog.definitionCode(t);
        if (!tasks.has(def) || !"BIZ".equalsIgnoreCase(t.getTrack())) return 0;
        List<MaterialFileDto> all = tasks.materialFiles(def);
        Map<String, String> byPath = new TreeMap<>();
        all.forEach(f -> byPath.put(f.path(), f.text()));
        PairProperties.Judge jp = props.judge();
        String mode = jp == null ? "auto" : jp.referenceMode();
        int maxChars = jp == null ? PairProperties.Judge.DEFAULT_FULL_MAX_CHARS : jp.fullMaxChars();
        if (!ReferenceDocService.useRag(byPath, mode, maxChars)) return 0;
        List<MaterialFileDto> docs = all.stream().filter(f -> !f.path().toLowerCase().endsWith(".csv")).toList();
        ReferenceDocService.Prepared p = referenceDocs.prepare(docs);
        log.info("과제 {} 자료 조각 {}개 준비({}), 임베딩 토큰 {}", taskCode, p.entries().size(), p.source(), p.chunkEmbedTokens());
        return p.entries().size();
    }
}
