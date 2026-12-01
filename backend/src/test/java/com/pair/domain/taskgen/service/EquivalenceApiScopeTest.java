package com.pair.domain.taskgen.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** M8 API 비교 범위: 테스트가 부르는 공개 API 만 본다(Java 전용·접근자·상태 전환·필러 제외). 진짜 빠짐은 여전히 잡는다 */
class EquivalenceApiScopeTest {

    private static final String JAVA_SRC = """
            package shop;
            import java.time.LocalDate;
            public class Order {
                public record Line(String name, long price) {}
                public long total(long a, long b) { return a + b; }
                public long discount(long a) { return a; }
                public String getRoom() { return ""; }
                public void markDraft() {}
                public void save() {}
                @Override public boolean equals(Object o) { return true; }
                @Override public int hashCode() { return 1; }
                @Override public String toString() { return ""; }
            }
            """;
    private static final String FILLER = "package shop;\npublic class ReceptionLabelLayout {\n    public int width() { return 1; }\n    public String name() { return \"\"; }\n}\n";
    private static final String TEST = "package shop;\nclass OrderTest {\n    @Test void t() { Order o = new Order(); assertEquals(3L, o.total(1L, 2L)); assertEquals(1L, o.discount(1L)); }\n}\n";
    private static final String HIDDEN = "package shop;\nclass OrderHiddenTest {\n    @Test void h() { new Order().total(2L, 2L); }\n}\n";

    private static DevDraftDto draft(String filler) {
        List<FileDraft> files = new ArrayList<>(List.of(new FileDraft("src/shop/Order.java", JAVA_SRC), new FileDraft("test/shop/OrderTest.java", TEST)));
        if (filler != null) files.add(new FileDraft("src/shop/ReceptionLabelLayout.java", filler));
        return new DevDraftDto("t", "s", "c", "기능 구현", List.of("설명"), List.of("요구"), "답", files,
                List.of(new FileDraft("test/shop/OrderHiddenTest.java", HIDDEN)), List.of(), "쉬움", List.of());
    }

    private static DevDraftDto python(List<String> description, String src) {
        return new DevDraftDto("t", "s", "c", "기능 구현", description, List.of("요구"), "답",
                List.of(new FileDraft("src/shop/order.py", src)), List.of(), List.of(), "쉬움", List.of());
    }

    private static DevDraftDto python(String src) {
        return python(List.of("날짜 목록을 본다."), src);
    }

    @Test
    void onlyTestedPublicApiIsCompared() {
        EquivalenceCheckService.Shape s = EquivalenceCheckService.testedShape(draft(FILLER));
        assertEquals(Set.of("order"), s.types());
        assertEquals(Set.of("total/2", "discount/1"), s.callables());
    }

    @Test
    void javaOnlyMethodsAccessorsStateMethodsAndFillerAreIgnored() {
        GenCheckResultDto r = EquivalenceCheckService.api(draft(FILLER),
                python("class Order:\n    def total(self, a, b):\n        return a + b\n    def discount(self, a):\n        return a\n"));
        assertTrue(r.ok(), r.detail());
    }

    @Test
    void missingTestedMethodOrWrongParameterCountIsStillCaught() {
        DevDraftDto java = draft(FILLER);
        GenCheckResultDto missing = EquivalenceCheckService.api(java, python("class Order:\n    def total(self, a, b):\n        return a + b\n"));
        assertFalse(missing.ok());
        assertTrue(missing.detail().contains("discount/1"), missing.detail());
        GenCheckResultDto arity = EquivalenceCheckService.api(java,
                python("class Order:\n    def total(self, a):\n        return a\n    def discount(self, a):\n        return a\n"));
        assertFalse(arity.ok());
        assertTrue(arity.detail().contains("total/2"), arity.detail());
        GenCheckResultDto noType = EquivalenceCheckService.api(java, python("def total(a, b):\n    return a\ndef discount(a):\n    return a\n"));
        assertTrue(noType.ok(), "유틸 클래스는 모듈(파일 order.py)로 옮겨도 된다: " + noType.detail());
    }

    @Test
    void languageStandardTypeNamesInTheTextAreNotMentions() {
        DevDraftDto java = draft(FILLER);
        String src = "class Order:\n    def total(self, a, b):\n        return a\n";
        assertTrue(EquivalenceCheckService.mentions(java, python(List.of("LocalDate 와 BigDecimal 과 LocalDateTime 을 쓴다. Order 를 본다."), src)).ok());
        // 설계도의 클래스 이름이 설명에 나오는데 번역본에 없으면 여전히 잡는다
        GenCheckResultDto r = EquivalenceCheckService.mentions(java, python(List.of("ReceptionLabelLayout 를 본다."), src));
        assertFalse(r.ok());
        assertTrue(r.detail().contains("ReceptionLabelLayout"), r.detail());
    }

    @Test
    void fillerFilesAreOnlyTheSrcFilesNothingUses() {
        List<String> paths = TranslationService.fillerFiles(draft(FILLER)).stream().map(FileDraft::path).toList();
        assertEquals(List.of("src/shop/ReceptionLabelLayout.java"), paths);
        assertTrue(TranslationService.fillerFiles(draft(null)).isEmpty());
    }

    /** g35 에서 떨어졌던 세 과제의 Java 원본: Java 전용·접근자·필러를 빼면 테스트가 부르는 것만 만든 가짜 번역본이 통과하고, 하나 빼면 걸린다 */
    @Test
    void g35JavaSourcesPassWithTestedOnlyFakeTranslation() throws IOException {
        Path root = Path.of("..", "..", "taskgen-runs", "g35").toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) root = Path.of("..", "..", "..", "taskgen-runs", "g35").toAbsolutePath().normalize();
        assumeTrue(Files.isDirectory(root.resolve("employee-meal-allowance")), "g35 자료가 이 PC에 없음");
        for (String task : List.of("lab-consumable-support", "employee-meal-allowance", "sample-ledger-daily-count")) {
            Path dir = root.resolve(task).resolve("files");
            if (!Files.isDirectory(dir)) continue;
            List<FileDraft> files = new ArrayList<>(), hidden = new ArrayList<>();
            try (Stream<Path> w = Files.walk(dir)) {
                for (Path p : w.filter(Files::isRegularFile).filter(x -> x.toString().endsWith(".java")).toList()) {
                    String rel = dir.relativize(p).toString().replace('\\', '/');
                    if (rel.startsWith("_gen/")) continue;
                    String body = Files.readString(p, StandardCharsets.UTF_8);
                    if (rel.startsWith("src/") || rel.startsWith("test/")) files.add(new FileDraft(rel, body));
                    else hidden.add(new FileDraft("test/" + rel, body));
                }
            }
            DevDraftDto java = new DevDraftDto(task, "s", "c", "기능 구현", List.of("설명"), List.of("요구"), "답", files, hidden, List.of(), "쉬움", List.of());
            EquivalenceCheckService.Shape full = EquivalenceCheckService.shape(java), tested = EquivalenceCheckService.testedShape(java);
            assertTrue(tested.callables().size() < full.callables().size(), task + ": 비교 대상이 줄지 않음");
            assertTrue(tested.callables().stream().noneMatch(c -> c.startsWith("equals/") || c.startsWith("hashcode/") || c.startsWith("tostring/")), task);
            StringBuilder py = new StringBuilder();
            for (String t : tested.types()) py.append("class ").append(t).append(":\n    pass\n");
            for (String c : tested.callables()) {
                int n = Integer.parseInt(c.substring(c.lastIndexOf('/') + 1));
                String params = String.join(", ", Collections.nCopies(n, "a"));
                py.append("def ").append(c, 0, c.lastIndexOf('/')).append('(').append(params).append("):\n    pass\n");
            }
            GenCheckResultDto r = EquivalenceCheckService.api(java, python(py.toString()));
            assertTrue(r.ok(), task + ": " + r.detail());
            if (!tested.callables().isEmpty()) {
                String drop = tested.callables().iterator().next();
                String name = drop.substring(0, drop.lastIndexOf('/'));
                String without = py.toString().replaceAll("def " + Pattern.quote(name) + "\\([^)]*\\):\\n    pass\\n", "");
                assertFalse(EquivalenceCheckService.api(java, python(without)).ok(), task + ": 빠진 메서드를 못 잡음");
            }
        }
    }
}
