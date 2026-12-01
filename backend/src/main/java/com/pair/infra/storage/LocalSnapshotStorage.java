package com.pair.infra.storage;

import java.nio.file.Path;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.pair.global.config.PairProperties;

/**
 * 개발용 파일 저장소: pilot-data/{key} (예: pilot-data/exam-snapshots/{회차}/{이벤트}.jpg)
 * pair.exam.snapshot-storage=local (기본값). 파일 서버 구현은 다른 값(예: s3)으로 켠다.
 */
@Component
@ConditionalOnProperty(name = "pair.exam.snapshot-storage", havingValue = "local", matchIfMissing = true)
public class LocalSnapshotStorage implements SnapshotStorage {

    private final LocalFileStore files;

    @Autowired
    public LocalSnapshotStorage(PairProperties pair) {
        this(Path.of(pair.dataDir()));
    }

    LocalSnapshotStorage(Path root) {
        this.files = new LocalFileStore(root);
    }

    @Override
    public void put(String key, byte[] bytes) {
        SnapshotStorage.requireValid(key);
        files.put(key, bytes);
    }

    @Override
    public Optional<byte[]> get(String key) {
        SnapshotStorage.requireValid(key);
        return files.get(key);
    }

    @Override
    public void delete(String key) {
        SnapshotStorage.requireValid(key);
        files.delete(key);
    }
}
