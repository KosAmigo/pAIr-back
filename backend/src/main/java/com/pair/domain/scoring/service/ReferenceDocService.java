package com.pair.domain.scoring.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import com.pair.domain.task.dto.DocumentChunkDto;
import com.pair.domain.task.dto.MaterialFileDto;
import com.pair.domain.task.repository.DocumentChunkRepository;
import com.pair.domain.task.repository.MemoryDocumentChunkRepository;
import com.pair.infra.ai.EmbeddingClient;

/**
 * 비개발 채점에 넣을 "제공 자료" 부분을 만든다.
 * full: 자료를 통째로. rag: 제출물에서 숫자가 들어간 문장마다 가까운 조각 3개를 찾아 그 조각만 넣는다.
 * 숫자 표(CSV)는 조각으로 나누면 행끼리 구분이 안 돼 검색이 부정확하므로 항상 통째로 넣는다(pAIr-docs 설계/erd/sample 실험).
 * 조각은 쪽 단위("--- N쪽 ---" 줄로 구분), 쪽 표시가 없으면 "## " 제목 단위다(pAIr-docs 기획/기술검증_보고서_정현.md 13번).
 * 조각 임베딩은 DB(document_chunks)에 한 번만 저장해 두고 재사용한다. 채점 때는 제출 문장만 임베딩한다.
 * 저장된 조각이 없거나 내용(해시)·모델이 다르면 그때 채운다(chunkSource = filled, 아니면 db).
 */
@Component
public class ReferenceDocService {

    private static final Logger log = LoggerFactory.getLogger(ReferenceDocService.class);

    static final int TOP_K = 3;
    static final int MAX_QUERIES = 40;
    private static final Pattern PAGE = Pattern.compile("(?m)^--- (\\d+)쪽 ---\\s*$");
    private static final Pattern HEADING = Pattern.compile("(?m)^(?=## )");
    private static final Pattern DIGIT = Pattern.compile("\\d");

    private final EmbeddingClient embeddings;
    private final DocumentChunkRepository chunkStore;

    public ReferenceDocService(EmbeddingClient embeddings, DocumentChunkRepository chunkStore) {
        this.embeddings = embeddings;
        this.chunkStore = chunkStore;
    }

    /**
     * 채점 프롬프트에 넣을 글과 기록용 수치. embedTokens 는 chunkEmbedTokens + queryEmbedTokens 합계.
     * chunkSource: db(저장분 그대로) | filled(이번에 채움) | none(조각 검색을 안 함).
     */
    public record Section(String text, String mode, int chars, int chunksUsed, int chunksTotal, long embedTokens,
            String chunkSource, long queryEmbedTokens, long chunkEmbedTokens, long embedMs, long searchMs) {}

    record Chunk(String path, String label, String text) {}

    /** 파일 안 순서(chunkNo)와 내용 해시가 붙은 조각 */
    record Entry(long fileId, int chunkNo, Chunk chunk, String hash) {}

    /** 조각을 DB 에 맞춰 둔 결과. searchRepo 는 검색에 쓸 저장소(DB 에 못 썼을 때는 이번 채점용 메모리 저장소) */
    public record Prepared(List<Entry> entries, String source, long chunkEmbedTokens, long embedMs,
            DocumentChunkRepository searchRepo) {}

    /**
     * 이번 채점에 rag 를 쓸지 정한다. mode: full | rag | auto(자료 전체 글자 수가 fullMaxChars 를 넘으면 rag).
     * 자료가 없으면 항상 full(빈 글).
     */
    public static boolean useRag(Map<String, String> materials, String mode, int fullMaxChars) {
        if (materials.isEmpty() || "full".equals(mode)) return false;
        if ("rag".equals(mode)) return true;
        return materials.values().stream().mapToLong(String::length).sum() > fullMaxChars;
    }

    public Section build(List<MaterialFileDto> materials, String submission, boolean rag) {
        if (!rag || materials.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            materials.forEach(f -> sb.append("## ").append(f.path()).append("\n```\n").append(f.text()).append("\n```\n"));
            return new Section(sb.toString(), "full", sb.length(), 0, 0, 0, "none", 0, 0, 0, 0);
        }
        List<Chunk> tables = new ArrayList<>();
        List<MaterialFileDto> docs = new ArrayList<>();
        for (MaterialFileDto f : materials) {
            if (f.path().toLowerCase().endsWith(".csv")) tables.add(new Chunk(f.path(), "표 전체", f.text()));
            else docs.add(f);
        }
        List<Entry> entries = entries(docs);
        List<String> queries = queries(submission);
        Set<String> picked = new LinkedHashSet<>();
        String source = "none";
        long chunkTokens = 0, queryTokens = 0, embedMs = 0, searchMs = 0;
        if (!entries.isEmpty() && !queries.isEmpty()) {
            Prepared p = ensure(entries);
            source = p.source();
            chunkTokens = p.chunkEmbedTokens();
            embedMs = p.embedMs();
            long t0 = System.nanoTime();
            EmbeddingClient.Result r = embeddings.embed(queries);
            embedMs += ms(t0);
            queryTokens = r.tokens();
            long t1 = System.nanoTime();
            List<Long> fileIds = entries.stream().map(Entry::fileId).distinct().toList();
            for (List<DocumentChunkDto> near : p.searchRepo().nearest(fileIds, r.vectors(), TOP_K)) {
                for (DocumentChunkDto c : near) picked.add(c.fileId() + ":" + c.chunkNo());
            }
            searchMs = ms(t1);
        }
        StringBuilder sb = new StringBuilder();
        for (Chunk t : tables) append(sb, t);
        int used = 0;
        for (Entry e : entries) { // 원래 순서대로
            if (picked.contains(e.fileId() + ":" + e.chunkNo())) {
                append(sb, e.chunk());
                used++;
            }
        }
        return new Section(sb.toString(), "rag", sb.length(), used + tables.size(), entries.size() + tables.size(),
                chunkTokens + queryTokens, source, queryTokens, chunkTokens, embedMs, searchMs);
    }

    /** 공개할 때 미리 채우기용: 이 자료 파일들(CSV 아님)의 조각을 DB 에 맞춰 둔다 */
    public Prepared prepare(List<MaterialFileDto> docs) {
        return ensure(entries(docs));
    }

    /** 저장된 조각이 지금 글과 같으면(개수·순서·해시·모델) 그대로 쓰고, 다르면 바뀐 파일만 다시 채운다. 같은 해시는 벡터를 재사용한다. */
    private Prepared ensure(List<Entry> entries) {
        if (entries.isEmpty()) return new Prepared(entries, "none", 0, 0, chunkStore);
        Map<Long, List<Entry>> byFile = new LinkedHashMap<>();
        for (Entry e : entries) byFile.computeIfAbsent(e.fileId(), k -> new ArrayList<>()).add(e);
        List<Long> ids = new ArrayList<>(byFile.keySet());
        Map<Long, List<DocumentChunkDto>> stored = chunkStore.find(ids, false);
        List<Long> stale = ids.stream().filter(id -> !matches(byFile.get(id), stored.get(id))).toList();
        if (stale.isEmpty()) return new Prepared(entries, "db", 0, 0, chunkStore);

        long t0 = System.nanoTime();
        Map<String, float[]> known = new LinkedHashMap<>(); // 해시 → 벡터(모델이 같은 저장분만)
        for (List<DocumentChunkDto> rows : chunkStore.find(stale, true).values()) {
            for (DocumentChunkDto c : rows) if (EmbeddingClient.MODEL.equals(c.embeddingModel())) known.putIfAbsent(c.contentHash(), c.embedding());
        }
        List<String> hashes = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (Long id : stale) {
            for (Entry e : byFile.get(id)) {
                if (!known.containsKey(e.hash()) && !hashes.contains(e.hash())) {
                    hashes.add(e.hash());
                    texts.add(e.chunk().text());
                }
            }
        }
        long tokens = 0;
        if (!texts.isEmpty()) {
            EmbeddingClient.Result r = embeddings.embed(texts);
            tokens = r.tokens();
            for (int i = 0; i < hashes.size(); i++) known.put(hashes.get(i), r.vectors().get(i));
        }
        Map<Long, List<DocumentChunkDto>> built = new LinkedHashMap<>();
        boolean saved = true;
        for (Long id : stale) {
            List<DocumentChunkDto> rows = new ArrayList<>();
            for (Entry e : byFile.get(id)) {
                rows.add(new DocumentChunkDto(id, e.chunkNo(), e.chunk().label(), pageNo(e.chunk().label()), e.chunk().text(),
                        e.hash(), EmbeddingClient.MODEL, null, known.get(e.hash())));
            }
            built.put(id, rows);
            try {
                chunkStore.replace(id, rows);
            } catch (DataAccessException ex) {
                // 동시에 같은 과제를 채우다 겹친 경우가 대부분이다. 이번 채점은 방금 계산한 벡터로 계속한다
                log.warn("자료 조각 {} 저장에 실패해 이번 채점만 메모리 벡터로 검색합니다: {}", id, ex.toString());
                saved = false;
            }
        }
        DocumentChunkRepository search = chunkStore;
        if (!saved) {
            MemoryDocumentChunkRepository mem = new MemoryDocumentChunkRepository();
            built.forEach(mem::replace);
            List<Long> fresh = ids.stream().filter(id -> !built.containsKey(id)).toList();
            chunkStore.find(fresh, true).forEach(mem::replace);
            search = mem;
        }
        return new Prepared(entries, "filled", tokens, ms(t0), search);
    }

    private static boolean matches(List<Entry> now, List<DocumentChunkDto> stored) {
        if (stored == null || stored.size() != now.size()) return false;
        for (int i = 0; i < now.size(); i++) {
            DocumentChunkDto s = stored.get(i);
            if (s.chunkNo() != now.get(i).chunkNo() || !now.get(i).hash().equals(s.contentHash())
                    || !EmbeddingClient.MODEL.equals(s.embeddingModel())) return false;
        }
        return true;
    }

    private static List<Entry> entries(List<MaterialFileDto> docs) {
        List<Entry> out = new ArrayList<>();
        for (MaterialFileDto f : docs) {
            List<Chunk> cs = split(f.path(), f.text());
            for (int i = 0; i < cs.size(); i++) out.add(new Entry(f.fileId(), i, cs.get(i), sha256(cs.get(i).text())));
        }
        return out;
    }

    private static Integer pageNo(String label) {
        return label.endsWith("쪽") ? Integer.valueOf(label.substring(0, label.length() - 1)) : null;
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static void append(StringBuilder sb, Chunk c) {
        sb.append("## ").append(c.path()).append(" (").append(c.label()).append(")\n```\n").append(c.text().strip()).append("\n```\n");
    }

    static List<Chunk> split(String path, String content) {
        List<Chunk> out = new ArrayList<>();
        Matcher m = PAGE.matcher(content);
        List<int[]> marks = new ArrayList<>();
        while (m.find()) marks.add(new int[]{m.start(), m.end(), Integer.parseInt(m.group(1))});
        if (!marks.isEmpty()) {
            for (int i = 0; i < marks.size(); i++) {
                int end = i + 1 < marks.size() ? marks.get(i + 1)[0] : content.length();
                String text = content.substring(marks.get(i)[1], end);
                if (!text.isBlank()) out.add(new Chunk(path, marks.get(i)[2] + "쪽", text));
            }
            return out;
        }
        String[] parts = HEADING.split(content);
        for (int i = 0; i < parts.length; i++) {
            if (!parts[i].isBlank()) out.add(new Chunk(path, "부분 " + (i + 1), parts[i]));
        }
        return out;
    }

    /** 제출물에서 숫자가 들어간 문장(줄·마침표 기준)을 검색 문장으로 쓴다. 없으면 제출물 앞부분 하나. */
    static List<String> queries(String submission) {
        List<String> out = new ArrayList<>();
        for (String s : submission.split("(?<=[.!?。])\\s+|\\n+")) {
            String t = s.replaceAll("^[#>*\\-|\\s]+", "").strip();
            if (t.length() >= 8 && DIGIT.matcher(t).find() && !out.contains(t)) out.add(t);
            if (out.size() >= MAX_QUERIES) break;
        }
        if (out.isEmpty() && !submission.isBlank()) out.add(submission.strip().substring(0, Math.min(1500, submission.strip().length())));
        return out;
    }
}
