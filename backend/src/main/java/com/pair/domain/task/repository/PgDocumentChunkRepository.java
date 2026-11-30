package com.pair.domain.task.repository;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.task.dto.DocumentChunkDto;

/**
 * PostgreSQL pgvector 구현. 과제 파일로 먼저 거른 뒤 정확 검색(<=>)을 한다. 벡터 인덱스는 없다(V42, 기술검증 14번).
 * 검색 문장이 여러 개여도 SQL 한 번으로 처리한다(문장마다 LATERAL 로 상위 k 개).
 */
public class PgDocumentChunkRepository implements DocumentChunkRepository {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public PgDocumentChunkRepository(JdbcTemplate jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    @Override
    public Map<Long, List<DocumentChunkDto>> find(List<Long> fileIds, boolean withVectors) {
        Map<Long, List<DocumentChunkDto>> out = new LinkedHashMap<>();
        if (fileIds.isEmpty()) return out;
        String sql = "select task_file_id, chunk_no, label, page_no, content_hash, embedding_model, token_count"
                + (withVectors ? ", content, embedding::text" : "")
                + " from document_chunks where task_file_id = any(?) order by task_file_id, chunk_no";
        jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement(sql);
            ps.setArray(1, longs(con, fileIds));
            return ps;
        }, rs -> {
            long fileId = rs.getLong(1);
            int page = rs.getInt(4);
            Integer pageNo = rs.wasNull() ? null : page;
            int tokens = rs.getInt(7);
            Integer tokenCount = rs.wasNull() ? null : tokens;
            out.computeIfAbsent(fileId, k -> new ArrayList<>()).add(new DocumentChunkDto(fileId, rs.getInt(2), rs.getString(3),
                    pageNo, withVectors ? rs.getString(8) : null, rs.getString(5).strip(), rs.getString(6), tokenCount,
                    withVectors ? parse(rs.getString(9)) : null));
        });
        return out;
    }

    @Override
    public void replace(long fileId, List<DocumentChunkDto> chunks) {
        tx.executeWithoutResult(status -> {
            jdbc.update("delete from document_chunks where task_file_id = ?", fileId);
            jdbc.batchUpdate("insert into document_chunks (task_file_id, chunk_no, label, page_no, content, content_hash,"
                            + " embedding_model, token_count, embedding) values (?, ?, ?, ?, ?, ?, ?, ?, ?::vector)",
                    chunks, chunks.size(), (ps, c) -> {
                        ps.setLong(1, fileId);
                        ps.setInt(2, c.chunkNo());
                        ps.setString(3, c.label());
                        ps.setObject(4, c.pageNo());
                        ps.setString(5, c.content());
                        ps.setString(6, c.contentHash());
                        ps.setString(7, c.embeddingModel());
                        ps.setObject(8, c.tokenCount());
                        ps.setString(9, literal(c.embedding()));
                    });
        });
    }

    @Override
    public List<List<DocumentChunkDto>> nearest(List<Long> fileIds, List<float[]> queries, int k) {
        List<List<DocumentChunkDto>> out = new ArrayList<>();
        for (int i = 0; i < queries.size(); i++) out.add(new ArrayList<>());
        if (fileIds.isEmpty() || queries.isEmpty()) return out;
        String sql = "select q.i, c.task_file_id, c.chunk_no from unnest(?::text[]) with ordinality as q(v, i)"
                + " cross join lateral (select task_file_id, chunk_no from document_chunks where task_file_id = any(?)"
                + " order by embedding <=> q.v::vector, task_file_id, chunk_no limit ?) c order by q.i";
        String[] vs = queries.stream().map(PgDocumentChunkRepository::literal).toArray(String[]::new);
        jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement(sql);
            ps.setArray(1, con.createArrayOf("text", vs));
            ps.setArray(2, longs(con, fileIds));
            ps.setInt(3, k);
            return ps;
        }, rs -> {
            out.get(rs.getInt(1) - 1).add(new DocumentChunkDto(rs.getLong(2), rs.getInt(3), null, null, null, null, null, null, null));
        });
        return out;
    }

    @Override
    public void deleteByFiles(List<Long> fileIds) {
        if (fileIds.isEmpty()) return;
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("delete from document_chunks where task_file_id = any(?)");
            ps.setArray(1, longs(con, fileIds));
            return ps;
        });
    }

    private static Array longs(Connection con, List<Long> ids) throws SQLException {
        return con.createArrayOf("bigint", ids.toArray());
    }

    /** pgvector 입력 글: [0.1,0.2,...] */
    static String literal(float[] v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(v[i]);
        }
        return sb.append(']').toString();
    }

    static float[] parse(String s) {
        String body = s.substring(1, s.length() - 1);
        if (body.isEmpty()) return new float[0];
        String[] parts = body.split(",");
        float[] v = new float[parts.length];
        for (int i = 0; i < parts.length; i++) v[i] = Float.parseFloat(parts[i]);
        return v;
    }
}
