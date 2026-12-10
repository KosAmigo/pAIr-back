package com.pair.global.config;

import com.pair.infra.ai.TokenUsage;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 과제 생성 설정 (pair.taskgen.*).
 * model: 생성 모델, solverModel: 비개발 과제를 풀어 보는 다른 회사 모델, maxConcurrent: 동시에 도는 생성 작업 상한, effort: 추론 강도, maxTokens: 출력 토큰 한도.
 * suggestModel/suggestMaxTokens/suggestEffort: 주제·함정 추천(싼 모델, 짧은 출력)용.
 * soloEnabled/soloModel/soloAttempts: 참고 지표 "AI 단독 풀이"(개발 과제, 기본 1회, 기록만). soloModel 이 비면 응시자 AI 모델(pair.assistant.model)과 같다.
 * solverEffort: 풀이 검사(solverModel)의 추론 강도(기본 medium).
 * pipeline: staged(기본, 설계 pAIr-docs 설계/과제_생성_파이프라인.md 의 단계별 생성) 또는 oneshot(한 번에 과제 전체).
 * stages: staged 단계별 모델·추론 강도·출력 한도. 직군마다 따로(stages.dev.*, stages.biz.*). 비우면 아래 기본값.
 * costCap: 과제 1개를 만드는 데 쓸 수 있는 비용 상한($, 기본 0.6). 다음 다시 만들기가 넘기면 멈추고 검수 전(HIDDEN)으로 저장한다.
 * costCaps: 직군·제한시간별 상한(키 dev, biz-20, biz-40, biz-60; 파이프라인 문서 5장). 키가 없으면 costCap.
 * nowCostMultiplier: 즉시(NOW) 모드는 단가가 배치의 2배라 같은 상한이면 다시 만들 기회가 절반이다. 즉시 모드로 도는 작업의 상한에 곱한다(기본 2.0, 배치는 1).
 * pricing: 모델별 $/1M 토큰. 비우면 코드 기본값(application.yml 의 pair.pricing 과 같은 값).
 * sameFailStop: 다시 만든 뒤에도 같은 검사가 같은 이유로 실패하고 실패 검사가 줄지 않은 시도가 이만큼 연달아 나오면(첫 실패 포함) 남은 시도를 쓰지 않고 멈춘다(기본 2, 0 이면 끔).
 * materialGate: E6·M6(필요한 묶음만 첨부하면 풀리고 자료 전체는 맥락 한도를 넘음)를 단계별 생성에 켠다. 켜면 설계도가 필요한 묶음·관련 적은 자료 목록을 내고,
 * 단계 4'(stages.*.filler, 기본 gpt-6.1-terra)가 관련 적은 자료를 만들며, M6 품질 게이트(분량 검사, stages.*.filler-review 가 만든 회사와 다른 회사 모델로 답 노출 검사)이 돈다. 비우면 꺼짐(옛 동작).
 * trapPresolve: 비개발 설계도가 나온 직후 설계도의 사실, 숫자표, 문항만으로 한 번 풀어 함정이 통하는지 report blueprintFixes 에 기록한다(기록만, 결과로 다시 만들지 않는다). 기본 꺼짐.
 */
@ConfigurationProperties(prefix = "pair.taskgen")
public record TaskGenProperties(String model, Integer maxConcurrent, String effort, Integer maxTokens, String solverModel,
        String suggestModel, Integer suggestMaxTokens, String suggestEffort,
        Boolean soloEnabled, String soloModel, Integer soloAttempts,
        String pipeline, Stages stages, String solverEffort, Double costCap, java.util.Map<String, Price> pricing, Boolean materialGate,
        java.util.Map<String, Double> costCaps, Double nowCostMultiplier, Integer sameFailStop, Boolean enabled, Boolean trapPresolve) {

    /** 과제 생성을 거절할 때 보여 주는 문구(프런트도 같은 문구를 쓴다) */
    public static final String DISABLED_MESSAGE = "이 서버에서는 과제를 생성하지 않아요. 개발용 서버에서 생성하세요";

    /** trapPresolve 없이(기본값 꺼짐) 만든다 */
    public TaskGenProperties(String model, Integer maxConcurrent, String effort, Integer maxTokens, String solverModel,
            String suggestModel, Integer suggestMaxTokens, String suggestEffort,
            Boolean soloEnabled, String soloModel, Integer soloAttempts,
            String pipeline, Stages stages, String solverEffort, Double costCap, java.util.Map<String, Price> pricing, Boolean materialGate,
            java.util.Map<String, Double> costCaps, Double nowCostMultiplier, Integer sameFailStop, Boolean enabled) {
        this(model, maxConcurrent, effort, maxTokens, solverModel, suggestModel, suggestMaxTokens, suggestEffort, soloEnabled, soloModel, soloAttempts,
                pipeline, stages, solverEffort, costCap, pricing, materialGate, costCaps, nowCostMultiplier, sameFailStop, enabled, null);
    }

    /** 설계도 직후 함정 사전 풀이(비개발, 기록만)를 돌리는지: pair.taskgen.trap-presolve (기본 꺼짐) */
    public boolean trapPresolveOn() {
        return Boolean.TRUE.equals(trapPresolve);
    }

    /** enabled 없이(기본값 켜짐) 만든다 */
    public TaskGenProperties(String model, Integer maxConcurrent, String effort, Integer maxTokens, String solverModel,
            String suggestModel, Integer suggestMaxTokens, String suggestEffort,
            Boolean soloEnabled, String soloModel, Integer soloAttempts,
            String pipeline, Stages stages, String solverEffort, Double costCap, java.util.Map<String, Price> pricing, Boolean materialGate,
            java.util.Map<String, Double> costCaps, Double nowCostMultiplier, Integer sameFailStop) {
        this(model, maxConcurrent, effort, maxTokens, solverModel, suggestModel, suggestMaxTokens, suggestEffort, soloEnabled, soloModel, soloAttempts,
                pipeline, stages, solverEffort, costCap, pricing, materialGate, costCaps, nowCostMultiplier, sameFailStop, null);
    }

    /** 이 서버가 과제 생성을 하는지: pair.taskgen.enabled (기본 true). 운영 서버는 false */
    public boolean generationEnabled() {
        return enabled == null || enabled;
    }

    /** 꺼져 있으면 409(ConflictException)로 거절한다 */
    public void requireGenerationEnabled() {
        if (!generationEnabled()) throw new com.pair.global.error.ConflictException(DISABLED_MESSAGE);
    }

    /** 같은 실패 반복 멈춤 기준 없이(기본값) 만든다 */
    public TaskGenProperties(String model, Integer maxConcurrent, String effort, Integer maxTokens, String solverModel,
            String suggestModel, Integer suggestMaxTokens, String suggestEffort,
            Boolean soloEnabled, String soloModel, Integer soloAttempts,
            String pipeline, Stages stages, String solverEffort, Double costCap, java.util.Map<String, Price> pricing, Boolean materialGate,
            java.util.Map<String, Double> costCaps, Double nowCostMultiplier) {
        this(model, maxConcurrent, effort, maxTokens, solverModel, suggestModel, suggestMaxTokens, suggestEffort, soloEnabled, soloModel, soloAttempts,
                pipeline, stages, solverEffort, costCap, pricing, materialGate, costCaps, nowCostMultiplier, null);
    }

    /** 즉시 모드 상한 배수 없이(기본값) 만든다 */
    public TaskGenProperties(String model, Integer maxConcurrent, String effort, Integer maxTokens, String solverModel,
            String suggestModel, Integer suggestMaxTokens, String suggestEffort,
            Boolean soloEnabled, String soloModel, Integer soloAttempts,
            String pipeline, Stages stages, String solverEffort, Double costCap, java.util.Map<String, Price> pricing, Boolean materialGate,
            java.util.Map<String, Double> costCaps) {
        this(model, maxConcurrent, effort, maxTokens, solverModel, suggestModel, suggestMaxTokens, suggestEffort, soloEnabled, soloModel, soloAttempts,
                pipeline, stages, solverEffort, costCap, pricing, materialGate, costCaps, null);
    }

    /** 직군·제한시간별 상한 없이 만든다(테스트용): 모든 과제에 costCap */
    public TaskGenProperties(String model, Integer maxConcurrent, String effort, Integer maxTokens, String solverModel,
            String suggestModel, Integer suggestMaxTokens, String suggestEffort,
            Boolean soloEnabled, String soloModel, Integer soloAttempts,
            String pipeline, Stages stages, String solverEffort, Double costCap, java.util.Map<String, Price> pricing, Boolean materialGate) {
        this(model, maxConcurrent, effort, maxTokens, solverModel, suggestModel, suggestMaxTokens, suggestEffort, soloEnabled, soloModel, soloAttempts,
                pipeline, stages, solverEffort, costCap, pricing, materialGate, null, null);
    }

    /** 이 과제의 비용 상한: costCaps 의 dev 또는 biz-20·biz-40·biz-60(30분 이하 20, 50분 이하 40, 그 위 60). 키가 없으면 costCap */
    public double costCap(boolean dev, int minutes) {
        if (dev && minutes > 50) {
            // 개발 60분은 설계도 출력이 커서 dev 상한으로는 다시 만들 여유가 없다. dev-60 키가 있으면 그것을 쓰고 없으면 dev
            Double v60 = costCaps == null ? null : costCaps.get("dev-60");
            if (v60 != null && v60 > 0) return v60;
        }
        String key = dev ? "dev" : "biz-" + (minutes <= 30 ? 20 : minutes <= 50 ? 40 : 60);
        Double v = costCaps == null ? null : costCaps.get(key);
        return v == null || v <= 0 ? costCap : v;
    }

    /**
     * 번역 전용 추가 예산($): costCaps 의 translate-20·translate-40·translate-60(30분 이하 20, 50분 이하 40, 그 위 60). 모든 검사를 통과한 과제를
     * 번역 비용 때문에 버리지 않도록 생성 상한과 따로 얹는다. 시간별 키가 없으면 translate, 그것도 없으면 0
     */
    public double translationAllowance(int minutes) {
        String key = "translate-" + (minutes <= 30 ? 20 : minutes <= 50 ? 40 : 60);
        Double v = costCaps == null ? null : costCaps.get(key);
        if (v == null || v < 0) v = costCaps == null ? null : costCaps.get("translate");
        return v == null || v < 0 ? 0 : v;
    }

    /** 이 작업의 상한에 곱할 배수: 즉시 모드(배치 창구 없이 바로 호출)면 nowCostMultiplier, 배치면 1 */
    public double capMultiplier(boolean nowMode) {
        return nowMode ? nowCostMultiplier : 1.0;
    }

    /**
     * 작업 하나가 쓸 수 있는 최대 비용($): 직군·시간별 상한 × 즉시/배치 배수. 개발 과제는 번역 단계까지 쓸 수 있도록 번역 허용치를 더한다.
     * minutes 가 없으면 60분으로 본다(관리자 콘솔의 비용 색 기준)
     */
    public double maxJobCost(boolean dev, Integer minutes, boolean nowMode) {
        int m = minutes == null ? 60 : minutes;
        return costCap(dev, m) * capMultiplier(nowMode) + (dev ? translationAllowance(m) : 0);
    }

    /** 단계 하나의 모델·추론 강도·출력 토큰 한도(생각 토큰 포함). 비운 값은 기본값으로 채운다 */
    public record Stage(String model, String effort, Integer maxTokens) {
        Stage filled(String defModel, String defEffort, int defMax) {
            return new Stage(model == null || model.isBlank() ? defModel : model, effort == null || effort.isBlank() ? defEffort : effort,
                    maxTokens == null || maxTokens < 1000 ? defMax : maxTokens);
        }
    }

    /** 모델 가격($/1M 토큰). cachedInput: 캐시에서 읽은 입력 가격. 비우면 input 의 10% */
    public record Price(double input, double output, Double cachedInput) {

        @org.springframework.boot.context.properties.bind.ConstructorBinding
        public Price {}

        public Price(double input, double output) {
            this(input, output, null);
        }

        double cachedInputPrice() {
            return cachedInput == null ? input * 0.1 : cachedInput;
        }
    }

    private static final java.util.Map<String, Price> DEFAULT_PRICES = java.util.Map.of(
            "gpt-6-luna", new Price(0.10, 0.50), "gpt-6.1-terra", new Price(1.0, 5.0), "gpt-6.1-sol", new Price(2.0, 10.0), "gpt-6.2-sol", new Price(2.0, 10.0),
            "claude-haiku-5-5", new Price(0.10, 0.50, 0.01), "claude-sonnet-5-5", new Price(2.0, 10.0, 0.10));

    /**
     * 한 직군의 단계: 설계도(blueprint), 작성(writing), 시작 코드(code, DEV), 문항 글(questions, BIZ), 정답 쪽(answer),
     * 품질 게이트 검사(review: 답 노출·정답 키·테스트 근거·다른 풀이·일관성), 답 노출 두 번째 눈(review2). 생성과 검사는 다른 회사 모델이 맡는다
     */
    public record Track(Stage blueprint, Stage writing, Stage code, Stage questions, Stage answer, Stage review, Stage review2, Stage filler, Stage fillerReview) {

        @org.springframework.boot.context.properties.bind.ConstructorBinding
        public Track {}

        public Track(Stage blueprint, Stage writing, Stage code, Stage questions, Stage answer, Stage review, Stage review2) {
            this(blueprint, writing, code, questions, answer, review, review2, null, null);
        }
    }

    public record Stages(Track dev, Track biz) {}

    public boolean staged() {
        return !"oneshot".equalsIgnoreCase(pipeline);
    }

    public Stage stage(boolean dev, String name) {
        Track t = dev ? stages.dev() : stages.biz();
        return switch (name) {
            case "BLUEPRINT" -> t.blueprint();
            case "WRITING" -> t.writing();
            case "CODE" -> t.code();
            case "QUESTIONS" -> t.questions();
            case "REVIEW" -> t.review();
            case "REVIEW2" -> t.review2();
            case "FILLER" -> t.filler();
            case "FILLER_REVIEW" -> t.fillerReview();
            default -> t.answer();
        };
    }

    /** Anthropic 캐시 쓰기(5분 TTL)는 입력 가격의 1.25배. 우리 캐시는 모두 5분 TTL 이다 */
    public static final double CACHE_WRITE_FACTOR = 1.25;

    /**
     * 호출 1번의 비용($). 가격을 모르는 모델은 0. cachedInputTokens(읽기, 캐시 가격)와 cacheWriteTokens(쓰기, 입력 가격의 1.25배)는
     * inputTokens 에 포함된 값
     */
    public double cost(String model, TokenUsage usage) {
        Price p = pricing.get(model);
        if (p == null) return 0;
        long cached = Math.clamp(usage.cachedInput(), 0, usage.input());
        long written = Math.clamp(usage.cacheWrite(), 0, usage.input() - cached);
        return ((usage.input() - cached - written) * p.input() + cached * p.cachedInputPrice() + written * p.input() * CACHE_WRITE_FACTOR
                + usage.output() * p.output()) / 1_000_000.0;
    }

    public double cost(String model, long inputTokens, long outputTokens, long cachedInputTokens, long cacheWriteTokens) {
        return cost(model, new TokenUsage(inputTokens, outputTokens, cachedInputTokens, cacheWriteTokens));
    }

    public double cost(String model, long inputTokens, long outputTokens, long cachedInputTokens) {
        return cost(model, inputTokens, outputTokens, cachedInputTokens, 0);
    }

    public double cost(String model, long inputTokens, long outputTokens) {
        return cost(model, inputTokens, outputTokens, 0);
    }

    public TaskGenProperties(String model, Integer maxConcurrent, String effort, Integer maxTokens, String solverModel,
            String suggestModel, Integer suggestMaxTokens, String suggestEffort,
            Boolean soloEnabled, String soloModel, Integer soloAttempts) {
        this(model, maxConcurrent, effort, maxTokens, solverModel, suggestModel, suggestMaxTokens, suggestEffort,
                soloEnabled, soloModel, soloAttempts, null, null, null, null, null, null);
    }

    public TaskGenProperties(String model, Integer maxConcurrent, String effort, Integer maxTokens, String solverModel) {
        this(model, maxConcurrent, effort, maxTokens, solverModel, null, null, null, null, null, null);
    }

    public TaskGenProperties(String model, Integer maxConcurrent, String effort, Integer maxTokens, String solverModel,
            String suggestModel, Integer suggestMaxTokens, String suggestEffort,
            Boolean soloEnabled, String soloModel, Integer soloAttempts,
            String pipeline, Stages stages, String solverEffort) {
        this(model, maxConcurrent, effort, maxTokens, solverModel, suggestModel, suggestMaxTokens, suggestEffort,
                soloEnabled, soloModel, soloAttempts, pipeline, stages, solverEffort, null, null, null);
    }

    public TaskGenProperties(String model, Integer maxConcurrent, String effort, Integer maxTokens, String solverModel,
            String suggestModel, Integer suggestMaxTokens, String suggestEffort,
            Boolean soloEnabled, String soloModel, Integer soloAttempts,
            String pipeline, Stages stages, String solverEffort, Double costCap, java.util.Map<String, Price> pricing) {
        this(model, maxConcurrent, effort, maxTokens, solverModel, suggestModel, suggestMaxTokens, suggestEffort,
                soloEnabled, soloModel, soloAttempts, pipeline, stages, solverEffort, costCap, pricing, null);
    }

    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public TaskGenProperties {
        if (model == null || model.isBlank()) model = "gpt-6.1-terra";
        if (maxConcurrent == null || maxConcurrent < 1) maxConcurrent = 2;
        if (effort == null || effort.isBlank()) effort = "medium";
        if (maxTokens == null || maxTokens < 1000) maxTokens = 48000;
        if (solverModel == null || solverModel.isBlank()) solverModel = "claude-sonnet-5-5"; // 비개발 직접 풀이 검사: 생성(sol)과 다른 회사
        if (suggestModel == null || suggestModel.isBlank()) suggestModel = "gpt-6-luna";
        if (suggestMaxTokens == null || suggestMaxTokens < 500) suggestMaxTokens = 2000;
        if (soloEnabled == null) soloEnabled = true;
        if (soloAttempts == null || soloAttempts < 1) soloAttempts = 1;
        if (suggestEffort == null || suggestEffort.isBlank()) suggestEffort = "low"; // luna 는 minimal 을 받지 않는다
        if (pipeline == null || pipeline.isBlank()) pipeline = "staged";
        if (solverEffort == null || solverEffort.isBlank()) solverEffort = "medium";
        if (costCap == null || costCap <= 0) costCap = 0.6;
        if (materialGate == null) materialGate = false;
        if (nowCostMultiplier == null || nowCostMultiplier < 1) nowCostMultiplier = 2.0;
        if (sameFailStop == null || sameFailStop < 0 || sameFailStop == 1) sameFailStop = 2; // 1 이면 첫 실패에 바로 멈추므로 받지 않는다
        pricing = pricing == null || pricing.isEmpty() ? DEFAULT_PRICES : pricing;
        Stages s = stages == null ? new Stages(null, null) : stages;
        final String sonnet = "claude-sonnet-5-5", sol = "gpt-6.2-sol", terra = "gpt-6.1-terra";
        Track d = s.dev() == null ? new Track(null, null, null, null, null, null, null, null, null) : s.dev();
        Track b = s.biz() == null ? new Track(null, null, null, null, null, null, null, null, null) : s.biz();
        // DEV: sol 이 만들고(필러는 terra) sol 이 1차 검사(호출이 따로라 자기 답에 끌리지 않고 핵심 검사는 코드, 6.2 기준선은 과제_검수_에이전트.md), 답 노출 2차와 필러 검사는 만든 회사와 다른 Sonnet(12-05 이전 sol 이 만들던 시기 통과율이 가장 좋았다). BIZ: sol 이 만들고 Sonnet 이 1차와 답 노출 2차를 검사(필러는 terra, 그 검사는 Sonnet)
        stages = new Stages(
                new Track(orEmpty(d.blueprint()).filled(sol, "medium", 48000), orEmpty(d.writing()).filled(sol, "medium", 16000),
                        orEmpty(d.code()).filled(sol, "medium", 24000), orEmpty(d.questions()).filled(sol, "medium", 8000),
                        orEmpty(d.answer()).filled(sol, "medium", 32000), orEmpty(d.review()).filled(sol, "medium", 16000),
                        orEmpty(d.review2()).filled(sonnet, "medium", 16000),
                        orEmpty(d.filler()).filled(terra, "low", 24000), orEmpty(d.fillerReview()).filled(sonnet, "low", 6000)),
                new Track(orEmpty(b.blueprint()).filled(sol, "medium", 24000), orEmpty(b.writing()).filled(sol, "medium", 16000),
                        orEmpty(b.code()).filled(sonnet, "medium", 24000), orEmpty(b.questions()).filled(sol, "medium", 8000),
                        orEmpty(b.answer()).filled(sol, "medium", 32000), orEmpty(b.review()).filled(sonnet, "medium", 16000),
                        orEmpty(b.review2()).filled(sonnet, "medium", 16000),
                        orEmpty(b.filler()).filled(terra, "low", 24000), orEmpty(b.fillerReview()).filled(sonnet, "low", 6000)));
    }

    private static Stage orEmpty(Stage s) {
        return s == null ? new Stage(null, null, null) : s;
    }
}
