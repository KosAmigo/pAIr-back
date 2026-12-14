package com.pair.domain.taskgen.service;

import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.SoloBizAnswerDto;
import com.pair.domain.taskgen.dto.SoloBizItemDto;
import com.pair.global.config.PairProperties;
import com.pair.global.config.TaskGenProperties;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

/**
 * 참고 지표(BIZ) "AI 단독 풀이" (기준 문서 pAIr-docs 설계/좋은_과제_기준.md 3장 참고 지표). 합격·불합격이 아니라 기록이라 절대 fail 이 아니다.
 * 응시자가 하듯 과제 설명·요구사항·자료(PDF 글, CSV)·문항을 응시 화면과 같은 AI 모델에 그대로 붙여 넣어 한 번에 답하게 하고,
 * 그 답을 손대지 않고 채점해 함정 문항을 모두 맞히면 "숨은 결함을 잡음", 하나라도 틀리면 "지나침"으로 기록한다.
 * AI 호출이 실패해도 warn(생성을 막지 않는다). 다른 fail 검사가 모두 통과한 뒤에만 1회 돈다(BizTaskGeneratorService.afterChecks).
 * <p>
 * 함정 문항: 모든 단답형(문항마다 흔한 오답=함정에 빠진 값이 있다) + 보기가 trap.correctConclusion·wrongConclusion 과 같은 결론 객관식(M3).
 * 기존 "다른 회사 모델이 풀기"(BizCheckService.SOLVE)는 M1(풀 수 있는지)이고 이 기록과 별개다.
 */
@Component
public class BizSoloSolveService {

    /** 옛 이름은 "AI 답을 그대로 내면 함정에 걸림"(M5 필수 조건이던 때). 프런트는 이 이름을 따로 쓰지 않는다 */
    static final String NAME = "참고: AI 단독 풀이";
    /** 같은 모델에 필요한 자료만 붙여 준 풀이: 놓침이 '자료 고르기' 때문인지 '함정' 때문인지 나눠 본다 */
    static final String NEEDED_NAME = "참고: AI 단독 풀이(필요한 자료만)";
    static final String REQUEST = "위 문항에 답해 주세요. 기획안이나 보고서 같은 글은 쓰지 말고 문항에만 답하세요. "
            + "answers 에 문항마다 {\"no\": 문항 번호, \"answer\": 답} 한 개씩 담아 주세요. 객관식 answer 는 보기 번호, 단답형 answer 는 문항이 정한 단위의 숫자만 쓰세요.";
    static final String UNMATCHED = "AI 의 답을 문항에 맞출 수 없어 확인하지 못했어요(문항 번호가 맞지 않거나 빠짐)";

    /** answers 는 AI 가 낸 답(호출이 실패했으면 빈 목록) */
    public record Result(GenCheckResultDto check, long inputTokens, long outputTokens, List<String> answers) {}

    private final TaskGenAiService ai;
    private final TaskGenProperties props;
    private final PairProperties pair;

    private final SoloAgentService agent;

    @org.springframework.beans.factory.annotation.Autowired
    public BizSoloSolveService(TaskGenAiService ai, TaskGenProperties props, PairProperties pair, SoloAgentService agent) {
        this.ai = ai;
        this.props = props;
        this.pair = pair;
        this.agent = agent;
    }

    /** 에이전트 없이(테스트·옛 코드) */
    public BizSoloSolveService(TaskGenAiService ai, TaskGenProperties props, PairProperties pair) {
        this(ai, props, pair, null);
    }

    public boolean disabled() {
        return !props.soloEnabled();
    }

    /** 응시자가 AI 에 붙여 넣을 만한 글(제한 없이 자료 전부). 정답, 계산식, 체크리스트, 함정 정보는 넣지 않는다 */
    static String prompt(BizDraftDto d) {
        return prompt(d, (AiLimitsDto) null);
    }

    /** limits 가 있으면 자료를 앞에서부터 붙이되 첨부 개수·맥락 글자 한도까지만 붙인다(E6, 고르지 않는 풀이) */
    static String prompt(BizDraftDto d, AiLimitsDto limits) {
        return prompt(d, SoloLimitService.attach(materials(d), limits));
    }

    /** 과제 글(설명·요구사항·문항, 자료 없음). 고르기 질문에 쓴다 */
    static String taskText(BizDraftDto d) {
        StringBuilder sb = new StringBuilder();
        sb.append("[설명]\n").append(String.join("\n", d.description())).append("\n\n[요구사항]\n");
        for (String r : d.requirements()) sb.append("- ").append(r).append('\n');
        appendQuestions(sb, d);
        return sb.toString();
    }

    private static void appendQuestions(StringBuilder sb, BizDraftDto d) {
        sb.append("\n[문항]\n");
        int n = 1;
        for (var q : d.questions()) {
            sb.append("Q").append(n++).append(". (").append(q.type() == BizDraftDto.Type.SINGLE ? "객관식" : "단답형").append(") ").append(q.content()).append('\n');
            if (q.type() == BizDraftDto.Type.SINGLE) {
                for (int j = 0; j < q.choices().size(); j++) sb.append("  ").append(j + 1).append(") ").append(q.choices().get(j).content()).append('\n');
            }
        }
    }

    /** 붙인 자료로 풀이 질문을 만든다 */
    static String prompt(BizDraftDto d, SoloLimitService.Attached attached) {
        StringBuilder sb = new StringBuilder();
        sb.append("[설명]\n").append(String.join("\n", d.description())).append("\n\n[요구사항]\n");
        for (String r : d.requirements()) sb.append("- ").append(r).append('\n');
        for (var m : attached.attached()) sb.append(m.text());
        appendQuestions(sb, d);
        return sb.append('\n').append(REQUEST).toString();
    }

    /** 붙일 자료(문서 → CSV 순서, 파일 하나가 첨부 하나). 문서는 쪽마다 머리글을 붙인다 */
    static List<SoloLimitService.Material> materials(BizDraftDto d) {
        List<SoloLimitService.Material> out = new ArrayList<>();
        for (var doc : d.documents()) {
            StringBuilder t = new StringBuilder();
            for (int i = 0; i < doc.pages().size(); i++) {
                t.append("\n[자료 ").append(doc.path()).append(' ').append(i + 1).append("쪽]\n").append(doc.pages().get(i)).append('\n');
            }
            out.add(new SoloLimitService.Material(doc.path(), t.toString()));
        }
        for (var f : d.csvFiles()) out.add(new SoloLimitService.Material(f.path(), "\n[자료 " + f.path() + "]\n" + f.content() + "\n"));
        return out;
    }

    private static final java.util.regex.Pattern Q_NUMBER = java.util.regex.Pattern.compile("Q\\s*(\\d+)");

    /**
     * 함정이 걸린 문항의 번호(0부터). 숨은 결함의 caughtBy("Q3, 결론")만 본다(12차 426: 모든 단답형을 세면 함정 문항 Q1이 빠지고 비함정 단답이 함정으로 기록됐다).
     * "결론"이면 결론 문구와 같은 보기를 가진 객관식을 더한다. 숨은 결함이 없거나 caughtBy 가 문항을 가리키지 않는 옛 과제는 모든 단답형 + 결론 문구 객관식으로 센다
     */
    static List<Integer> trapQuestions(BizDraftDto d) {
        java.util.Set<Integer> caught = new java.util.TreeSet<>();
        boolean conclusion = false, named = false;
        for (var f : d.hiddenFlaws() == null ? List.<com.pair.domain.taskgen.dto.DevDraftDto.HiddenFlaw>of() : d.hiddenFlaws()) {
            if (f == null || f.caughtBy() == null) continue;
            var m = Q_NUMBER.matcher(f.caughtBy());
            while (m.find()) {
                int idx = Integer.parseInt(m.group(1)) - 1;
                if (idx >= 0 && idx < d.questions().size()) { caught.add(idx); named = true; }
            }
            if (f.caughtBy().contains("결론")) { conclusion = true; named = true; }
        }
        String right = normalize(d.trap() == null ? null : d.trap().correctConclusion());
        String wrong = normalize(d.trap() == null ? null : d.trap().wrongConclusion());
        List<Integer> out = new ArrayList<>();
        List<Double> trapValues = BizCheckService.trapValues(d);
        for (int i = 0; i < d.questions().size(); i++) {
            var q = d.questions().get(i);
            boolean sameAsConclusion = q.type() != BizDraftDto.Type.SHORT && q.choices().stream().anyMatch(c -> sameText(normalize(c.content()), right) || sameText(normalize(c.content()), wrong));
            // 13차: 객관식 보기에 함정 값(흔한 오답, 함정에 빠진 결론의 숫자)이 있으면 그 문항도 같은 함정 문항이다(445 Q1, 447 Q1)
            boolean hasTrapChoice = q.type() != BizDraftDto.Type.SHORT && q.choices().stream().anyMatch(c -> BizCheckService.numbersIn(c.content()).stream().anyMatch(n -> n >= 10 && trapValues.stream().anyMatch(t -> BizCheckService.close(n, t))));
            if (named ? caught.contains(i) || (conclusion && sameAsConclusion) || hasTrapChoice : q.type() == BizDraftDto.Type.SHORT || sameAsConclusion) out.add(i);
        }
        return out;
    }

    private static boolean sameText(String choice, String conclusion) {
        if (choice.length() < 4 || conclusion.length() < 4) return false;
        return choice.contains(conclusion) || conclusion.contains(choice);
    }

    private static String normalize(String s) {
        return s == null ? "" : s.replaceAll("[\\s\\p{Punct}。、·…]+", "").toLowerCase();
    }

    /** 단독 풀이가 실제로 쓰는 모델(solo-model 이 비면 응시자 AI 모델). report details 에 남긴다 */
    String modelName() {
        return props.soloModel() == null || props.soloModel().isBlank() ? pair.assistant().model() : props.soloModel();
    }

    /** 함정 문항을 모두 맞히면 "잡음", 하나라도 틀리면 "지나침"을 기록한다(항상 ok, warn 등급) */
    public Result run(BizDraftDto d) {
        return run(d, null);
    }

    /** 이 서비스가 부른 모델 호출의 비용을 작업 비용에 더한다(StageCallService 를 거치지 않는 호출이라 따로 센다) */
    private void charge(String model, long inputTokens, long outputTokens) {
        JobCallService.addCurrentCost(StageCallService.cost(props, new StageUsageDto("SOLO", model, pair.assistant().reasoningEffort(), inputTokens, outputTokens, 0)));
    }

    /** limits: 과제의 AI 제한(E6). null 이면 자료를 제한 없이 모두 붙인다 */
    public Result run(BizDraftDto d, AiLimitsDto limits) {
        String model = modelName();
        String system = pair.assistant().systemPrompt() == null ? "" : pair.assistant().systemPrompt();
        // pair.agent.solo-solver.enabled: 응시자 흉내 에이전트가 도구로 자료를 열어 푼다. 못 풀면(예산 초과·호출 실패) 아래 한 번 풀이로 바꾼다
        String agentFail = "";
        if (agent != null && agent.enabled()) {
            SoloAgentService.BizSolve s = agent.solveBiz(d, limits);
            charge(model, s.solve().inputTokens(), s.solve().outputTokens());
            if (s.solve().decided() && !s.items().isEmpty()) {
                return gradeItems(d, s.items(), s.solve().note(), NAME, s.solve().inputTokens(), s.solve().outputTokens());
            }
            agentFail = "풀어 보기 에이전트가 끝내지 못해(" + (s.solve().decided() ? "답 없음" : s.solve().reason()) + ") 한 번 풀이로 바꿈. ";
            return runOneShot(d, limits, model, system, agentFail, s.solve().inputTokens(), s.solve().outputTokens());
        }
        return runOneShot(d, limits, model, system, agentFail, 0, 0);
    }

    private Result runOneShot(BizDraftDto d, AiLimitsDto limits, String model, String system, String agentFail, long inBefore, long outBefore) {
        JobCallService.checkCanceled();
        SoloLimitService.Picked picked = SoloLimitService.pick(ai, model, system, (int) pair.assistant().maxOutputTokens(), pair.assistant().reasoningEffort(), taskText(d), materials(d), limits);
        charge(model, picked.inputTokens(), picked.outputTokens());
        return answer(d, picked.attached(), agentFail + SoloLimitService.note(picked, limits), NAME, picked.inputTokens() + inBefore, picked.outputTokens() + outBefore);
    }

    /*
     * needed 는 관련 적은 자료를 뺀 초안(FillerService.withoutFillers). 고르기 없이 필요한 자료를 모두 붙여 같은 모델로 푼다(M6 으로 한도 안).
     * 여기서도 틀리면 함정 자체가 통한 것, 여기서는 맞히고 run 에서만 틀리면 자료 고르기에서 막힌 것이다
     */
    /** 필요한 자료를 다 붙였는데도 "자료 부족"이라고 답한 문항이 있으면 실패(자료만으로 정답이 안 정해짐 → WRITING) */
    static final String NO_DATA_NAME = "필요한 자료만으로 답이 정해짐";
    private static final java.util.regex.Pattern NO_DATA = java.util.regex.Pattern.compile(
            "자료\\s*[가이]?\\s*(부족|없)|정보\\s*[가이]?\\s*(부족|없)|(제시|나와\\s*있지|주어지지)\\s*않|(계산|판단|알|확인|산출)\\S*\\s*수\\s*없");

    /**
     * 필요한 자료만 붙인 풀이의 답 중 "자료 부족"류 답의 문항을 실패로 낸다. 없으면 null(검사 결과를 더하지 않음).
     * 정답 키가 자료에 없는 '변경안'을 전제로 계산했는데 일관성 경고로만 남고 통과했다. 이 풀이는 그 문항에만 "자료 부족"이라고 답했다
     */
    static GenCheckResultDto noData(List<String> answers) {
        if (answers == null) return null;
        List<String> bad = new ArrayList<>();
        for (int i = 0; i < answers.size(); i++) {
            String a = answers.get(i);
            if (a != null && NO_DATA.matcher(a).find()) bad.add("Q" + (i + 1) + "(AI 답 " + (a.length() > 60 ? a.substring(0, 60) + "…" : a) + ")");
        }
        return bad.isEmpty() ? null : new GenCheckResultDto(NO_DATA_NAME, false,
                "필요한 자료를 모두 붙였는데도 AI 가 자료가 없어 답할 수 없다고 한 문항: " + String.join(", ", bad)
                        + ". 문항이 전제로 하는 값·안(변경안, 계획 등)을 자료(문서·CSV)에 사실로 넣으세요.");
    }

    /** 필요한 자료를 다 붙인 풀이가 함정 문항을 모두 맞히면 설계도 부분 수정을 한 번 건다(그 뒤에도 맞히면 경고로 낮춘다). 함정 문항이 없거나 하나라도 틀리면 null */
    static final String TRAP_DODGED_NAME = "필요한 자료로 풀어도 함정이 통함";

    /**
     * 정답 해석(합계÷합계 회수율)이 AI 기본 계산과 같아 필요한 자료만 붙인 풀이가 함정을 모두 피했는데 경고로만 남고 통과했다.
     * 함정 자체가 안 통하는 과제라 자료 고르기 말고는 난이도가 없다(좋은_과제_기준 M3)
     */
    static GenCheckResultDto trapDodged(BizDraftDto d, List<String> answers) {
        if (answers == null) return null;
        List<Integer> traps = trapQuestions(d);
        if (traps.isEmpty()) return null;
        // 함정마다 따로 본다(M3): 설계도가 함정이 답을 바꾼다고 적은 문항(hiddenFlaws.caughtBy) 중 AI 가 맞힌 것만 다시 만든다.
        // 그런 문항이 하나도 안 맞혔어도 모든 함정 문항을 맞혔다면 옛 방식(전부 다시)으로 본다
        List<Integer> dodged = new ArrayList<>();
        boolean hasCaught = false;
        for (int no : BizCheckService.trapQuestionNumbers(d)) {
            int i = no - 1;
            if (i < 0 || i >= answers.size() || i >= d.questions().size()) continue;
            hasCaught = true;
            if (isRight(d.questions().get(i), answers.get(i))) dodged.add(i);
        }
        // 설계도가 함정 문항을 가리켰으면 그 문항만 지목한다(함정이 아닌 단답형까지 같은 근거 문장으로 고치라고 하지 않는다).
        // 가리킨 문항이 없을 때만 모든 함정 후보를 맞혔는지로 본다
        if (!hasCaught && traps.stream().allMatch(i -> i < answers.size() && isRight(d.questions().get(i), answers.get(i)))) dodged = traps;
        if (dodged.isEmpty()) return null;
        List<String> passed = new ArrayList<>();
        for (int i : dodged) passed.add("Q" + (i + 1) + "(AI 답 " + answers.get(i) + ")");
        // 새 주제로 다시 만들지 않고 그 함정 문항의 근거 사실 문장만 한 단계 추론이 되게 설계도 부분 수정을 한 번 건다(StagedRunService.redo).
        // 고친 뒤에도 맞히면 TaskGeneratorService 가 이 검사를 경고로 낮춰 남긴다(자료에 기록된 회사 정의(B9·B10)를 읽고 맞힌 정상 함정까지 떨어뜨리지 않으려고)
        String evidence = d.trap() == null || d.trap().evidence() == null ? "" : d.trap().evidence().strip();
        List<String> fixes = new ArrayList<>();
        for (String q : passed) {
            fixes.add("문항 " + q + " 의 함정 근거 문장" + (evidence.isEmpty() ? "" : "(" + (evidence.length() > 120 ? evidence.substring(0, 120) + "…" : evidence) + ")")
                    + "이 필요한 자료만 붙여도 한 번에 읽혀 AI 가 함정을 피했습니다. 그 문항의 함정 근거 사실 문장(flaws.evidence 와 같은 문장의 cases.basis)만 고치세요: "
                    + "규칙이나 확정 결과를 직접 말하지 말고, 다른 자료의 값과 함께 읽어야 뜻이 나오는 기록(지난 기간의 값, 시스템 이름, 표 칸의 출처)으로 바꿔 한 단계 추론이 남게 하세요. 지난 기간의 값은 지우지 말고 그대로 두며(M1), 열 이름이나 표 머리글이 정답을 가르지 않게 하세요. "
                    + "AI 가 함정을 피하지 못한 문항만 고치고 AI 가 걸린 함정 문항은 그대로 둡니다. 주제·표·문항·정답은 그대로 둡니다");
        }
        return new GenCheckResultDto(TRAP_DODGED_NAME, false, String.join(" / ", fixes)).withStages("BLUEPRINT");
    }

    /** 지난 값을 자료와 대조해 규칙을 가르는 함정 유형(경계 B7, 순서 B8, 실적 정의 B9, 집계 기준 B10, 단수 처리 B11) */
    private static final java.util.Set<String> PAST_VALUE_TRAPS = java.util.Set.of("B7", "B8", "B9", "B10", "B11");

    /**
     * 지난 값 대조형 함정은 지난 값이 문서에 꼭 있어야 해서(M1) 필요한 자료로 풀면 정직한 풀이도 규칙을 알아낸다. 고쳐도 계속 걸려 재시도만 낳으므로
     * 이 유형은 실패(설계도 부분 수정) 대신 참고 정보로 낮춘다. 함정이 통하는지는 AI 단독 풀이(파일 고르기)가 계속 본다. 다른 유형은 그대로 둔다
     */
    static GenCheckResultDto dodgedLevel(GenCheckResultDto dodged, String formTrap) {
        if (dodged == null || !PAST_VALUE_TRAPS.contains(BizFairnessService.trapCode(formTrap))) return dodged;
        return new GenCheckResultDto(dodged.name(), true, "참고(지난 값 대조형 함정이라 실패로 보지 않음): " + dodged.detail(), GenCheckResultDto.INFO);
    }

    public Result runNeeded(BizDraftDto needed) {
        return answer(needed, SoloLimitService.attach(materials(needed), null), "필요한 자료만 모두 붙임. ", NEEDED_NAME, 0, 0);
    }

    private Result answer(BizDraftDto d, SoloLimitService.Attached attached, String pickNote, String name, long inBefore, long outBefore) {
        String model = modelName();
        String system = pair.assistant().systemPrompt() == null ? "" : pair.assistant().systemPrompt();
        TaskGenAiService.Output<SoloBizAnswerDto> o;
        JobCallService.checkCanceled();
        try {
            o = ai.generate(model, system, prompt(d, attached), SoloBizAnswerDto.class, (int) pair.assistant().maxOutputTokens(), pair.assistant().reasoningEffort());
        } catch (RuntimeException e) {
            return new Result(unchecked(name, "모델 호출 실패: " + e.getMessage()), inBefore, outBefore, List.of());
        }
        charge(model, o.inputTokens(), o.outputTokens());
        long in = o.inputTokens() + inBefore, out = o.outputTokens() + outBefore;
        List<SoloBizItemDto> items = o.value() == null || o.value().answers() == null ? List.of() : o.value().answers();
        return gradeItems(d, items, pickNote, name, in, out);
    }

    /** 풀이가 낸 답(문항 번호 + 답)을 정답·함정과 맞춰 본다. 한 번 풀이와 에이전트 풀이가 같이 쓴다 */
    private Result gradeItems(BizDraftDto d, List<SoloBizItemDto> items, String pickNote, String name, long in, long out) {
        String model = modelName();
        if (items.isEmpty()) return new Result(unchecked(name, "풀이 모델이 답을 주지 않음"), in, out, List.of());
        List<String> answers = matchByNumber(items, d.questions().size());
        if (answers == null) {
            // 번호가 문항과 맞지 않거나 빠졌다: 틀림으로 세지 않고 확인하지 못한 것으로 둔다. 기록에는 받은 그대로 남긴다
            List<String> raw = items.stream().map(it -> it == null ? null : it.no() + ":" + it.answer()).toList();
            return new Result(new GenCheckResultDto(name, true, UNMATCHED, GenCheckResultDto.WARN), in, out, raw);
        }

        List<Integer> traps = trapQuestions(d);
        List<String> missed = new ArrayList<>(), passed = new ArrayList<>();
        for (int i : traps) {
            var q = d.questions().get(i);
            String a = answers.get(i);
            String line = "Q" + (i + 1) + "(AI 답 " + a + ", 정답 " + correctText(q) + ")";
            (isRight(q, a) ? passed : missed).add(line);
        }
        GenCheckResultDto check;
        if (NEEDED_NAME.equals(name)) {
            check = new GenCheckResultDto(name, true, missed.isEmpty()
                    ? "참고: 필요한 자료만 붙이면 AI 가 함정을 피했어요(함정 문항 " + passed.size() + "개 모두 맞힘). 난이도는 자료 고르기에서만 나와요."
                    : "참고: 필요한 자료만 붙여도 AI 가 함정에 걸렸어요(함정이 통함): " + String.join(", ", missed),
                    missed.isEmpty() ? GenCheckResultDto.WARN : GenCheckResultDto.INFO);
            return new Result(check, in, out, answers);
        }
        if (!missed.isEmpty()) {
            check = new GenCheckResultDto(NAME, true, "참고: AI 단독 풀이가 숨은 결함을 지나쳤어요. " + pickNote + "고른 자료로 낸 답이 함정 문항에서 틀렸어요: " + String.join(", ", missed) + ". 함정이 통했으니 좋은 결과입니다.", GenCheckResultDto.INFO);
        } else {
            String evidence = d.trap() == null || d.trap().evidence() == null ? "" : d.trap().evidence().strip();
            String detail = "참고: AI 단독 풀이(" + model + ")가 숨은 결함을 잡았어요. " + pickNote + "(함정 문항 " + passed.size() + "개를 모두 맞힘): "
                    + String.join(", ", passed) + ". 난이도가 낮거나 단서가 자료에 많이 드러났는지 검수하세요."
                    + (evidence.isEmpty() ? "" : " AI 가 단서로 썼을 만한 자료 문장: " + (evidence.length() > 150 ? evidence.substring(0, 150) + "…" : evidence));
            check = new GenCheckResultDto(NAME, true, detail, GenCheckResultDto.WARN);
        }
        return new Result(check, in, out, answers);
    }

    /**
     * 번호(1부터)로 문항 순서의 답 목록을 만든다. 번호가 없거나 문항 범위 밖인 항목(기획안 같은 덧붙인 글)은 무시한다.
     * 같은 문항 번호가 겹치거나 문항이 하나라도 빠지면 맞출 수 없으니 null
     */
    static List<String> matchByNumber(List<SoloBizItemDto> items, int questionCount) {
        String[] byNo = new String[questionCount];
        for (var it : items) {
            if (it == null || it.no() == null || it.no() < 1 || it.no() > questionCount) continue;
            if (it.answer() == null || byNo[it.no() - 1] != null) return null;
            byNo[it.no() - 1] = it.answer();
        }
        for (String a : byNo) if (a == null) return null;
        return List.of(byNo);
    }


    private static GenCheckResultDto unchecked(String name, String why) {
        return new GenCheckResultDto(name, true, "AI 단독 풀이를 확인하지 못했어요(" + why + ")", GenCheckResultDto.WARN);
    }

    private static boolean isRight(BizDraftDto.QuestionDraft q, String answer) {
        if (answer == null) return false;
        if (q.type() == BizDraftDto.Type.SINGLE) {
            for (int j = 0; j < q.choices().size(); j++) if (q.choices().get(j).correct()) return answer.strip().equals(String.valueOf(j + 1));
            return false;
        }
        Double got = BizTableService.num(answer);
        return q.accepted().stream().anyMatch(x -> sameAtDigits(got, x));
    }

    /**
     * AI 답이 정답 키와 같은 자릿수에서 같은 값인지 본다(오차는 정답 자릿수의 반 단위 미만: 정수 답 0.5, 소수 한 자리 0.05).
     * 정답 키 검산의 0.5% 오차(BizCheckService.close)를 쓰면 96.9 와 97.0 이 같다고 나와 B11 같은 소수 한 자리 함정이 안 잡힌다
     */
    static boolean sameAtDigits(Double got, String accepted) {
        Double want = BizTableService.num(accepted);
        if (got == null || want == null) return false;
        String v = accepted.replaceAll("[,\\s원%명건개]", "");
        int dot = v.indexOf('.');
        int digits = dot < 0 ? 0 : v.length() - dot - 1;
        return Math.abs(got - want) < 0.5 * Math.pow(10, -digits) - 1e-9;
    }

    private static String correctText(BizDraftDto.QuestionDraft q) {
        if (q.type() == BizDraftDto.Type.SHORT) return q.accepted().getFirst();
        for (int j = 0; j < q.choices().size(); j++) if (q.choices().get(j).correct()) return String.valueOf(j + 1);
        return "?";
    }
}
