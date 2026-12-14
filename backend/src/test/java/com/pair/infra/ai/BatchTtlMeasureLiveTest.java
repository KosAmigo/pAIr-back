package com.pair.infra.ai;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.global.config.AiKeyProperties;

/**
 * Anthropic 배치 캐시 유지 시간 실측(비용 발생, 한도 $0.5): 같은 공통 앞부분을 가진 요청 N개씩을 5m 묶음과 1h 묶음 배치로 따로 보내
 * 캐시 읽기, 캐시 쓰기 토큰을 비교한다. 공통 앞부분은 생성기의 실제 검사 시스템 프롬프트(resources/taskgen/review)를 이어 붙인 것이고,
 * 두 묶음이 캐시를 나눠 쓰지 않도록 맨 앞 한 줄을 묶음마다 다르게 둔다. 답은 아주 짧게(max_tokens 16) 받는다.
 * PAIR_TTL_MEASURE=1 일 때만 돈다. 키는 PAIR_SECRET_YML(기본 ../application-secret.yml)에서 읽고 출력하지 않는다.
 * 결과 표는 PAIR_MEASURE_OUT 파일(없으면 표준 출력)에 쓴다.
 */
@Tag("slow")
@EnabledIfEnvironmentVariable(named = "PAIR_TTL_MEASURE", matches = "1")
class BatchTtlMeasureLiveTest {

    private static final String MODEL = "claude-sonnet-5-5";
    /** $/1M 토큰, 배치 50% 할인 뒤: 입력 1.0, 캐시 읽기 0.05(0.05배는 실시간 0.10 의 절반), 5m 쓰기 1.25, 1h 쓰기 2.0 */
    private static final double INPUT = 1.0;
    private static final double READ = 0.05;
    private static final double WRITE_5M = 1.25;
    private static final double WRITE_1H = 2.0;
    private static final double BUDGET_USD = 0.5;
    private static final List<String> PARTS = List.of("/taskgen/review/leak-biz.md", "/taskgen/review/answer-key.md", "/taskgen/review/leak-dev-output.md");

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void ttl5mVersus1h() throws Exception {
        int n = Integer.parseInt(System.getenv().getOrDefault("PAIR_TTL_REQUESTS", "10"));
        StringBuilder common = new StringBuilder();
        for (String p : PARTS) {
            try (InputStream in = getClass().getResourceAsStream(p)) {
                common.append(new String(in.readAllBytes(), StandardCharsets.UTF_8)).append("\n\n");
            }
        }
        // 토큰 수 어림(한글은 글자당 1토큰이 넘지 않는다고 보고 글자 수 x 1.2 로 넉넉히). 최악(요청마다 쓰기)을 가정해 한도 안인지 먼저 본다
        double estTokens = common.length() * 1.2;
        double worst = n * estTokens * (WRITE_5M + WRITE_1H) / 1_000_000;
        System.out.println("[ttl] 공통 앞부분 약 " + Math.round(estTokens) + " 토큰(어림), 최악 비용 $" + String.format("%.3f", worst));
        if (worst > BUDGET_USD) throw new IllegalStateException("최악 비용이 한도를 넘습니다: $" + worst + " (PAIR_TTL_REQUESTS 를 줄이세요)");

        AiKeyProperties keys = new AiKeyProperties("", anthropicKey(), 10, 120);
        BatchClient client = new BatchClient(keys, null, json);

        String id5 = client.anthropicCreate(requests(common.toString(), "5m", n, false));
        String id1 = client.anthropicCreate(requests(common.toString(), "1h", n, true));
        System.out.println("[ttl] 배치 보냄 5m=" + id5 + " 1h=" + id1);

        BatchClient.Status s5 = await(client, id5);
        BatchClient.Status s1 = await(client, id1);
        Map<String, BatchClient.Answer> a5 = client.answers("anthropic", s5);
        Map<String, BatchClient.Answer> a1 = client.answers("anthropic", s1);

        StringBuilder out = new StringBuilder("| 묶음 | 요청 | 성공 | 입력(캐시 밖) | 캐시 읽기 | 캐시 쓰기 | 읽은 요청 | 쓴 요청 | 비용 $ |\n|---|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        double c5 = row(out, "5m", n, a5, WRITE_5M);
        double c1 = row(out, "1h", n, a1, WRITE_1H);
        out.append("\n실제 비용 합계(어림, Anthropic 배치가) $").append(String.format("%.4f", c5 + c1)).append("\n");
        String table = out.toString();
        String target = System.getenv("PAIR_MEASURE_OUT");
        if (target == null || target.isBlank()) System.out.println(table);
        else Files.writeString(Path.of(target), table, StandardCharsets.UTF_8);
    }

    private static double row(StringBuilder out, String name, int n, Map<String, BatchClient.Answer> answers, double writeRate) {
        long input = 0, read = 0, write = 0;
        int ok = 0, readers = 0, writers = 0;
        for (BatchClient.Answer a : answers.values()) {
            if (!a.ok()) continue;
            ok++;
            input += a.inputTokens();
            read += a.cachedInputTokens();
            write += a.cacheWriteTokens();
            if (a.cachedInputTokens() > 0) readers++;
            if (a.cacheWriteTokens() > 0) writers++;
        }
        double cost = (input * INPUT + read * READ + write * writeRate) / 1_000_000;
        out.append("| ").append(name).append(" | ").append(n).append(" | ").append(ok).append(" | ").append(input).append(" | ").append(read)
                .append(" | ").append(write).append(" | ").append(readers).append(" | ").append(writers).append(" | ").append(String.format("%.4f", cost)).append(" |\n");
        return cost;
    }

    private List<BatchClient.Req> requests(String common, String ttl, int n, boolean oneHour) {
        List<BatchClient.Req> reqs = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            ObjectNode p = json.createObjectNode();
            p.put("model", MODEL);
            p.put("max_tokens", 16);
            ObjectNode block = p.putArray("system").addObject();
            block.put("type", "text");
            block.put("text", "[캐시 유지 시간 측정 " + ttl + " 묶음 " + System.nanoTime() / 1_000_000_000L + "]\n\n" + common);
            ObjectNode control = block.putObject("cache_control");
            control.put("type", "ephemeral");
            if (oneHour) control.put("ttl", "1h");
            ObjectNode msg = p.putArray("messages").addObject();
            msg.put("role", "user");
            msg.put("content", "요청 " + i + ": 위 지침은 읽지 말고 숫자 " + i + " 만 답하세요.");
            reqs.add(new BatchClient.Req(ttl + "-" + i, p));
        }
        return reqs;
    }

    private static BatchClient.Status await(BatchClient client, String id) throws Exception {
        long deadline = System.nanoTime() + Duration.ofMinutes(55).toNanos();
        while (System.nanoTime() < deadline) {
            BatchClient.Status st = client.anthropicStatus(id);
            if (st.done()) return st;
            Thread.sleep(20_000);
        }
        client.anthropicCancel(id);
        throw new IllegalStateException("배치가 55분 안에 끝나지 않아 취소했습니다: " + id);
    }

    private static String anthropicKey() throws Exception {
        Path file = Path.of(System.getenv().getOrDefault("PAIR_SECRET_YML", "../application-secret.yml"));
        Matcher m = Pattern.compile("(?m)^\\s*ANTHROPIC_API_KEY\\s*:\\s*[\"']?([^\"'\\s#]+)").matcher(Files.readString(file, StandardCharsets.UTF_8));
        if (!m.find()) throw new IllegalStateException("ANTHROPIC_API_KEY 를 " + file + " 에서 찾지 못했습니다.");
        return m.group(1);
    }
}
