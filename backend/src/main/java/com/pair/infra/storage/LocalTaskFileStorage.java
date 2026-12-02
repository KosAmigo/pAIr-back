package com.pair.infra.storage;

import java.nio.file.Path;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.pair.global.config.PairProperties;

/** 개발용 과제 파일 저장소: pilot-data/{key}. pair.taskgen.file-storage=local (기본값) */
@Component
@ConditionalOnProperty(name = "pair.taskgen.file-storage", havingValue = "local", matchIfMissing = true)
public class LocalTaskFileStorage implements TaskFileStorage {

    private final LocalFileStore files;

    @Autowired
    public LocalTaskFileStorage(PairProperties pair) {
        this(Path.of(pair.dataDir()));
    }

    public LocalTaskFileStorage(Path root) {
        this.files = new LocalFileStore(root);
    }

    @Override
    public void put(String key, byte[] bytes) {
        TaskFileStorage.requireValid(key);
        files.put(key, bytes);
    }

    @Override
    public Optional<byte[]> get(String key) {
        TaskFileStorage.requireValid(key);
        return files.get(key);
    }

    @Override
    public void delete(String key) {
        TaskFileStorage.requireValid(key);
        files.delete(key);
    }
}
