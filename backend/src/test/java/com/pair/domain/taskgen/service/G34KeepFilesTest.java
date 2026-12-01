package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * g34 에서 사람이 KEEP 으로 본 과제 3개(subscription·partner·agency)의 실제 파일(taskgen-runs/g34)에 g34 새 검사를 돌려 좋은 과제를 죽이지 않는지 본다.
 * 파일이 없는 컴퓨터(CI)에서는 건너뛴다. 새 검사 중 다시 만들기를 부르는 것은 날짜 마스크(실패를 줄이는 쪽)뿐이고, 나머지는 경고다
 */
@Tag("slow")
class G34KeepFilesTest {

    private static final Path ROOT = Path.of("..", "..", "taskgen-runs", "g34");
    private static final Pattern DATE_PART = Pattern.compile("(19|20)\\d{2}[-./]\\s*\\d{1,2}[-./]\\s*\\d{1,2}|\\d{1,2}월\\s*\\d{1,2}일|\\d{1,2}:\\d{2}");

    /** pages.txt: "path=… | page_no=N | text=…" 줄들(쪽 글에 줄바꿈이 있으면 다음 path= 까지 이어 붙인다) → 문서별 쪽 목록 */
    private static Map<String, List<String>> docs(Path dir) throws IOException {
        Map<String, List<String>> out = new LinkedHashMap<>();
        String all = Files.readString(dir.resolve("pages.txt"), StandardCharsets.UTF_8);
        var m = Pattern.compile("(?m)^path=(.*?) \\| page_no=(\\d+) \\| text=").matcher(all);
        List<int[]> starts = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        while (m.find()) {
            starts.add(new int[] {m.start(), m.end()});
            paths.add(m.group(1));
        }
        for (int i = 0; i < starts.size(); i++) {
            int end = i + 1 < starts.size() ? starts.get(i + 1)[0] : all.length();
            out.computeIfAbsent(paths.get(i), k -> new ArrayList<>()).add(all.substring(starts.get(i)[1], end).strip());
        }
        return out;
    }

    private static List<BlueprintDto.Table> csvTables(Path dir) throws IOException {
        List<BlueprintDto.Table> out = new ArrayList<>();
        Path csvDir = dir.resolve("files").resolve("자료");
        if (!Files.isDirectory(csvDir)) return out;
        try (Stream<Path> s = Files.list(csvDir)) {
            for (Path p : s.filter(x -> x.toString().endsWith(".csv")).toList()) {
                List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
                List<List<String>> rows = new ArrayList<>();
                for (String l : lines.subList(1, lines.size())) rows.add(List.of(l.split(",", -1)));
                out.add(new BlueprintDto.Table("자료/" + p.getFileName(), List.of(lines.getFirst().split(",", -1)), rows));
            }
        }
        return out;
    }

    @Test
    @DisplayName("g34 KEEP 3개: 새 검사가 날짜 조각을 숫자로 잡지 않고, 군더더기 새 검사는 경고뿐(다시 만들기를 부르지 않음)")
    void keepTasksSurviveNewChecks() throws IOException {
        assumeTrue(Files.isDirectory(ROOT), "taskgen-runs/g34 가 없는 컴퓨터");
        int checked = 0;
        for (String task : List.of("subscription-delivery-review", "partner-renewal-review", "agency-promotion-settlement")) {
            Path dir = ROOT.resolve(task);
            assumeTrue(Files.exists(dir.resolve("pages.txt")), task + " 없음");
            Map<String, List<String>> docs = docs(dir);
            assertThat(docs).isNotEmpty();
            // 날짜: 문서 속 날짜 모양 조각은 숫자표에 없다고 실패 처리되지 않는다(문서의 다른 숫자는 이 시험에서 모르므로 날짜 조각만 본다)
            var base = TaskPipelineServiceTest.bizBlueprint();
            BlueprintDto bp = new BlueprintDto(base.title(), base.summary(), base.code(), base.category(), base.competencies(), base.scenario(), base.api(), base.facts(), base.examples(),
                    base.flaws(), base.judgments(), base.trapKeywords(), base.conclusion(), csvTables(dir), base.figures(), base.docs(), base.questionPlan(), base.cases(), List.of(), List.of());
            List<BizDraftDto.DocDraft> drafts = docs.entrySet().stream().map(e -> new BizDraftDto.DocDraft(e.getKey(), e.getValue())).toList();
            var numbers = BizNumbersService.documentsCheck(bp, drafts);
            for (var dateMatch : DATE_PART.matcher(String.join("\n", docs.values().stream().flatMap(List::stream).toList())).results().toList()) {
                String part = dateMatch.group();
                assertThat(numbers.detail()).as(task + " 날짜 조각 " + part).doesNotContain(part + "(");
            }
            // 문서 종류별 말투: 경고뿐
            var voice = DocKindService.voiceCheck(new BlueprintDto(base.title(), base.summary(), base.code(), base.category(), base.competencies(), base.scenario(), base.api(), base.facts(), base.examples(),
                    base.flaws(), base.judgments(), base.trapKeywords(), base.conclusion(), csvTables(dir), base.figures(),
                    drafts.stream().map(d -> new BlueprintDto.Doc(d.path(), "")).toList(), base.questionPlan(), base.cases(), List.of(), List.of()), drafts);
            assertThat(voice.needsRegeneration()).as(task + " 말투").isFalse();
            System.out.println("[g34 keep] " + task + " 말투 경고=" + !voice.ok() + " " + voice.detail());
            // 군더더기 새 검사: 경고 등급이라 다시 만들기를 부르지 않는다
            for (var doc : docs.entrySet()) {
                var r = TaskWritingService.fillerCheck(String.join("\n", doc.getValue()));
                assertThat(r.needsRegeneration()).as(task + " " + doc.getKey()).isFalse();
                System.out.println("[g34 keep] " + task + " " + doc.getKey() + " 군더더기 경고=" + !r.ok() + " 틀=" + TaskWritingService.repeatedFrame(String.join("\n", doc.getValue())).size()
                        + " 부정문=" + TaskWritingService.appendedNegations(String.join("\n", doc.getValue())).size());
            }
            checked++;
        }
        assertThat(checked).isEqualTo(3);
    }
}
