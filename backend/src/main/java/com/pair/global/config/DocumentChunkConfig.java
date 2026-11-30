package com.pair.global.config;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.task.repository.DocumentChunkRepository;
import com.pair.domain.task.repository.MemoryDocumentChunkRepository;
import com.pair.domain.task.repository.PgDocumentChunkRepository;

/** 자료 조각 저장소: DB 가 PostgreSQL(pgvector)이면 DB 에, 아니면(H2 테스트) 메모리에 둔다. */
@Configuration
public class DocumentChunkConfig {

    @Bean
    public DocumentChunkRepository documentChunkRepository(DataSource dataSource, JdbcTemplate jdbc, TransactionTemplate tx)
            throws SQLException {
        try (Connection con = dataSource.getConnection()) {
            if ("PostgreSQL".equalsIgnoreCase(con.getMetaData().getDatabaseProductName())) {
                return new PgDocumentChunkRepository(jdbc, tx);
            }
        }
        return new MemoryDocumentChunkRepository();
    }
}
