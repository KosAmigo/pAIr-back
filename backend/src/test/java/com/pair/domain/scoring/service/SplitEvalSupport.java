package com.pair.domain.scoring.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 갈림 조사 에이전트 평가 도우미(설계 pAIr-docs 설계/채점_판정_갈림_에이전트.md). 저장된 채점 결과(runs)에서 판정이 갈린 체크(SPLIT)를 뽑고 정답 라벨과 맞춘다.
 * AI 호출은 없다. 평가 세트와 정답은 로컬 파일이라 경로는 환경 변수로 받는다(PAIR_SPLIT_EVAL_DIR 아래 samples/expected.json 과 runs 폴더들).
 * 라벨: 비개발은 expectedBonus, 개발은 expectedNew 의 응시 → 체크 → 보임(true, 큰 감점은 해당함)
 */
final class SplitEvalSupport {

    static final ObjectMapper JSON = new ObjectMapper();

    private SplitEvalSupport() {
    }

    /** 저장된 채점 결과 한 건에서 갈린 체크 하나. label 이 null 이면 정답 라벨이 없는 체크 */
    record Case(String attemptId, String profile, boolean dev, int run, String resultFile, String code, int points, boolean penalty,
            String baseStatus, int baseDeducted, double weightedRatio, int shownVotes, int votes, Boolean label) {

        String key() {
            return attemptId + "|" + run + "|" + code;
        }

        boolean weightedShown() {
            return weightedRatio >= 0.5;
        }

        /** 정답 라벨이 가리키는 점수: 가점은 보이면 전체, 큰 감점은 해당하면 전체 감점 */
        int labelPoints() {
            return Boolean.TRUE.equals(label) ? points : 0;
        }

        /** 기존 합치기(부분 점수)가 준 점수. 가점은 배점 - 못 받은 점수, 큰 감점은 깎은 점수 */
        int basePoints() {
            return penalty ? baseDeducted : points - baseDeducted;
        }
    }

    /** 평가 폴더(PAIR_SPLIT_EVAL_DIR)와 그 안의 결과 폴더 목록(쉼표, 기본은 3-1 비개발 run 과 개발 합친 run) */
    record Config(Path dir, List<String> runDirs) {

        static Config fromEnv() {
            String dir = System.getenv("PAIR_SPLIT_EVAL_DIR");
            if (dir == null || dir.isBlank()) throw new IllegalStateException("PAIR_SPLIT_EVAL_DIR 가 필요합니다(grader-eval 폴더)");
            String runs = System.getenv().getOrDefault("PAIR_SPLIT_EVAL_RUNS", "runs-3-1/20261209-212330,runs-3-1/dev-merged");
            return new Config(Path.of(dir).toAbsolutePath(), List.of(runs.split(",")));
        }
    }

    static Map<String, Map<String, Boolean>> labels(Path dir) throws IOException {
        JsonNode root = JSON.readTree(Files.readString(dir.resolve("samples").resolve("expected.json"), StandardCharsets.UTF_8));
        Map<String, Map<String, Boolean>> out = new LinkedHashMap<>();
        for (String key : List.of("expectedBonus", "expectedNew")) {
            root.path(key).fields().forEachRemaining(a -> {
                Map<String, Boolean> m = new LinkedHashMap<>();
                a.getValue().fields().forEachRemaining(c -> m.put(c.getKey(), c.getValue().asBoolean()));
                out.put(a.getKey(), m);
            });
        }
        return out;
    }

    /** att-eval-biz-rsm-p3-sloppy 에서 p3 */
    static String profile(String attemptId) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("-(p\\d)-").matcher(attemptId);
        return m.find() ? m.group(1) : "";
    }

    static List<Path> resultFiles(Config cfg) throws IOException {
        List<Path> out = new ArrayList<>();
        for (String run : cfg.runDirs()) {
            Path results = cfg.dir().resolve(run.strip()).resolve("results");
            if (!Files.isDirectory(results)) throw new IOException("결과 폴더가 없습니다: " + results);
            try (Stream<Path> s = Files.list(results)) {
                s.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().forEach(out::add);
            }
        }
        return out;
    }

    /** 저장된 결과 한 건: 파일 이름 sample__응시ID__회차.json */
    static JsonNode read(Path file) throws IOException {
        return JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
    }

    static int runNumber(Path file) {
        String n = file.getFileName().toString().replaceFirst("\\.json$", "");
        return Integer.parseInt(n.substring(n.lastIndexOf("__") + 2));
    }

    /** 갈린 체크(SPLIT) 전부. 정답 라벨이 없는 것도 포함한다(label null) */
    static List<Case> cases(Config cfg) throws IOException {
        Map<String, Map<String, Boolean>> labels = labels(cfg.dir());
        List<Case> out = new ArrayList<>();
        for (Path f : resultFiles(cfg)) {
            JsonNode r = read(f);
            String attempt = r.path("attemptId").asText();
            boolean dev = "dev".equals(r.path("taskType").asText()) || attempt.contains("-dev-");
            for (JsonNode item : r.path("items")) {
                for (JsonNode c : item.path("checks")) {
                    if (!"SPLIT".equals(c.path("status").asText())) continue;
                    String code = c.path("code").asText();
                    boolean penalty = AdditiveRubricService.isPenalty(code);
                    double total = 0;
                    double shownW = 0;
                    int shownVotes = 0;
                    int votes = 0;
                    for (JsonNode j : c.path("judges")) {
                        boolean shown = j.path("violated").asBoolean() && j.path("evidence").size() > 0;
                        double w = j.path("judge").asText().startsWith("openai") ? AdditiveRubricService.OPENAI_VOTE_WEIGHT : 1.0;
                        total += w;
                        votes++;
                        if (shown) {
                            shownW += w;
                            shownVotes++;
                        }
                    }
                    Boolean label = labels.getOrDefault(attempt, Map.of()).get(code);
                    out.add(new Case(attempt, profile(attempt), dev, runNumber(f), f.toString(), code, c.path("points").asInt(), penalty,
                            c.path("status").asText(), c.path("deducted").asInt(), total == 0 ? 0 : shownW / total, shownVotes, votes, label));
                }
            }
        }
        out.sort(Comparator.comparing(Case::attemptId).thenComparing(Case::code).thenComparingInt(Case::run));
        return out;
    }

    /** 정답률 집계: 가중 투표의 이분 결론이 라벨과 같은 비율, 점수 오차(라벨 점수와의 차이 절대값 평균) */
    record Stats(int n, int weightedCorrect, int majorityCorrect, double basePointError) {

        static Stats of(List<Case> labeled) {
            int w = 0;
            int maj = 0;
            double err = 0;
            for (Case c : labeled) {
                if (c.weightedShown() == c.label()) w++;
                if ((c.shownVotes * 2 > c.votes) == c.label()) maj++;
                err += Math.abs(c.basePoints() - c.labelPoints());
            }
            return new Stats(labeled.size(), w, maj, labeled.isEmpty() ? 0 : err / labeled.size());
        }

        double weightedRate() {
            return n == 0 ? 0 : 100.0 * weightedCorrect / n;
        }

        double majorityRate() {
            return n == 0 ? 0 : 100.0 * majorityCorrect / n;
        }
    }

    static String pct(double v) {
        return String.format("%.1f%%", v);
    }

    /** 요약 글(표). 갈린 사례 수, 직군과 체크별 분포, 기존 가중 투표 정답률 */
    static String summary(List<Case> all) {
        List<Case> labeled = all.stream().filter(c -> c.label() != null).toList();
        StringBuilder sb = new StringBuilder("# 갈린 사례 추출 요약\n\n");
        long pairs = labeled.stream().map(c -> c.attemptId() + "|" + c.code()).distinct().count();
        sb.append("| 항목 | 값 |\n| --- | ---: |\n");
        sb.append("| 갈린 체크(결과 한 건의 체크 하나) | ").append(all.size()).append(" |\n");
        sb.append("| 그중 정답 라벨 있음(평가 사례) | ").append(labeled.size()).append(" |\n");
        sb.append("| 서로 다른 (응시, 체크) 쌍 | ").append(pairs).append(" |\n");
        sb.append("| 목표 100개 이상 | ").append(labeled.size() >= 100 ? "충족" : "부족 " + (100 - labeled.size()) + "개").append(" |\n\n");
        sb.append("| 구분 | 사례 | 라벨 보임 | 가중 투표 정답 | 단순 다수결 정답 | 기존 점수 오차(평균) |\n| --- | ---: | ---: | ---: | ---: | ---: |\n");
        for (String track : List.of("전체", "개발", "비개발")) {
            List<Case> part = labeled.stream().filter(c -> track.equals("전체") || (track.equals("개발") == c.dev())).toList();
            Stats s = Stats.of(part);
            sb.append("| ").append(track).append(" | ").append(s.n()).append(" | ").append(part.stream().filter(Case::label).count()).append(" | ")
                    .append(s.weightedCorrect()).append(" (").append(pct(s.weightedRate())).append(") | ")
                    .append(s.majorityCorrect()).append(" (").append(pct(s.majorityRate())).append(") | ").append(String.format("%.2f점", s.basePointError())).append(" |\n");
        }
        sb.append("\n| 체크 | 사례 | 라벨 보임 | 가중 투표 정답 |\n| --- | ---: | ---: | ---: |\n");
        Map<String, List<Case>> byCode = new java.util.TreeMap<>();
        labeled.forEach(c -> byCode.computeIfAbsent((c.dev() ? "개발 " : "비개발 ") + c.code(), k -> new ArrayList<>()).add(c));
        byCode.forEach((k, v) -> {
            Stats s = Stats.of(v);
            sb.append("| ").append(k).append(" | ").append(s.n()).append(" | ").append(v.stream().filter(Case::label).count()).append(" | ").append(s.weightedCorrect()).append(" (").append(pct(s.weightedRate())).append(") |\n");
        });
        return sb.toString();
    }
}
