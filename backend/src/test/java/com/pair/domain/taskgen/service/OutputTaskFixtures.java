package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.CaseInputDto;
import com.pair.domain.taskgen.dto.DevCodeDto;
import com.pair.domain.taskgen.dto.DevDraftDto.AltSolution;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.DevDraftDto.WrongFix;
import com.pair.domain.taskgen.dto.DevOutputAnswerDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.OutputCases;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 출력 비교형 생성 테스트의 가짜 모델 응답: 설계도는 프롬프트의 좋은 예(OutputPromptService.DEV_OUTPUT_EXAMPLE) 그대로,
 * 클래스·정답은 그 예를 실제로 돌릴 수 있는 Java 코드(적립금을 합계에서 반올림하는 결함, 정답은 상품별 10원 단위 버림)
 */
final class OutputTaskFixtures {

    private OutputTaskFixtures() {}

    static final TaskGenRequest FORM = new TaskGenRequest("DEV", "주문 적립금", "반올림 단위", "SELF", 20);

    /** 설계도 단계가 받은 뒤의 모양: 좋은 예에 기계적 수정(사례 이름 번호 등)을 한 것 */
    static DevOutputBlueprintDto blueprint() {
        return OutputBlueprintFixService.fix(rawBlueprint(), FORM.minutes(), Map.of(), new java.util.ArrayList<>()).blueprint();
    }

    /** 프롬프트의 좋은 예 그대로(모델이 지은 사례 이름) */
    static DevOutputBlueprintDto rawBlueprint() {
        try {
            return new ObjectMapper().readValue(OutputPromptService.DEV_OUTPUT_EXAMPLE, DevOutputBlueprintDto.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    static DevWritingDto writing() {
        return new DevWritingDto(
                List.of("쇼핑몰 주문 화면에서 상품을 담고 적립금을 조회하는 코드에 적립금 사용 뒤 결제액 조회를 더한다.",
                        "고객센터는 적립금 25,000원으로 20,000원어치를 주문하려던 고객에게 결제액 0원으로 안내했다. 제휴몰 연동 주문은 주문 금액보다 큰 적립금 사용 요청을 거절했다.",
                        "결제액 조회를 만들고, 적립금이 주문 금액보다 클 때 어떻게 응답할지 정해 이유를 남겨 주세요."),
                List.of("만들 기능: `OrderCheckout.payable(long usedPoints): long` — 적립금을 쓴 뒤 결제할 금액을 반환합니다", "- usedPoints: 사용할 적립금"),
                "#41 적립금 지급 문의\n김서연: 12,345원 상품 1개 주문은 적립금 120원으로 지급 처리했습니다.\n박준호: 9,990원 상품과 5,050원 상품을 함께 주문한 건은 적립금 140원으로 나갔습니다.\n"
                        + "이하늘: 30,000원 주문에 적립금 1,200원을 쓴 고객의 결제 금액은 28,800원이었어요.\n이하늘: 적립금 내역 화면에서 지급일이 하루 늦게 보인다는 문의가 또 들어왔어요.",
                "적립금이 주문 금액보다 클 때의 처리를 다른 결제 수단에도 그대로 쓸 수 있나요?");
    }

    static final String CHECKOUT = """
            package order;

            import java.util.ArrayList;
            import java.util.List;

            public class OrderCheckout {
                private final List<long[]> items = new ArrayList<>();
                private final List<String> names = new ArrayList<>();
                private final RewardPolicy policy = new RewardPolicy();

                public void addItem(String name, long price, long quantity) {
                    if (price < 0 || quantity <= 0) throw new IllegalArgumentException(name);
                    items.add(new long[] {price, quantity});
                    names.add(name);
                }

                public List<String> itemNames() {
                    return new ArrayList<>(names);
                }

                public long points() {
                    return policy.pointsFor(items);
                }

                public long payable(long usedPoints) {
                    throw new UnsupportedOperationException("TODO");
                }

                long total() {
                    long sum = 0;
                    for (long[] item : items) sum += item[0] * item[1];
                    return sum;
                }
            }
            """;

    static final String POLICY = """
            package order;

            import java.util.List;

            public class RewardPolicy {
                public long pointsFor(List<long[]> items) {
                    long total = 0;
                    for (long[] item : items) total += item[0] * item[1];
                    return Math.round(total * 0.01);
                }
            }
            """;

    static final String POLICY_FIXED = """
            package order;

            import java.util.List;

            public class RewardPolicy {
                public long pointsFor(List<long[]> items) {
                    long points = 0;
                    for (long[] item : items) points += item[0] * item[1] / 100 / 10 * 10;
                    return points;
                }
            }
            """;

    static final String CHECKOUT_FIXED = CHECKOUT.replace("throw new UnsupportedOperationException(\"TODO\");", "return total() - usedPoints;");

    /** 오답 2: 합계에서 한 번 10원 단위로 버린다(상품별이 아님) */
    static final String POLICY_TOTAL_FLOOR = POLICY.replace("return Math.round(total * 0.01);", "return total / 1000 * 10;");

    /** 모델이 시작 코드 단계에서 테스트·Main 까지 써도 클래스만 남는지 보려고 섞어 둔다 */
    static DevCodeDto code() {
        return new DevCodeDto(List.of(new FileDraft("src/order/OrderCheckout.java", CHECKOUT), new FileDraft("src/order/RewardPolicy.java", POLICY),
                new FileDraft("src/Main.java", "public class Main {}"), new FileDraft("test/order/OrderCheckoutTest.java", "class T {}")));
    }

    static DevOutputAnswerDto answer() {
        List<FileDraft> solution = List.of(new FileDraft("src/order/OrderCheckout.java", CHECKOUT_FIXED), new FileDraft("src/order/RewardPolicy.java", POLICY_FIXED));
        return new DevOutputAnswerDto("# 정답\n적립금은 상품별로 1%를 10원 단위로 버린다.", solution,
                List.of(new AltSolution("상품마다 적립금을 미리 계산해 둔다", solution)),
                List.of(new WrongFix("합계에서 반올림한다", List.of(new FileDraft("src/order/OrderCheckout.java", CHECKOUT_FIXED))),
                        new WrongFix("합계에서 한 번 10원 단위로 버린다", List.of(new FileDraft("src/order/OrderCheckout.java", CHECKOUT_FIXED),
                                new FileDraft("src/order/RewardPolicy.java", POLICY_TOTAL_FLOOR)))));
    }

    static final Map<String, String> INPUTS = inputs();

    private static Map<String, String> inputs() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("sample_1", "ADD 노트 10000 2\nPOINTS\nPAYABLE 500");
        m.put("sample_2", "ADD 펜 3000 1\nADD 공책 2000 3\nPAYABLE 0");
        m.put("required_1", "ADD 가방 23456 1\nPOINTS");
        m.put("required_2", "ADD 모자 15550 1\nADD 양말 4480 1\nPOINTS");
        m.put("required_3", "ADD 모자 15550 1\nADD 양말 4480 1\nPAYABLE 190");
        m.put("required_4", "ADD 노트 10000 2\nADD 컵 4500 1\nPAYABLE 1200");
        m.put("optional_1", "ADD 엽서 900 1\nPOINTS");
        m.put("optional_2", "ADD 노트 10000 1\nPAYABLE 10000");
        return m;
    }

    /** 사례 단계 응답. replace 에 준 사례는 그 입력으로 바꾼다 */
    static CaseInputDto caseInputs(Map<String, String> replace) {
        List<CaseInputDto.Item> items = new ArrayList<>();
        INPUTS.forEach((name, in) -> items.add(new CaseInputDto.Item(name, replace.getOrDefault(name, in))));
        return new CaseInputDto(items);
    }

    /**
     * 가짜 실행기: 보낸 코드(어느 언어든)에 정답 표지(상품별 10원 단위 버림 "/ 10 * 10", 합계 버림 "/ 1000 * 10", 결제액 "total() - used")가 있는지 보고
     * 명령을 직접 계산해 사례마다 출력을 준다(OutputCases 실행기 응답 모양). 코드에 COMPILE_ERROR 가 있으면 컴파일 실패
     */
    static class FakeRunner implements CodeRunner {
        final List<Map<String, String>> calls = new ArrayList<>();
        boolean compileFails;
        boolean flaky;
        private int runs;

        @Override
        public synchronized RunResult run(Map<String, String> sources) {
            calls.add(sources);
            runs++;
            if (compileFails || sources.values().stream().anyMatch(v -> v.contains("COMPILE_ERROR"))) {
                return new RunResult(false, List.of("[ERROR] src/order/OrderCheckout.java:3: error: cannot find symbol"), 0, 1, List.of(), List.of(), 10);
            }
            boolean fixed = sources.values().stream().anyMatch(v -> v.contains("/ 10 * 10"));
            boolean floor = sources.values().stream().anyMatch(v -> v.contains("/ 1000 * 10"));
            boolean payable = sources.values().stream().anyMatch(v -> v.contains("total() - used"));
            List<TestCase> tests = new ArrayList<>();
            sources.forEach((path, input) -> {
                if (!OutputCases.isInput(path)) return;
                String name = path.substring("cases/".length(), path.length() - ".in".length());
                tests.add(new TestCase(name, true, simulate(input, fixed, floor, payable) + (flaky && runs % 2 == 0 ? "1\n" : ""), 0, ""));
            });
            return new RunResult(true, List.of(), tests.size(), 0, tests, List.of(), 10);
        }

        @Override
        public BuildResult build(Map<String, String> sources) {
            return new BuildResult(true, List.of(), List.of(), 1);
        }

        private static String simulate(String input, boolean fixed, boolean floor, boolean payable) {
            StringBuilder out = new StringBuilder();
            List<long[]> items = new ArrayList<>();
            for (String line : input.split("\n")) {
                List<String> t = OutputCaseService.tokens(line.strip());
                if (t == null || t.isEmpty()) continue;
                switch (t.getFirst()) {
                    case "ADD" -> items.add(new long[] {Long.parseLong(t.get(2)), Long.parseLong(t.get(3))});
                    case "POINTS" -> {
                        long total = 0, points = 0;
                        for (long[] i : items) {
                            total += i[0] * i[1];
                            points += i[0] * i[1] / 100 / 10 * 10;
                        }
                        out.append(fixed ? points : floor ? total / 1000 * 10 : Math.round(total * 0.01)).append('\n');
                    }
                    case "PAYABLE" -> {
                        long total = 0;
                        for (long[] i : items) total += i[0] * i[1];
                        out.append(payable ? String.valueOf(total - Long.parseLong(t.get(1))) : "ERROR").append('\n');
                    }
                    default -> out.append("ERROR\n");
                }
            }
            return out.toString();
        }
    }
}
