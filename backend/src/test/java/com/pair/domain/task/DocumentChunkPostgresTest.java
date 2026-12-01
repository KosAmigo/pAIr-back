package com.pair.domain.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.pair.domain.task.dto.DocumentChunkDto;
import com.pair.domain.task.repository.DocumentChunkRepository;
import com.pair.domain.task.repository.PgDocumentChunkRepository;

/**
 * 자료 조각 저장소(V42 document_chunks)를 운영과 같은 PostgreSQL + pgvector 에서 확인한다:
 * 마이그레이션 V1~V42 적용, 저장·읽기, 과제 파일로 거른 상위 k 검색(다른 파일 조각이 섞이지 않음), 덮어쓰기, 삭제.
 * 팀 공용 RDS 를 건드리지 않도록 PAIR_PG_TEST_URL 이 있을 때만 돌고, 빈 로컬 DB 에 마이그레이션을 새로 적용한다.
 *   docker run -d -p 55432:5432 -e POSTGRES_PASSWORD=verify -e POSTGRES_DB=pair pgvector/pgvector:pg16
 *   PAIR_PG_TEST_URL=jdbc:postgresql://localhost:55432/pair PAIR_PG_TEST_PASSWORD=verify sh gradlew test --tests '*DocumentChunkPostgresTest'
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PAIR_PG_TEST_URL", matches = ".+")
@Tag("slow")
class DocumentChunkPostgresTest {

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("pair.data-dir", () -> dataDir.toString());
        r.add("spring.datasource.url", () -> System.getenv("PAIR_PG_TEST_URL"));
        r.add("spring.datasource.username", () -> System.getenv().getOrDefault("PAIR_PG_TEST_USER", "postgres"));
        r.add("spring.datasource.password", () -> System.getenv("PAIR_PG_TEST_PASSWORD"));
        r.add("pair.exam.scheduler-enabled", () -> "false");
        r.add("pair.auth.jwt.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw=="); // 테스트용 임의 키
        r.add("pair.auth.withdrawn-email.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("spring.ai.openai.api-key", () -> "");
        r.add("spring.ai.anthropic.api-key", () -> "");
    }

    @Autowired DocumentChunkRepository chunks;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean JavaMailSender mail;

    long fileA, fileB;

    /** 1536차원 중 하나만 1 인 벡터. 서로 직각이라 가장 가까운 조각이 분명하다 */
    static float[] axis(int i) {
        float[] v = new float[1536];
        v[i] = 1;
        return v;
    }

    static List<DocumentChunkDto> rows(long fileId, int... axes) {
        List<DocumentChunkDto> out = new ArrayList<>();
        for (int i = 0; i < axes.length; i++) {
            out.add(new DocumentChunkDto(fileId, i, (i + 1) + "쪽", i + 1, "내용 " + fileId + "-" + i, "h".repeat(64),
                    "text-embedding-3-small", null, axis(axes[i])));
        }
        return out;
    }

    private void pickFiles() {
        List<Long> ids = jdbc.queryForList("select task_file_id from task_files order by task_file_id limit 2", Long.class);
        fileA = ids.get(0);
        fileB = ids.get(1);
    }

    @AfterEach
    void clean() {
        chunks.deleteByFiles(List.of(fileA, fileB));
    }

    @Test
    void 조각을_저장하고_과제_파일로_거른_상위_k를_찾는다() {
        pickFiles();
        assertThat(chunks).isInstanceOf(PgDocumentChunkRepository.class);
        // HNSW 인덱스는 만들지 않는다(기술검증 14번). 파일로 거르는 UNIQUE 인덱스만 있다
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'document_chunks'", String.class))
                .noneMatch(n -> n.contains("embedding"));

        chunks.replace(fileA, rows(fileA, 0, 1, 2, 3));
        chunks.replace(fileB, rows(fileB, 0, 5)); // B 의 0번은 A 의 0번과 같은 벡터

        var stored = chunks.find(List.of(fileA, fileB), true);
        assertThat(stored.get(fileA)).hasSize(4);
        assertThat(stored.get(fileA).get(2).embedding()).isEqualTo(axis(2));
        assertThat(stored.get(fileA).get(2).content()).isEqualTo("내용 " + fileA + "-2");
        assertThat(stored.get(fileA).get(2).pageNo()).isEqualTo(3);
        assertThat(chunks.find(List.of(fileA), false).get(fileA).getFirst().content()).isNull();

        // A 만 거르면 B 조각은 절대 안 나온다. 검색 문장마다 상위 3개
        var near = chunks.nearest(List.of(fileA), List.of(axis(1), axis(3)), 3);
        assertThat(near).hasSize(2);
        assertThat(near.get(0)).hasSize(3);
        assertThat(near.getFirst().getFirst().chunkNo()).isEqualTo(1);
        assertThat(near.get(1).getFirst().chunkNo()).isEqualTo(3);
        assertThat(near.stream().flatMap(List::stream)).allMatch(c -> c.fileId() == fileA);

        // B 만 거르면 B 에서만 나온다(조각이 2개뿐이라 2개)
        var onlyB = chunks.nearest(List.of(fileB), List.of(axis(0)), 3);
        assertThat(onlyB.getFirst()).extracting(DocumentChunkDto::fileId).containsOnly(fileB);
        assertThat(onlyB.getFirst()).hasSize(2);
        assertThat(onlyB.getFirst().getFirst().chunkNo()).isEqualTo(0);
    }

    @Test
    void 다시_저장하면_덮어쓰고_삭제하면_사라진다() {
        pickFiles();
        chunks.replace(fileA, rows(fileA, 0, 1, 2));
        chunks.replace(fileA, rows(fileA, 7));
        assertThat(chunks.find(List.of(fileA), false).get(fileA)).hasSize(1);

        chunks.deleteByFiles(List.of(fileA));
        assertThat(chunks.find(List.of(fileA), false)).isEmpty();
        assertThat(chunks.nearest(List.of(fileA), List.of(axis(7)), 3).getFirst()).isEmpty();
    }
}
