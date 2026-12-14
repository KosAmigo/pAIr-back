package com.pair.domain.taskgen.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.ai.ModelClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 마무리 수정 평가(돈이 든다). PAIR_FINALFIX_EVAL=export,run (쉼표로 단계 선택) 일 때만 돈다.
 * export: 운영 RDS 에서 실패한 비개발 과제(task_code 있음, 남은 fail 이 허용 목록뿐)의 본문을 읽기만 해 사본 파일로 저장(DB 는 고치지 않는다).
 * run: 사본에 에이전트를 한 번 돌리고 코드 검사를 다시 돌려 표로 쓴다. agent_runs 는 DB 에 쓰지 않는다(가짜 저장소).
 * 산출물은 ../pilot-data/final-fix-eval/ 에만 둔다(커밋 안 함). 비용 한도: Anthropic 5달러 중 4.5달러에서 멈춤, OpenAI 는 부르지 않는다
 */
@SpringBootTest(properties = {"spring.main.lazy-initialization=true", "pair.scoring.recovery-enabled=false", "spring.flyway.enabled=false"})
@EnabledIfEnvironmentVariable(named = "PAIR_FINALFIX_EVAL", matches = ".+")
@Tag("slow")
class GenFixFinalEvalLiveTest {

    static final Path DIR = Path.of("..", "pilot-data", "final-fix-eval").toAbsolutePath().normalize();
    static final double COST_STOP = 4.5;
    /** 12-02 쯤 저장된 작업에 남아 있는 옛 모양 검사 이름(지금은 구조와 문체 둘로 나뉨). 평가에서만 같은 검사로 본다 */
    static final String LEGACY_SHAPE = "문단이 짧고 문장 시작이 반복되지 않음";
    static final Pattern NUMBERED_HEADING = Pattern.compile("^\\d+\\.\\s+\\S.{0,38}$");

    @MockitoBean JavaMailSender mail;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper mapper;
    @Autowired ModelClient client;
    @Autowired AgentDefinitionService defs;
    @Autowired TaskFixCheckService checks;
    @Autowired TaskFixRewriteService rewriter;
    @Autowired TaskGenProperties props;

    @Test
    void evaluate() throws Exception {
        String stages = System.getenv("PAIR_FINALFIX_EVAL");
        Files.createDirectories(DIR);
        if (stages.contains("export")) export();
        if (stages.contains("run")) run();
    }

    // ---- export (RDS 읽기만)

    void export() throws Exception {
        GenFixService probe = new GenFixService(null, "off", String.join(";", GenFixService.DEFAULT_CHECKS) + ";" + LEGACY_SHAPE);
        TaskFixSnapshotService snap = new TaskFixSnapshotService(db);
        List<Map<String, Object>> jobs = db.queryForList("select id, task_code, checks, cost_usd, created_at from task_gen_jobs where passed = false and task_code is not null "
                + "and (form::jsonb ->> 'track') = 'BIZ' order by created_at");
        System.out.println("[final-fix-eval] 실패 비개발 작업 " + jobs.size() + "개");
        List<Map<String, Object>> picked = new ArrayList<>();
        for (Map<String, Object> j : jobs) {
            JsonNode arr = mapper.readTree(String.valueOf(j.get("checks")));
            List<GenCheckResultDto> fails = new ArrayList<>();
            for (JsonNode c : arr) {
                String level = c.path("level").asText("fail");
                if (!c.path("ok").asBoolean() && "fail".equals(level)) fails.add(new GenCheckResultDto(c.path("name").asText(), false, c.path("detail").asText(""), level));
            }
            boolean ok = probe.eligible(fails);
            System.out.println("[final-fix-eval] " + j.get("task_code") + " " + (ok ? "대상" : "제외") + " " + fails.stream().map(GenCheckResultDto::name).toList());
            if (!ok) continue;
            String code = (String) j.get("task_code");
            TaskFixTaskDto task = snap.build(code);
            if (task == null) continue;
            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("code", code);
            rec.put("jobId", String.valueOf(j.get("id")));
            rec.put("failed", fails.stream().map(c -> Map.of("name", c.name(), "detail", c.detail() == null ? "" : c.detail())).toList());
            rec.put("task", markdown(task));
            picked.add(rec);
        }
        Files.writeString(DIR.resolve("candidates.json"), mapper.copy().enable(SerializationFeature.INDENT_OUTPUT).writeValueAsString(picked), StandardCharsets.UTF_8);
        System.out.println("[final-fix-eval] 평가 대상 " + picked.size() + "개");
    }

    /** 저장된 쪽 글(소제목 기호 없음)을 에이전트와 검사가 읽는 마크다운으로 옮긴다: 첫 줄은 #, "1. 요약" 꼴 줄은 ## */
    static TaskFixTaskDto markdown(TaskFixTaskDto t) {
        List<TaskFixDocDto> docs = new ArrayList<>();
        for (TaskFixDocDto d : t.docs()) {
            if (d.pseudo() || !d.path().toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) {
                docs.add(d);
                continue;
            }
            // 저장된 쪽은 PDF 가 나눈 쪽이라 소제목과 본문이 갈리므로, 문서 하나를 한 쪽 마크다운으로 합친다
            List<String> lines = new ArrayList<>();
            boolean inTable = false;
            boolean inTalk = false;
            boolean minutes = d.path().contains("회의록");
            for (int i = 0; i < d.pages().size(); i++) {
                String[] ls = d.pages().get(i).split("\\R", -1);
                int from = i == 0 ? 1 : 0; // 저장된 첫 줄은 PDF 가 찍은 문서 제목이고, 마크다운 원문에는 제목 줄이 없다(머리 정보가 맨 앞)
                for (int k = from; k < ls.length; k++) {
                    String l = ls[k];
                    String s = l.strip();
                    boolean row = s.startsWith("|");
                    if (row && !inTable) { // 표 첫 줄 뒤에 마크다운 구분 줄을 넣는다(PDF 글에는 구분 줄이 없다)
                        lines.add(l);
                        lines.add("|" + "---|".repeat(Math.max(1, s.replaceAll("^\\||\\|$", "").split("\\|", -1).length)));
                    } else if (NUMBERED_HEADING.matcher(s).matches() && !s.matches(".*[.다요함됨]$")) {
                        lines.add("## " + s);
                        inTalk = s.contains("논의");
                    } else if (minutes && inTalk && s.matches("^-\\s[가-힣A-Za-z0-9]+\\s[가-힣]{2,4}: .+")) { // 회의록 발언은 "- **부서 이름**: 내용" 으로 원문에 있었다
                        int c = s.indexOf(": ");
                        lines.add("- **" + s.substring(2, c) + "**" + s.substring(c));
                    } else lines.add(l);
                    inTable = row;
                }
            }
            // 메일 같은 문서는 PDF 에 "문서 종류" 줄이 찍히지 않지만 마크다운 원문에는 머리 정보 첫 줄로 있었다
            if (lines.stream().noneMatch(l -> l.strip().startsWith("문서 종류:"))) {
                String kind = DocKindService.guess(d.path().substring(d.path().lastIndexOf('/') + 1));
                if (kind != null) lines.addFirst("문서 종류: " + kind);
            }
            docs.add(d.withPages(List.of(String.join("\n", lines))));
        }
        return new TaskFixTaskDto(t.taskCode(), t.track(), docs, t.questionSources(), t.filePaths(), t.protectedTexts());
    }

    static boolean isMeta(String line) {
        return PdfMarkdownService.META_KEYS.stream().anyMatch(key -> line.startsWith(key + ":"));
    }

    // ---- run

    void run() throws Exception {
        AgentRunRepository runs = mock(AgentRunRepository.class);
        AgentStepRepository steps = mock(AgentStepRepository.class);
        when(runs.save(any())).thenAnswer(i -> i.getArgument(0));
        when(steps.save(any())).thenAnswer(i -> i.getArgument(0));
        AgentRunnerService runner = new AgentRunnerService(defs, List.of(), client, new AgentSchemaService(), runs, steps, mapper);
        TaskFixAgentService agent = new TaskFixAgentService(runner, defs, checks, rewriter, props, 40, 0.6, 6, 0.25);
        GenFixService fix = new GenFixService(agent, "on", "");
        JsonNode cands = mapper.readTree(Files.readString(DIR.resolve("candidates.json")));
        StringBuilder md = new StringBuilder("| 과제 | 남은 실패 | 에이전트 | 코드 검사 재통과 | 사실 훼손 | 바뀐 글자 | 비용 |\n| --- | --- | --- | --- | --- | --- | --- |\n");
        double spent = 0;
        int n = 0, passed = 0, damaged = 0;
        for (JsonNode c : cands) {
            if (spent > COST_STOP) {
                md.append("| ").append(c.path("code").asText()).append(" | | 비용 한도로 건너뜀 | | | | |\n");
                continue;
            }
            n++;
            String code = c.path("code").asText();
            TaskFixTaskDto before = mapper.treeToValue(c.path("task"), TaskFixTaskDto.class);
            List<GenCheckResultDto> failed = new ArrayList<>();
            List<String> detailAll = new ArrayList<>();
            for (JsonNode f : c.path("failed")) {
                failed.add(new GenCheckResultDto(f.path("name").asText(), false, f.path("detail").asText(), "fail"));
                detailAll.add(f.path("detail").asText());
            }
            GenFixService.Attempt a = fix.attempt(before, failed);
            spent += a.costUsd();
            Files.writeString(DIR.resolve(code + "-before.md"), dump(before), StandardCharsets.UTF_8);
            String still = "-";
            String dmg = "-";
            int changed = 0;
            if (a.fixed() != null) {
                Files.writeString(DIR.resolve(code + "-after.md"), dump(a.fixed()), StandardCharsets.UTF_8);
                List<String> damage = GenFixService.damage(before, a.fixed());
                changed = GenFixService.changedChars(before, a.fixed());
                List<String> stillFailing = recheck(failed, before, a.fixed());
                dmg = damage.isEmpty() ? "없음" : String.join(", ", damage);
                still = stillFailing.isEmpty() ? "전부 통과" : "남음: " + stillFailing;
                if (stillFailing.isEmpty() && damage.isEmpty()) passed++;
                if (!damage.isEmpty()) damaged++;
            }
            md.append("| ").append(code).append(" | ").append(failed.stream().map(GenCheckResultDto::name).map(s -> s.length() > 14 ? s.substring(0, 14) : s).toList()).append(" | ")
                    .append(a.record().get("outcome")).append(" | ").append(still).append(" | ").append(dmg).append(" | ").append(changed).append(" | $")
                    .append(String.format("%.3f", a.costUsd())).append(" |\n");
            System.out.println("[final-fix-eval] " + code + " " + a.record() + " still=" + still + " damage=" + dmg + " 누적 $" + spent);
        }
        md.append("\n대상 ").append(n).append("개, 재통과와 훼손 0 ").append(passed).append("개, 훼손 ").append(damaged).append("개, 총 비용 $").append(String.format("%.3f", spent)).append('\n');
        Files.writeString(DIR.resolve("summary.md"), md, StandardCharsets.UTF_8);
        System.out.println(md);
    }

    static final Pattern DENSITY_AVG = Pattern.compile("필요한 문서 평균 ([\\d.]+)");
    static final Pattern DENSITY_DOCS = Pattern.compile("아래인 필요한 문서: \\[(.*?)]");
    static final Pattern M6_SIZE = Pattern.compile("자료 전체 (\\d+)자가");
    static final Pattern M6_MIN = Pattern.compile("1\\.5배\\((\\d+)자\\)");

    /** 원래 실패한 검사를 사본에서 다시 돌려 아직 남은 이름. 코드로 다시 잴 수 있는 검사만 잰다(M6, 숫자 밀도는 저장된 수치에 증감을 더해 어림) */
    List<String> recheck(List<GenCheckResultDto> failed, TaskFixTaskDto before, TaskFixTaskDto after) {
        List<BizDraftDto.DocDraft> docs = pdfDocs(after);
        List<String> pages = docs.stream().flatMap(d -> d.pages().stream()).toList();
        String brief = after.docs().stream().filter(TaskFixDocDto::pseudo).flatMap(d -> d.pages().stream()).reduce("", (x, y) -> x + "\n" + y);
        List<String> out = new ArrayList<>();
        for (GenCheckResultDto f : failed) {
            String base = f.name().replace(BizPipelineService.FILLER_SUFFIX, "");
            boolean ok;
            switch (base) {
                case BizCheckService.SHAPE_LAYOUT, BizCheckService.SHAPE_STYLE, LEGACY_SHAPE -> {
                    var shape = BizCheckService.shapeChecks(docs, p -> DocKindService.guess(p.substring(p.lastIndexOf('/') + 1)));
                    ok = shape.stream().filter(s -> LEGACY_SHAPE.equals(base) || s.name().equals(base)).allMatch(GenCheckResultDto::ok);
                }
                case TaskPipelineService.DUPLICATE_CHECK -> ok = TaskWritingService.duplicateCheck(pages, brief, null).ok();
                case TaskWritingService.CIRCULAR_CHECK -> ok = TaskWritingService.circularCheck(docs.stream().map(d -> String.join("\n", d.pages())).toList()).ok();
                case TaskPipelineService.M6_TOTAL_CHECK -> {
                    Matcher size = M6_SIZE.matcher(f.detail()), min = M6_MIN.matcher(f.detail());
                    int delta = chars(after) - chars(before);
                    ok = size.find() && min.find() && Integer.parseInt(size.group(1)) + delta >= Integer.parseInt(min.group(1));
                }
                default -> {
                    Matcher avg = DENSITY_AVG.matcher(f.detail()), names = DENSITY_DOCS.matcher(f.detail());
                    ok = false;
                    if (avg.find() && names.find()) {
                        double floor = 0.6 * Double.parseDouble(avg.group(1));
                        ok = true;
                        for (String path : names.group(1).split(",\\s*")) {
                            double d = density(after, path.strip());
                            if (d < floor) ok = false;
                        }
                    }
                }
            }
            if (!ok) out.add(f.name());
        }
        return out;
    }

    static List<BizDraftDto.DocDraft> pdfDocs(TaskFixTaskDto t) {
        return t.docs().stream().filter(d -> !d.pseudo() && d.path().toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")).map(d -> new BizDraftDto.DocDraft(d.path(), d.pages())).toList();
    }

    static int chars(TaskFixTaskDto t) {
        return pdfDocs(t).stream().mapToInt(d -> String.join("", d.pages()).length()).sum();
    }

    static double density(TaskFixTaskDto t, String path) {
        for (TaskFixDocDto d : t.docs()) {
            if (!d.path().equals(path)) continue;
            String text = String.join("\n", d.pages());
            long digits = text.chars().filter(Character::isDigit).count();
            return text.isEmpty() ? 0 : digits * 1000.0 / text.length();
        }
        return 0;
    }

    static String dump(TaskFixTaskDto t) {
        StringBuilder sb = new StringBuilder();
        for (TaskFixDocDto d : t.docs()) {
            sb.append("\n\n=== ").append(d.path()).append(" ===\n").append(String.join("\n--- 쪽 ---\n", d.pages()));
        }
        return sb.toString();
    }
}
