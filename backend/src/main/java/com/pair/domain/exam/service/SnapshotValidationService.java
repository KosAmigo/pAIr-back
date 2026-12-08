package com.pair.domain.exam.service;

import java.util.Base64;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.pair.global.config.ExamProperties;
import com.pair.global.error.BadRequestException;

/** 응시자가 보낸 사진 검증. 저장소(파일 서버/로컬)와 상관없이 서버에서 먼저 거른다. */
@Component
public class SnapshotValidationService {
    private static final String DATA_URL_PREFIX = "data:image/jpeg;base64,";

    private final int maxBytes;

    @Autowired
    public SnapshotValidationService(ExamProperties props) {
        this(props.snapshotMaxBytes());
    }

    public SnapshotValidationService(int maxBytes) {
        this.maxBytes = maxBytes;
    }

    /** data URL 또는 base64 본문 → JPEG 바이트. JPEG 가 아니거나 너무 크면 거절 */
    public byte[] decode(String snapshot) {
        return decode(snapshot, maxBytes);
    }

    /** 한도(바이트)를 지정해서 검증한다. 증거 구간 사진은 장당 100KB 로 더 엄격하게 본다 */
    public byte[] decode(String snapshot, int maxBytes) {
        String b64 = snapshot.startsWith(DATA_URL_PREFIX) ? snapshot.substring(DATA_URL_PREFIX.length()) : snapshot;
        // base64 는 원본보다 4/3 배 길다. 디코딩 전에 길이로 먼저 거른다
        if (b64.length() > (long) maxBytes * 4 / 3 + 4) throw new BadRequestException("사진이 너무 큽니다. (한 장 최대 " + maxBytes / 1000 + "KB)");
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(b64);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("사진 형식이 올바르지 않습니다.");
        }
        if (bytes.length > maxBytes) throw new BadRequestException("사진이 너무 큽니다. (한 장 최대 " + maxBytes / 1000 + "KB)");
        boolean jpeg = bytes.length > 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF;
        if (!jpeg) throw new BadRequestException("JPEG 사진만 받습니다.");
        return bytes;
    }
}
