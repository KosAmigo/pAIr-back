package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.taskgen.dto.BlueprintPatchDto;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 설계도 부분 수정의 공용 틀(직군 공통). 설계도 검사가 실패하면 처음부터 다시 쓰지 않고:
 * (1) 코드로 고칠 수 있는 위반은 직군별 기계적 규칙(UnaryOperator, 예: OutputBlueprintFixService)이 먼저 고치고,
 * (2) 남은 위반만 모델에 "이전 설계도 + 위반 목록 → 바꿀 칸 목록(BlueprintPatchDto)" 으로 물어 코드가 이전 설계도에 덮는다.
 * 패치를 못 읽거나 덮지 못하면 null 을 돌려주고, 부르는 쪽(StagedRunService.blueprintWithRetries)이 예전처럼 설계도 전체를 다시 받는다.
 * 모델을 부르지 않는다(입력 글과 적용만)
 */
final class BlueprintPatchService {

    private BlueprintPatchService() {}

    private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final Pattern SEGMENT = Pattern.compile("([A-Za-z_]\\w*)(?:\\[(\\d+)])?");
    static final String SET = "set";
    static final String REMOVE = "remove";

    /**
     * 패치 호출의 user 글. 설계도 호출과 같은 system·user 를 앞에 그대로 두고 끝에 이전 설계도·위반·지시를 붙인다
     * (system 이 같아 캐시가 맞고, 모델은 같은 규칙을 보며 고친다)
     */
    static String input(String user, Object previous, List<String> problems) {
        return user + "\n\n[설계도 부분 수정]\n아래 [이전 설계도]가 [고칠 문제]로 걸렸습니다. 설계도 전체를 다시 쓰지 말고, 문제를 고치는 데 필요한 칸만 바꾸는 변경 목록(changes)만 내세요.\n"
                + "- path: 바꿀 칸 경로. 점으로 잇고 목록 원소는 [번호](0부터). 예: title, facts[3].text, cases[2].targetsFlaw, flaws[0].caughtBy, commandList.commands[1]\n"
                + "- op: set(그 칸을 json 값으로 바꿈. 목록 길이와 같은 번호면 끝에 더함) 또는 remove(목록 원소를 뺌. 여러 개면 뒤 번호부터)\n"
                + "- json: 새 값의 JSON 글(문자열은 큰따옴표까지, 객체·목록도 그대로). remove 면 빈 글\n"
                + "문제와 상관없는 칸은 건드리지 않습니다. 한 칸을 고쳐 다른 칸이 어긋나면(사례 이름을 가리키는 caughtBy·separatedBy, 명령 이름이 든 사례 situation 등) 그 칸도 같이 바꿉니다. "
                + "여러 조건으로 정해지는 기준의 결합 방식(모두 충족, 하나만 충족)을 적은 사실은 결론이 아니므로 remove 하지 않습니다. 문제가 그 사실의 말투면 기록 말투(설정표나 회의록에 '모두 충족'이라고 적혀 있다)로 set 합니다.\n"
                + "위 설계도 규칙과 체크리스트는 그대로 지킵니다.\n\n"
                + "[이전 설계도]\n" + StageCallService.json(previous) + "\n\n[고칠 문제]\n- " + String.join("\n- ", problems);
    }

    /** previous 에 패치를 덮은 새 값. 경로·값이 잘못됐거나 결과가 type 으로 읽히지 않으면 null(바뀐 칸이 없어도 null: 다시 받는 편이 낫다) */
    static <T> T apply(T previous, BlueprintPatchDto patch, Class<T> type) {
        if (previous == null || patch == null || patch.changes() == null || patch.changes().isEmpty()) return null;
        try {
            ObjectNode root = JSON.valueToTree(previous);
            for (var c : patch.changes()) {
                if (c == null || c.path() == null || c.path().isBlank()) return null;
                apply(root, c);
            }
            return JSON.treeToValue(root, type);
        } catch (IllegalArgumentException | JsonProcessingException e) {
            return null;
        }
    }

    private static void apply(ObjectNode root, BlueprintPatchDto.Change c) throws JsonProcessingException {
        String op = c.op() == null ? SET : c.op().strip().toLowerCase(java.util.Locale.ROOT);
        if (!op.equals(SET) && !op.equals(REMOVE)) throw new IllegalArgumentException("op: " + c.op());
        JsonNode value = op.equals(SET) ? JSON.readTree(c.json() == null || c.json().isBlank() ? "null" : c.json()) : null;
        String[] parts = c.path().strip().split("\\.");
        ObjectNode obj = root;
        for (int i = 0; i < parts.length; i++) {
            Matcher m = SEGMENT.matcher(parts[i].strip());
            if (!m.matches()) throw new IllegalArgumentException("path: " + c.path());
            String name = m.group(1);
            Integer idx = m.group(2) == null ? null : Integer.valueOf(m.group(2));
            boolean last = i == parts.length - 1;
            if (idx == null) {
                if (last) {
                    obj.set(name, op.equals(SET) ? value : NullNode.getInstance());
                    return;
                }
                obj = asObject(obj.get(name), c.path());
                continue;
            }
            JsonNode n = obj.get(name);
            ArrayNode arr;
            if (n instanceof ArrayNode a) arr = a;
            else if ((n == null || n.isNull()) && last && idx == 0 && op.equals(SET)) arr = obj.putArray(name);
            else throw new IllegalArgumentException("목록이 아님: " + c.path());
            if (last) {
                if (op.equals(REMOVE)) {
                    if (idx >= arr.size()) throw new IllegalArgumentException("번호 밖: " + c.path());
                    arr.remove(idx);
                } else if (idx == arr.size()) arr.add(value);
                else if (idx < arr.size()) arr.set(idx, value);
                else throw new IllegalArgumentException("번호 밖: " + c.path());
                return;
            }
            if (idx >= arr.size()) throw new IllegalArgumentException("번호 밖: " + c.path());
            obj = asObject(arr.get(idx), c.path());
        }
    }

    private static ObjectNode asObject(JsonNode n, String path) {
        if (n instanceof ObjectNode o) return o;
        throw new IllegalArgumentException("객체가 아님: " + path);
    }
}
