package com.pair.domain.attempt.repository;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.infra.sandbox.SourceLanguage;

/**
 * 응시 기록(상태, 작업 파일, 대화, 작업 기록, 채점 리포트) 저장소.
 * 실제 응시는 DB(DbAttemptStateRepository), 채점 툴 실험용 샘플 응시만 파일(FileAttemptStateRepository, grader/samples)이다.
 */
public interface AttemptStateRepository {

    /** 응시를 만들고 과제 원본 파일을 작업 파일로 넣는다 */
    void create(AttemptStateDto a, Map<String, String> files);

    void save(AttemptStateDto a);

    /** 없는 응시면 AttemptNotFoundException */
    AttemptStateDto load(String id);

    List<String> ids();

    /** 로그에 남길 응시 위치 (DB 행 / 파일 폴더) */
    String location(String id);

    /** 경로 → 내용 (경로 순) */
    Map<String, String> readFiles(String id);

    /** 이미 있는 작업 파일만 고칠 수 있다 */
    void writeWorkspaceFile(String id, String path, String content);

    /** 언어를 바꾸며 작업 파일을 통째로 initial 로 바꾸고 응시의 언어를 기록한다(쓰던 파일은 버린다) */
    default void replaceWorkspace(String id, String language, Map<String, String> initial) {
        throw new UnsupportedOperationException("언어 전환은 DB 응시만 지원합니다.");
    }

    /** AI 수정 제안으로 빈 새 파일을 만든다. 이미 있으면 그대로 둔다 */
    void createWorkspaceFile(String id, String path);

    void appendTurn(String id, ChatTurnStateDto turn);

    List<ChatTurnStateDto> turns(String id);

    /** type 은 start, save, build, run, chat, chatEmpty, aiEdit, submit, followups, firstValid */
    void appendEvent(String id, String type, Map<String, Object> data);

    /** 이벤트마다 {type, at, ...data} 모양 (기록 순) */
    List<JsonNode> events(String id);

    /**
     * 이 type 의 이벤트만(기록 순). 저장(save) 이벤트는 파일 전체 내용을 담아 응시가 길수록 커지므로, 한 종류만 필요하면 이쪽을 쓴다.
     * 기본 구현은 전체를 읽어 거른다(DB 구현은 해당 type 만 읽는다).
     */
    default List<JsonNode> events(String id, String type) {
        return events(id).stream().filter(e -> type.equals(e.path("type").asText())).toList();
    }

    /**
     * 파일 샘플 응시의 문항 답(문항 순번 → 답 글, 안 푼 문항은 없음). DB 응시는 답이 DB(choice_answers, text_answers)에 있어 null 이다.
     * 샘플이어도 답 파일이 없으면 빈 맵이다.
     */
    default Map<Integer, String> questionAnswers(String id) {
        return null;
    }

    void writeReport(String id, Object report);

    /** 없으면 null */
    JsonNode readReport(String id);

    /**
     * 여러 응시의 점수(version, total, max, items 의 key·name·max·score)를 읽는다. 돌려주는 JSON 에서 점수 밖의 내용은 쓰지 않는다.
     * 리포트가 없거나 읽지 못하는 응시는 결과에서 뺀다.
     */
    default Map<String, JsonNode> readScores(List<String> ids) {
        Map<String, JsonNode> out = new java.util.HashMap<>();
        for (String id : ids) {
            try {
                JsonNode report = readReport(id);
                if (report != null) out.put(id, report);
            } catch (RuntimeException e) {
                // 이 응시만 뺀다
            }
        }
        return out;
    }

    /** ids 중 AI 대화가 있거나 시작(start) 말고 다른 작업 기록이 있는 응시. 읽지 못하는 응시는 결과에서 뺀다 */
    default Set<String> activeIds(List<String> ids) {
        Set<String> out = new java.util.HashSet<>();
        for (String id : ids) {
            try {
                if (!turns(id).isEmpty() || events(id).stream().anyMatch(e -> !"start".equals(e.path("type").asText()))) out.add(id);
            } catch (RuntimeException e) {
                // 이 응시만 뺀다
            }
        }
        return out;
    }

    /** 응시자가 고칠 수 없는 경로: 로그와 과제 자료. 화면(RealExam 의 readOnlyPath)과 같은 규칙이다 */
    static boolean readOnlyPath(String path) {
        return path != null && (path.startsWith("logs/") || path.startsWith("자료/"));
    }

    /** AI 수정 제안으로 새로 만들 수 있는 경로: 소스(Java·Python·C++), .md 만, logs/·자료/ 아래와 상위 경로(..)는 안 됨 */
    static boolean notCreatable(String path) {
        return path == null || !(SourceLanguage.isAnySource(path) || path.endsWith(".md"))
                || path.startsWith("/") || path.contains("\\")
                || path.startsWith("logs/") || path.startsWith("자료/") || path.contains("..");
    }
}
