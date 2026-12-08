package com.pair.domain.scoring.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.pair.domain.task.dto.DocumentChunkDto;
import com.pair.domain.task.dto.MaterialFileDto;
import com.pair.domain.task.repository.MemoryDocumentChunkRepository;
import com.pair.infra.ai.EmbeddingClient;

class ReferenceDocServiceTest {

    /** 가짜 임베딩: "가격"이 들어가면 (1,0), 아니면 (0,1). 부른 글 목록을 기록한다. */
    static class FakeEmbeddings extends EmbeddingClient {
        final List<List<String>> calls = new ArrayList<>();
        FakeEmbeddings() { super(null, "text-embedding-3-small"); }
        @Override public Result embed(List<String> texts) {
            calls.add(new ArrayList<>(texts));
            List<float[]> out = new ArrayList<>();
            for (String t : texts) out.add(t.contains("가격") ? new float[]{1, 0} : new float[]{0, 1});
            return new Result(out, texts.size());
        }
    }

    static final String PAGES = "--- 1쪽 ---\n다른 이야기 1\n--- 2쪽 ---\n다른 이야기 2\n--- 3쪽 ---\n가격 이야기\n--- 4쪽 ---\n다른 이야기 4\n";
    static final String QUERY = "가격은 5,900원이다.";

    FakeEmbeddings fake = new FakeEmbeddings();
    MemoryDocumentChunkRepository store = new MemoryDocumentChunkRepository();
    ReferenceDocService service = new ReferenceDocService(fake, store);

    static List<MaterialFileDto> one(String text) {
        return List.of(new MaterialFileDto(10, "자료/긴문서.txt", text));
    }

    @Test
    void splitsByPageMarker() {
        var chunks = ReferenceDocService.split("자료/a.txt", "--- 1쪽 ---\n첫 쪽\n--- 2쪽 ---\n둘째 쪽\n");
        assertEquals(2, chunks.size());
        assertEquals("2쪽", chunks.get(1).label());
    }

    @Test
    void splitsByHeadingWithoutPageMarker() {
        var chunks = ReferenceDocService.split("자료/a.md", "# 제목\n## 1. 설문\n내용\n## 2. 참고\n내용");
        assertEquals(3, chunks.size());
    }

    @Test
    void queriesAreSentencesWithNumbers() {
        var q = ReferenceDocService.queries("# 기획안\n결론은 조건부 출시다.\n베이직 이탈률은 7.9%로 가장 높다. 숫자 없는 문장이다.");
        assertEquals(List.of("베이직 이탈률은 7.9%로 가장 높다."), q);
    }

    @Test
    void fullModeKeepsEverything() {
        var s = service.build(one("--- 1쪽 ---\n가격 이야기\n--- 2쪽 ---\n콘텐츠 이야기"), "가격이 9,900원이다.", false);
        assertEquals("full", s.mode());
        assertTrue(s.text().contains("콘텐츠 이야기"));
        assertTrue(fake.calls.isEmpty());
    }

    @Test
    void ragModeKeepsCsvWholeAndPicksNearestPages() {
        var m = List.of(new MaterialFileDto(9, "자료/표.csv", "월,가입자\n10월,100"),
                new MaterialFileDto(10, "자료/긴문서.txt", PAGES + "--- 5쪽 ---\n다른 이야기 5\n"));
        var s = service.build(m, QUERY, true);
        assertEquals("rag", s.mode());
        assertTrue(s.text().contains("10월,100"), "CSV 는 통째로");
        assertTrue(s.text().contains("가격 이야기"), "가장 가까운 쪽은 들어감");
        assertEquals(1 + ReferenceDocService.TOP_K, s.chunksUsed());
        assertEquals(6, s.chunksTotal());
    }

    @Test
    void firstCallFillsChunksThenSecondCallEmbedsOnlyTheQuery() {
        var first = service.build(one(PAGES), QUERY, true);
        assertEquals("filled", first.chunkSource());
        assertEquals(4, first.chunkEmbedTokens());
        assertEquals(1, first.queryEmbedTokens());
        assertEquals(5, first.embedTokens());
        assertEquals(2, fake.calls.size()); // 조각 4개, 검색 문장 1개

        fake.calls.clear();
        var second = service.build(one(PAGES), QUERY, true);
        assertEquals("db", second.chunkSource());
        assertEquals(0, second.chunkEmbedTokens());
        assertEquals(List.of(List.of(QUERY)), fake.calls);
        assertEquals(first.text(), second.text(), "저장분으로 골라도 결과가 같다");
    }

    @Test
    void changedPageEmbedsOnlyThatChunk() {
        service.build(one(PAGES), QUERY, true);
        fake.calls.clear();
        var s = service.build(one(PAGES.replace("다른 이야기 2", "새로 쓴 이야기 2")), QUERY, true);
        assertEquals("filled", s.chunkSource());
        assertEquals(List.of(List.of("\n새로 쓴 이야기 2\n"), List.of(QUERY)), fake.calls);
        assertEquals(1, s.chunkEmbedTokens());
    }

    @Test
    void differentModelEmbedsEverythingAgain() {
        service.build(one(PAGES), QUERY, true);
        var rows = store.find(List.of(10L), true).get(10L).stream()
                .map(c -> new DocumentChunkDto(c.fileId(), c.chunkNo(), c.label(), c.pageNo(), c.content(), c.contentHash(),
                        "old-model", null, c.embedding())).toList();
        store.replace(10L, rows);
        fake.calls.clear();
        var s = service.build(one(PAGES), QUERY, true);
        assertEquals("filled", s.chunkSource());
        assertEquals(4, s.chunkEmbedTokens());
        assertEquals("text-embedding-3-small", store.find(List.of(10L), false).get(10L).getFirst().embeddingModel());
    }

    @Test
    void embeddingFailureFallsBackToWholeMaterials() {
        EmbeddingClient broken = new EmbeddingClient(null, "text-embedding-3-small") {
            @Override public Result embed(List<String> texts) { throw new IllegalStateException("embedding down"); }
        };
        var s = new ReferenceDocService(broken, store).build(one(PAGES), QUERY, true);
        assertEquals("full", s.mode());
        assertEquals("fallback", s.chunkSource());
        assertTrue(s.text().contains("다른 이야기 4"));
        assertTrue(s.text().contains("가격 이야기"));
        assertEquals(0, s.chunksUsed());
    }

    @Test
    void longPageSplitsKeepingPageNumber() {
        String para = "가".repeat(1200);
        String text = "--- 1쪽 ---\n짧은 쪽\n--- 3쪽 ---\n" + para + "\n\n" + para + "\n\n" + para + "\n";
        var chunks = ReferenceDocService.split("자료/a.txt", text);
        assertEquals(List.of("1쪽", "3쪽", "3쪽-2"), chunks.stream().map(ReferenceDocService.Chunk::label).toList());
        assertTrue(chunks.stream().allMatch(c -> c.text().length() <= ReferenceDocService.MAX_CHUNK_CHARS));
        assertTrue(chunks.stream().allMatch(c -> c.label().length() <= 30));
    }

    @Test
    void headinglessLongTextSplitsAndHardCutsLongParagraph() {
        String text = "나".repeat(7000) + "\n\n끝 문단";
        var chunks = ReferenceDocService.split("자료/a.md", text);
        assertEquals(List.of("부분 1", "부분 1-2", "부분 1-3", "부분 1-4"), chunks.stream().map(ReferenceDocService.Chunk::label).toList());
        assertTrue(chunks.stream().allMatch(c -> c.text().length() <= ReferenceDocService.MAX_CHUNK_CHARS));
        assertEquals("끝 문단", chunks.getLast().text());
    }

    @Test
    void subChunkLabelsStoreThePageNumber() {
        String para = "가".repeat(2000);
        service.prepare(one("--- 7쪽 ---\n" + para + "\n\n" + para + "\n"));
        var rows = store.find(List.of(10L), false).get(10L);
        assertEquals(2, rows.size());
        assertEquals(7, rows.get(0).pageNo());
        assertEquals(7, rows.get(1).pageNo());
    }

    @Test
    void prepareFillsWithoutQuery() {
        var p = service.prepare(one(PAGES));
        assertEquals("filled", p.source());
        assertEquals(4, p.entries().size());
        assertEquals(4, store.find(List.of(10L), false).get(10L).size());
        assertEquals("db", service.prepare(one(PAGES)).source());
    }
}
