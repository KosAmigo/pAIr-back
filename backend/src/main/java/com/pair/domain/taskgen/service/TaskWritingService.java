package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;
import java.util.Map;
import java.util.Random;

/**
 * 2단계 작성의 입력 만들기와 결과 확인. 정보 가리기가 이 설계의 핵심이라(설계 3장) 작성 입력은 여기서만 만든다:
 * 사실 목록(결함·판단 근거·배경이 섞인 채 자리별로 섞음), 예 목록, API·문서 계획·CSV 표(모두 응시자에게 보이는 것), 정해야 할 질문만 준다.
 * 결함(what·where·evidence·caughtBy), 판단 선택지와 근거 연결, 함정 핵심어, 결론, 문항 계획은 주지 않는다.
 */
final class TaskWritingService {

    private TaskWritingService() {}

    /**
     * 설명(description)에서 요구사항 줄과 똑같은 줄을 뺀다.
     * 줄 단위로 띄어쓰기·문장부호를 무시하고 같을 때만 빼며, 빈 문단은 남기지 않는다
     */
    static List<String> withoutRequirementLines(List<String> description, List<String> requirements) {
        java.util.Set<String> req = new java.util.HashSet<>();
        for (String r : requirements == null ? List.<String>of() : requirements) {
            for (String line : r.split("\n")) {
                String n = GenTextService.norm(line);
                if (!n.isEmpty()) req.add(n);
            }
        }
        if (req.isEmpty() || description == null) return description;
        List<String> out = new ArrayList<>();
        for (String p : description) {
            if (p == null) continue;
            String kept = String.join("\n", java.util.Arrays.stream(p.split("\n")).filter(l -> !req.contains(GenTextService.norm(l))).toList()).strip();
            if (!kept.isEmpty()) out.add(kept);
        }
        return out;
    }

    /** 작성 단계 입력. feedback 은 다시 쓸 때만(writerFeedback 으로 만든, 결함 정보가 없는 글) */
    static String input(BlueprintDto b, boolean biz, int minutes, String feedback) {
        StringBuilder sb = new StringBuilder("제한 시간: ").append(minutes).append("분\n상황: ").append(b.scenario()).append('\n');
        if (!b.api().isEmpty()) sb.append("공개 API:\n").append(lines(b.api()));
        List<String> questions = b.judgments().stream().map(BlueprintDto.Judgment::question).toList();
        if (!questions.isEmpty()) sb.append("응시자가 정해야 할 것(요청 문장에만 쓴다):\n").append(lines(questions));
        if (biz) {
            sb.append("문서 계획:\n").append(lines(b.docs().stream().map(d -> d.path() + " (" + d.role() + ")").toList()));
            for (var t : b.tables()) {
                sb.append("CSV ").append(t.path()).append(":\n").append(String.join(",", t.columns())).append('\n');
                t.rows().forEach(r -> sb.append(String.join(",", r)).append('\n'));
            }
        }
        Random random = new Random(String.valueOf(b.code()).hashCode());
        Map<String, List<String>> byPlace = new LinkedHashMap<>();
        for (var f : b.facts()) byPlace.computeIfAbsent(f.place(), k -> new ArrayList<>()).add(f.text());
        byPlace.forEach((place, texts) -> {
            List<String> mixed = new ArrayList<>(texts);
            Collections.shuffle(mixed, random);
            sb.append("사실 목록 [place=").append(place).append("]:\n").append(lines(mixed));
        });
        // 예(examples)는 주지 않는다: 요구사항 예시 줄은 코드가 설계도에서 만들어 붙인다(Q7, ExampleLineService)
        if (feedback != null && !feedback.isBlank()) sb.append('\n').append(feedback);
        return sb.toString();
    }

    /** BIZ 작성 ① 요청 글 입력: 정해야 할 것, 자료 이름, place=description 사실만(문서 자리 사실·CSV 값은 주지 않는다) */
    static String bizBriefInput(BlueprintDto b, int minutes, String feedback) {
        StringBuilder sb = new StringBuilder("제한 시간: ").append(minutes).append("분\n상황: ").append(b.scenario()).append('\n');
        List<String> questions = b.judgments().stream().map(BlueprintDto.Judgment::question).toList();
        if (!questions.isEmpty()) sb.append("응시자가 정해야 할 것(요청 문장에만 쓴다):\n").append(lines(questions));
        List<String> names = new ArrayList<>(b.docs().stream().map(d -> d.path() + " (" + d.role() + ")").toList());
        b.tables().forEach(t -> names.add(t.path() + " (열: " + String.join(", ", t.columns()) + ")"));
        sb.append("자료 이름:\n").append(lines(names));
        appendFacts(sb, b, BlueprintService.DESCRIPTION);
        if (feedback != null && !feedback.isBlank()) sb.append('\n').append(feedback);
        return sb.toString();
    }

    /**
     * BIZ 작성 ② 문서 하나의 입력: 작업 안의 모든 문서 호출이 같은 앞부분(상황, 자료 이름 전체, CSV 표)을 먼저 두고(프롬프트 캐시가 맞도록),
     * 문서마다 다른 이 문서 경로·역할, 종류 안내, 분량, 이 문서 자리의 사실을 뒤에 둔다. mark 는 문서 호출 표시(가짜 AI 가 가른다)
     */
    @SuppressWarnings("SameParameterValue")
    static String bizDocInput(BlueprintDto b, BlueprintDto.Doc doc, int minutes, String feedback, String mark) {
        StringBuilder sb = new StringBuilder(mark).append("\n제한 시간: ").append(minutes).append("분\n상황: ").append(b.scenario()).append('\n');
        List<String> names = new ArrayList<>();
        b.docs().forEach(d -> names.add(d.path()));
        b.tables().forEach(t -> names.add(t.path()));
        sb.append("이 과제의 자료 전체(내용을 지어내지 않는다, 아래 \"이 문서\"도 들어 있다):\n").append(lines(names));
        for (var t : b.tables()) {
            sb.append("CSV ").append(t.path()).append(":\n").append(String.join(",", t.columns())).append('\n');
            t.rows().forEach(r -> sb.append(String.join(",", r)).append('\n'));
        }
        sb.append("이 문서: ").append(doc.path()).append(" (").append(doc.role()).append(")\n");
        String kind = DocKindService.assign(b.docs()).get(doc.path());
        sb.append(DocKindService.promptFor(kind, DocKindService.cast(b), doc.path()));
        Integer target = BizLengthService.plan(b, minutes).docs().get(doc.path());
        if (target != null) sb.append(lengthLine(target, kind));
        sb.append(BizSentenceFixService.factOpeningsLine(b, doc.path()));
        appendFacts(sb, b, doc.path());
        if (feedback != null && !feedback.isBlank()) sb.append('\n').append(feedback);
        return sb.toString();
    }

    /** 문서 하나의 분량 줄(BizLengthService 가 정한 본문 목표, ±10%). 관련 적은 문서 입력도 같은 꼴을 쓴다 */
    static String lengthLine(int target, String kind) {
        DocKindService.Limit l = DocKindService.limitOf(kind);
        int lo = (int) Math.round(target * 0.9 / 100.0) * 100;
        int hi = (int) Math.round(target * 1.1 / 100.0) * 100;
        if (l != null) hi = Math.min(hi, l.chars());
        return "[이 문서의 분량] 머리 정보를 뺀 본문 " + lo + "~" + hi + "자(목표 약 " + target + "자). 이보다 짧으면 다시 쓴다"
                + (l == null ? "" : ", " + kind + " 상한 " + l.chars() + "자를 넘겨도 다시 쓴다") + ". 모자라면 날짜·항목·담당이 있는 기록 줄이나 표 행을 더한다.\n";
    }

    /** place 자리의 사실을 섞어 붙인다(같은 설계도면 같은 순서) */
    private static void appendFacts(StringBuilder sb, BlueprintDto b, String place) {
        List<String> mine = new ArrayList<>(b.facts().stream().filter(f -> place.equals(f.place())).map(BlueprintDto.Fact::text).toList());
        Collections.shuffle(mine, new Random((b.code() + place).hashCode()));
        sb.append("사실 목록 [place=").append(place).append("]:\n").append(mine.isEmpty() ? "(없음)\n" : lines(mine));
    }

    private static String lines(List<String> l) {
        StringBuilder sb = new StringBuilder();
        l.forEach(s -> sb.append("- ").append(s).append('\n'));
        return sb.toString();
    }

    /** 사실 목록의 문장과 예 줄(코드가 만든 표 줄, ExampleLineService.line)이 글에 그대로 들어갔는지(M4). examplesText 는 요구사항(DEV)에서 찾는다 */
    static GenCheckResultDto factsCheck(BlueprintDto b, String corpus, String examplesText) {
        String ex = GenTextService.norm(examplesText);
        List<String> missing = new ArrayList<>();
        for (var f : b.facts()) if (!GenTextService.containsLike(corpus, f.text())) missing.add(f.text());
        for (var e : ExampleLineService.shownExamples(b)) { // 화면에 내는 예(추가 메서드)만. 기존 메서드 예는 공개 테스트에만 있다
            String line = ExampleLineService.line(e);
            if (!ex.contains(GenTextService.norm(line))) missing.add(line);
        }
        if (missing.isEmpty()) return new GenCheckResultDto(TaskPipelineService.FACTS_CHECK, true, "사실 " + b.facts().size() + "개와 예 " + b.examples().size() + "개가 글에 그대로 있습니다.");
        return new GenCheckResultDto(TaskPipelineService.FACTS_CHECK, false, "글에 그대로 들어가지 않은 사실·예가 있습니다: " + String.join(" / ", missing.subList(0, Math.min(5, missing.size()))));
    }

    /**
     * 사례(case)마다 그 기대 결과를 정하는 보이는 글의 문장(basis)이 작성 후 글에 실제로 있는지(띄어쓰기·문장부호 차이는 무시).
     * 없으면 그 사례의 기대 결과를 응시자가 자료로 알 수 없다(M2): 작성 단계를 다시 돌려 문장을 넣게 한다
     */
    static GenCheckResultDto basisCheck(BlueprintDto b, String visibleText) {
        List<String> missing = new ArrayList<>();
        for (var c : b.cases()) {
            var example = ExampleLineService.basisExample(b, c); // 근거가 예면 요구사항에 그 예 줄(코드가 만든 표 줄)이 있으면 된다
            if (c.basis() == null || c.basis().isBlank()) missing.add(c.name() + ": 근거 문장(basis)이 없음");
            else if (example != null && !ExampleLineService.shown(b, example)) {
                missing.add(c.name() + ": 근거가 화면에 안 나오는 기존 메서드 예입니다(" + example.input() + "). 사실로 옮겨야 합니다");
            } else if (example != null) {
                String line = ExampleLineService.line(example);
                if (!GenTextService.norm(visibleText).contains(GenTextService.norm(line))) missing.add(c.name() + ": " + line);
            } else if (!GenTextService.containsLike(visibleText, c.basis())) missing.add(c.name() + ": " + c.basis());
        }
        if (missing.isEmpty()) return new GenCheckResultDto(TaskPipelineService.BASIS_CHECK, true, "사례 " + b.cases().size() + "개의 근거 문장이 모두 글에 그대로 있습니다.");
        return new GenCheckResultDto(TaskPipelineService.BASIS_CHECK, false, "사례의 근거 문장이 글에 없습니다: " + String.join(" / ", missing.subList(0, Math.min(5, missing.size()))));
    }

    /**
     * 작성 단계를 다시 돌릴 때 붙이는 안내. 검사 상세에는 결함·핵심어가 들어 있을 수 있어 그대로 주지 않는다:
     * 검사 이름에 맞는 일반 규칙과, 작성 단계가 이전에 쓴 글 중 상세에 인용된 문장만 준다.
     */
    static String writerFeedback(List<GenCheckResultDto> failed, String previousText) {
        if (failed == null || failed.isEmpty()) return ""; // 이어 만들기(출력 한도 끊김)처럼 고칠 검사가 없으면 안내도 없다
        StringBuilder sb = new StringBuilder("앞서 쓴 글이 확인에서 아래 문제로 걸렸습니다. 같은 사실 목록으로 처음부터 다시 쓰세요.\n");
        for (GenCheckResultDto c : failed) {
            sb.append("- ").append(c.name()).append(": ").append(rule(c.name())).append('\n');
            // 숫자·쪽·경로를 말하는 상세는 결함 정보가 아니니 그대로 준다(어느 숫자·어느 쪽인지 알아야 고친다)
            if (c.name().equals(BizNumbersService.NAME) || c.name().equals(BizCheckService.FORMAT) || c.name().equals(TaskPipelineService.TEXT_CHECK)
                    || c.name().equals(TaskPipelineService.CHOICE_CHECK) || c.name().equals(BizQuestionService.CHECK)
                    || c.name().equals(BizExposureService.EXPOSE_CHECK)) sb.append("  상세: ").append(c.detail()).append('\n');
            if (c.name().equals(TaskPipelineService.KEY_GATE)) { // 인용구는 문항 문구라 글에서 찾을 문장이 아니다. 자료에 더할 내용(고칠 방향)을 그대로 준다
                sb.append("  상세(자료에 더할 내용): ").append(c.detail()).append('\n');
                continue;
            }
            String detail = GenTextService.norm(c.detail());
            List<String> quotes = StageRouteService.quotes(c.detail());
            int shown = 0;
            for (String s : sentences(previousText)) {
                String n = GenTextService.norm(s);
                // 점검이 문장의 일부만 인용해도 그 문장을 보인다(인용이 문장 안에 들어 있는 경우)
                if (n.length() >= 10 && (detail.contains(n) || quotes.stream().anyMatch(n::contains)) && shown++ < 5) sb.append("  고칠 문장: ").append(s).append('\n');
            }
            if (shown == 0) { // 이전 글에서 문장을 못 찾았어도 점검이 지적한 문구는 알려 준다(같은 문구를 또 쓰지 않게)
                for (String q : StageRouteService.rawQuotes(c.detail()).stream().limit(3).toList()) sb.append("  지적된 문구(같은 문구와 같은 뜻의 말을 다시 쓰지 않는다): ").append(q).append('\n');
            }
        }
        return sb.toString();
    }

    static final String FEATURE_LINES_CHECK = "요구사항에 만들 기능 설명이 있음";
    private static final Pattern FEATURE_LINE = Pattern.compile("^\\s*만들 기능\\s*:");

    /**
     * 추가 메서드마다 요구사항에 "만들 기능: `시그니처` — …" 줄이 있는지.
     * 새 검사라 경고로만 알린다(다시 만들지 않는다)
     */
    @SuppressWarnings("ConstantValue") // 모델 JSON 배열에 null 원소가 올 수 있어 남긴다
    static GenCheckResultDto featureLinesCheck(BlueprintDto bp, List<String> requirements) {
        List<String> missing = new ArrayList<>();
        List<String> lines = requirements == null ? List.of() : requirements.stream().flatMap(r -> java.util.Arrays.stream(r.split("\n"))).toList();
        for (String api : bp.api() == null ? List.<String>of() : bp.api()) {
            if (api == null || !api.strip().startsWith("추가:")) continue;
            var m = Pattern.compile("([A-Za-z_]\\w*)\\s*\\(").matcher(api);
            if (!m.find()) continue;
            Pattern call = Pattern.compile("(?<!\\w)" + Pattern.quote(m.group(1)) + "\\s*\\(");
            if (lines.stream().noneMatch(l -> FEATURE_LINE.matcher(l).find() && call.matcher(l).find())) missing.add(m.group(1));
        }
        return missing.isEmpty() ? new GenCheckResultDto(FEATURE_LINES_CHECK, true, "추가 메서드마다 만들 기능 줄이 있습니다")
                : new GenCheckResultDto(FEATURE_LINES_CHECK, false, "요구사항에 '만들 기능:' 줄이 없는 추가 메서드: " + missing, GenCheckResultDto.WARN);
    }

    private static String rule(String check) {
        if (check.equals(TaskPipelineService.M6_NEEDED_CHECK)) return "notes 가 너무 길다. 제목 한 줄과 주어진 기록만 한 줄씩 쓰고, 배경 문단·요약·덧붙인 기록은 빼서 지난번의 절반 정도로 짧게 쓴다.";
        if (check.equals(TaskPipelineService.BASIS_CHECK)) return "사실 목록의 문장을 하나도 빼지 말고 그대로 넣는다(사례의 근거 문장도 사실 목록에 있다).";
        if (check.equals(FeatureCheckService.NAME)) return "시작 코드에 이미 있는 메서드는 추가·구현하라고 쓰지 않는다. 공개 API 목록에서 '추가:' 로 적힌 것만 새로 만들라고 쓴다.";
        if (check.equals(DevCheckService.FOLLOW_UP)) return "후속 질문에는 이 과제 고유의 명사·용어·값을 쓰지 말고, 무엇을 어떻게 검증했는지 묻는 일반 틀로만 쓴다.";
        if (check.equals(TaskPipelineService.MENTION_CHECK)) return "보이는 파일에 없는 파일 이름은 쓰지 않는다. 있는 자료 이름만 쓴다.";
        if (check.equals(TaskPipelineService.META_CHECK)) return "문서는 실제 업무 문서(메모, 로그, 보고서)처럼 쓴다. 과제, 응시자, AI, 기획안 양식을 말하는 문장은 쓰지 않는다.";
        if (check.equals(TaskPipelineService.FLAW_POINTER_CHECK)) return "설명은 상황과 '추가:' 기능, 정할 것만 쓴다. 기존 계산·동작·결과를 기록·대장과 대조·검토·점검하라는 문장은 배경으로도 쓰지 않고, api 밖 클래스 이름은 쓰지 않는다.";
        if (check.equals(TaskPipelineService.GEN_META_CHECK)) return "파일 수, 글자 수, 맥락·첨부 한도, 필요한 자료 같은 과제 생성 정보는 쓰지 않는다.";
        if (check.equals(DocKindService.CHECK)) return "문서마다 첫 쪽 맨 앞에 머리 정보 줄(문서 종류, 문서번호, 작성일, 작성 부서 …)을 쓰고, 문서 종류 틀의 ## 소제목(번호 붙임)을 그대로 따른다. 소제목 아래는 그 소제목의 실제 내용만 쓴다.";
        if (BizCheckService.isShape(check)) return "문서 종류별 분량 상한(공문 4000자·번호 줄 12개, 메일 3500자, 정산·대조서 5500자, 보고서·회의록 6000자)을 넘기지 않고 넘치는 줄은 줄인다. 회의록 발언은 한 줄 2~3문장 200자 이내로 주제가 바뀌면 줄을 나눈다. 한 문단은 300자 이내 한 주제로 나눈다. 문장을 \"이름 직급이 …\"로 시작하지 말고 사실·수치를 주어로 쓰며 표의 기한을 행마다 다르게 쓴다. 같은 문장 시작(날짜·이름으로 시작하는 줄)을 되풀이하지 말고 날짜·담당·내용 표로 쓴다. 공문은 소제목 없이 1. 2. 번호 문단과 가. 나. 하위 항목으로, 회의록 논의 내용은 줄마다 **굵은 발언자**로만 시작하고 날짜는 쓰지 않는다.";
        if (check.equals(CIRCULAR_CHECK)) return "'안건으로 다뤘다·범위에 포함됐다·항목으로 구성됐다' 꼴로 항목 이름만 되풀이하지 않는다. 모든 사실을 구체적 사건(날짜, 사람, 숫자, 무엇을 했는지) 안에 넣어 쓴다.";
        if (check.equals(TaskPipelineService.DUPLICATE_CHECK)) return "같은 문장은 한 번만 쓴다. 각 사실은 가장 자연스러운 한 곳에 둔다.";
        if (check.equals(OutputQualityService.ID_SHAPE_CHECK)) return "업무 자료가 기록의 대상(주문, 접수, 요청)을 가리킬 때 이름만 쓰지 말고 사례 입력과 같은 접두어의 ID(상세에 적힌 X-NNNN 꼴)를 사람 이름 옆에 쓴다. ID 를 빼지 않는다.";
        if (check.equals(TaskPipelineService.KEY_GATE)) return "문항의 정답이 자료만으로 하나로 정해지게, 상세에 적힌 빠진 내용(예: 여러 조건 기준을 모두 충족해야 하는지 하나만 충족해도 되는지)을 자료에 기록 말투로 한 문장 더한다. "
                + "규칙을 지시하는 말투가 아니라 문서 칸이나 기록에 적힌 사실로 쓴다(예: 설정표의 결합 칸에 '모두 충족'이라고 적혀 있다). 사실 목록의 다른 문장은 그대로 둔다.";
        if (check.equals(TaskPipelineService.HAN_CHECK)) return "한자(漢字)와 중국어 글자 없이 한글로만 쓴다.";
        if (check.equals(TaskPipelineService.TEXT_CHECK)) return "상세에 적힌 줄만 낱말이 빠지거나 반복되지 않은 자연스러운 글로 다시 쓴다. 숫자 뒤에 ID 를 붙이지 않고, [문제] 같은 입력 틀의 표시를 글에 쓰지 않는다.";
        if (check.equals(TaskPipelineService.FACTS_CHECK)) return "사실 목록의 문장을 하나도 빼지 말고 그대로 넣는다.";
        if (check.equals(BizNumbersService.NAME)) return "문서에는 사실 문장과 CSV 의 숫자만 쓴다.";
        if (check.equals(BizExposureService.EXPOSE_CHECK)) return "여러 대상 중 일부만 이름으로 묻지 않는다. 빠진 대상이 다른 문항의 답(부적격·제외·보류)이 되기 때문이다. 같은 집합 전체를 묻거나 이름 대신 조건으로 쓴다.";
        if (check.equals(TaskPipelineService.LEAK_A_GATE) || check.equals(TaskPipelineService.LEAK_B_GATE) || check.equals(TaskPipelineService.CHOICE_CHECK)
                || check.equals(BizQuestionService.CHECK)) {
            return "원인, 결함 위치, 계산 방법·순서, 규칙 문장, 다른 문항의 답은 쓰지 않는다. 받은 사실·예·구할 값·보기 후보만 쓰고 배경은 숫자 없이 채운다.";
        }
        return "이 확인을 통과하도록 쓴다.";
    }

    private static final int MIN_SENTENCE_CHARS = 12;
    private static final String BS_R = "\\R";
    private static final java.util.regex.Pattern HAN = java.util.regex.Pattern.compile("\\p{IsHan}+");

    /** 메일 머리 줄(보낸 사람·받는 사람·제목·날짜)과 문서 머리 정보 줄(문서 종류·문서번호 …): "키: 값" 꼴이라 문서끼리 같아도 되풀이가 아니다 */
    private static final Pattern HEADER_LINE = Pattern.compile("^\\s*[-*]?\\s*(보낸\\s*(사람|이)|받는\\s*(사람|이)|발신|수신|참조|제목|날짜|일시|장소|참석자|첨부|문서\\s*종류|회사명|문서\\s*번호|작성\\s*일|작성\\s*부서|작성자|시행일|보안\\s*등급|보존\\s*기한)\\s*[:：]");

    static String withoutHeaderLines(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String line : text.split(BS_R)) if (!HEADER_LINE.matcher(line).find()) sb.append(line).append('\n');
        return sb.toString();
    }

    /** 서명 줄: 이름 + 직함 + 날짜만 있는 줄(문서마다 같은 결재자가 나와도 되풀이가 아니다) */
    private static final Pattern SIGN_LINE = Pattern.compile("^\\s*[-*]?\\s*\\p{IsHangul}{2,4}\\s*(팀장|파트장|실장|본부장|센터장|부장|차장|과장|대리|주임|사원|책임|선임|매니저|담당|이사|상무|전무|대표|사장)?\\s*\\(?\\d{4}[-./]\\d{1,2}[-./]\\d{1,2}\\.?\\)?\\s*$");

    /** 표 줄: 마크다운 표의 셀 줄("| a | b |")과 구분선. 칸 이름과 값이 문서마다 같아도 문장이 아니다 */
    private static boolean isTableRow(String line) {
        String t = line.strip();
        return t.startsWith("|") && t.indexOf('|', 1) > 0;
    }

    private static final Pattern DATE_IN_LINE = Pattern.compile("\\d{4}[-./]\\s?\\d{1,2}[-./]\\s?\\d{1,2}");
    private static final int CELL_LINE_MAX_TOKENS = 6;

    /**
     * 표 칸을 공백으로 이은 줄(PdfMarkdownService.plain 이 표 줄을 이렇게 만든다): 날짜가 있고 낱말이 몇 개 안 되며 마침표로 끝나지 않는 줄.
     * "2번: 오소연 팀장 2026-10-06" 처럼 담당·기한 칸이 두 표에 나와도 문장 되풀이가 아니다
     */
    static boolean isCellLine(String line) {
        String t = line.strip();
        if (t.isEmpty() || t.matches(".*[.!?。]$") || !DATE_IN_LINE.matcher(t).find()) return false;
        return t.split("\\s+").length <= CELL_LINE_MAX_TOKENS;
    }

    /** 문장 되풀이를 셀 때 뺄 줄: 머리 줄, 표 줄, 표 칸 줄, 서명 줄 */
    static String withoutRepeatableLines(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String line : text.split(BS_R)) {
            if (!HEADER_LINE.matcher(line).find() && !isTableRow(line) && !isCellLine(line) && !SIGN_LINE.matcher(line).matches()) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** 같은 문장(띄어쓰기·문장부호 무시)이 자료에 두 번 이상 나오면 실패: 사실은 가장 자연스러운 한 곳에 한 번만 둔다. 짧은 줄(제목 등)은 세지 않는다 */
    static GenCheckResultDto duplicateCheck(List<String> pages, String briefText, BlueprintDto bp) {
        Map<String, List<String>> seen = new LinkedHashMap<>();
        for (String page : pages) { // 문서끼리는 모든 문장을 센다. 쪽 제목(첫 줄)은 세지 않는다
            String[] lines = page.split(BS_R, 2);
            String body = lines.length > 1 ? withoutRepeatableLines(lines[1]) : "";
            for (String s : sentences(body)) {
                String n = GenTextService.norm(s);
                if (n.length() >= MIN_SENTENCE_CHARS) seen.computeIfAbsent(n, k -> new ArrayList<>()).add(s);
            }
        }
        // 설명·요구사항과 문서 사이는 설계도의 사실 문장일 때만 센다(같은 안내 문구가 오가는 것은 허용)
        java.util.Set<String> facts = new java.util.HashSet<>();
        if (bp != null) bp.facts().forEach(f -> facts.add(GenTextService.norm(f.text())));
        for (String s : sentences(briefText)) {
            String n = GenTextService.norm(s);
            if (n.length() >= MIN_SENTENCE_CHARS && facts.contains(n)) seen.computeIfAbsent(n, k -> new ArrayList<>()).add(s);
        }
        List<String> dup = seen.values().stream().filter(l -> l.size() > 1).map(l -> l.size() + "번: " + l.getFirst()).toList();
        if (dup.isEmpty()) return new GenCheckResultDto(TaskPipelineService.DUPLICATE_CHECK, true, "같은 문장이 되풀이되지 않습니다.");
        return new GenCheckResultDto(TaskPipelineService.DUPLICATE_CHECK, false, "같은 문장이 자료에 여러 번 나옵니다(한 번만 두세요): "
                + String.join(" / ", dup.subList(0, Math.min(5, dup.size()))));
    }

    /** 한자 검사 글 표시 → 그 글을 만든 단계 */
    private static final Map<String, String> HAN_TAG_STAGE = Map.of("[설계도]", "BLUEPRINT", "[작성]", "WRITING", "[코드]", "CODE", "[사례]", "CASES",
            "[문항]", "QUESTIONS", "[정답]", "ANSWER", "[관련 적은 자료]", "FILLER");

    /** 한국어 글에 한자(중국어 글자)가 섞였는지. parts 는 [단계 표시] → 그 단계가 만든 글. 상세 앞의 표시가 다시 돌릴 단계를 가른다 */
    static GenCheckResultDto hanCheck(Map<String, String> parts) {
        List<String> bad = new ArrayList<>();
        java.util.Set<String> stages = new java.util.LinkedHashSet<>();
        parts.forEach((tag, text) -> {
            if (text == null) return;
            var m = HAN.matcher(text);
            List<String> hits = new ArrayList<>();
            while (m.find() && hits.size() < 3) hits.add(text.substring(Math.max(0, m.start() - 8), Math.min(text.length(), m.end() + 8)).replaceAll("\\s+", " "));
            if (!hits.isEmpty()) {
                bad.add(tag + " " + hits);
                String stage = HAN_TAG_STAGE.entrySet().stream().filter(e -> tag.startsWith(e.getKey())).map(Map.Entry::getValue).findFirst().orElse(null); // "[관련 적은 자료] 제목:" 처럼 문서 제목이 붙은 표시도 같은 단계
                if (stage != null) stages.add(stage);
            }
        });
        if (bad.isEmpty()) return new GenCheckResultDto(TaskPipelineService.HAN_CHECK, true, "한자가 섞여 있지 않습니다.");
        return new GenCheckResultDto(TaskPipelineService.HAN_CHECK, false, "한국어 글에 한자(중국어 글자)가 있습니다. 한글로만 쓰세요: " + String.join(" / ", bad))
                .withStages(stages.toArray(String[]::new));
    }

    private static final List<String> META_WORDS = List.of("응시자", "AI 어시스턴트", "이 페이지는", "이 문서는 과제", "과제 설계");

    /** BIZ 문서 쪽 글에 과제 설계자의 말(응시자·AI·기획안 양식 언급)이 있으면 실패. 응시자 지시(description·requirements)는 대상이 아니다 */
    static GenCheckResultDto metaCheck(String documentText) {
        List<String> bad = new ArrayList<>();
        for (String s : sentences(documentText)) {
            String flat = s.replaceAll("\\s+", " ");
            if (META_WORDS.stream().anyMatch(flat::contains)) bad.add(s);
        }
        if (bad.isEmpty()) return new GenCheckResultDto(TaskPipelineService.META_CHECK, true, "자료에 과제 설계자의 말이 없습니다.");
        return new GenCheckResultDto(TaskPipelineService.META_CHECK, false, "문서가 실제 업무 문서가 아니라 과제 설명처럼 쓰였습니다(응시자·AI·기획안 언급 문장): "
                + String.join(" / ", bad.subList(0, Math.min(5, bad.size()))));
    }

    /** 생성기 내부 정보 표현(기준 3장 명세 경계): 글자 수, 맥락·첨부 한도, 필요한 묶음, 관련 적은·헷갈리는 자료, 자료·파일 개수 */
    private static final Pattern GEN_META = Pattern.compile(
            "\\d[\\d,]*\\s*자(?=\\s|$|[.,)를이가의로와]|\\s*(이상|이하|안팎|내외|분량))|글자\\s*수|맥락\\s*한도|첨부\\s*(한도|제한)|필요한\\s*묶음|관련\\s*적은\\s*자료|헷갈리는\\s*자료"
                    + "|(자료|파일|문서)\\s*\\d+\\s*개|\\d+\\s*개(의)?\\s*(자료|파일|문서)");

    /**
     * 응시자에게 보이는 글(설명·요구사항·NOTES·문서)에 생성기 내부 정보가 있으면 실패. 처음엔 경고만
     */
    static GenCheckResultDto genMetaCheck(String visibleText) {
        List<String> bad = new ArrayList<>();
        for (String s : sentences(visibleText == null ? "" : visibleText)) {
            if (GEN_META.matcher(s).find()) bad.add(s);
        }
        if (bad.isEmpty()) return new GenCheckResultDto(TaskPipelineService.GEN_META_CHECK, true, "응시자 글에 파일 수·글자 수·맥락 한도 같은 생성기 말이 없습니다.", GenCheckResultDto.WARN);
        return new GenCheckResultDto(TaskPipelineService.GEN_META_CHECK, false, "응시자 글에 생성기 내부 정보(파일 수·글자 수·맥락 한도·필요한 묶음)가 있습니다: "
                + String.join(" / ", bad.subList(0, Math.min(5, bad.size()))), GenCheckResultDto.WARN);
    }

    /** 응시자에게 하는 요청 문장 끝(말투 비교에서 뺀다) */
    private static final Pattern REQUEST_END = Pattern.compile("(세요|주세요|십시오|시오)[.!]?$");
    private static final Pattern FORMAL_END = Pattern.compile("(습니다|입니다|니다)[.!]?$");
    private static final Pattern PLAIN_END = Pattern.compile("다[.!]?$");
    /** 과제마다 되풀이되던 판단 요청 문구(Q2, 설명 문장 틀) */
    private static final Pattern STOCK_JUDGMENT = Pattern.compile("정하고\\s*선택한\\s*이유를\\s*설명하세요");

    /**
     * DEV 설명의 말투(경고만, Q2). 요청 문장("~하세요")을 뺀 문장 중 "~습니다"와 "~다"가 섞였거나,
     * 판단 요청이 과제마다 같던 "…정하고 선택한 이유를 설명하세요" 문구이면 경고한다
     */
    static GenCheckResultDto descriptionStyleCheck(List<String> description) {
        List<String> formal = new ArrayList<>();
        int plain = 0;
        List<String> problems = new ArrayList<>();
        for (String s : sentences(String.join("\n", description))) {
            if (s.contains("→")) continue;
            if (STOCK_JUDGMENT.matcher(s).find()) problems.add("과제마다 같은 판단 요청 문구: " + s);
            if (REQUEST_END.matcher(s).find()) continue;
            if (FORMAL_END.matcher(s).find()) formal.add(s);
            else if (PLAIN_END.matcher(s).find()) plain++;
        }
        if (!formal.isEmpty() && plain > 0) problems.addFirst("~다 문장 사이에 ~습니다 문장이 섞임: " + formal.getFirst());
        if (problems.isEmpty()) return new GenCheckResultDto(TaskPipelineService.DESC_STYLE_CHECK, true, "설명이 한 가지 말투이고 판단 요청이 과제에 맞는 문구입니다.", GenCheckResultDto.WARN);
        return new GenCheckResultDto(TaskPipelineService.DESC_STYLE_CHECK, false, String.join(" / ", problems.stream().limit(3).toList()), GenCheckResultDto.WARN);
    }

    private static final Pattern REVIEW_VERB = Pattern.compile("검토|대조|확인|점검|살펴|검증|비교");
    /** ④ "기존 마감일 계산을 확정 대장과 대조", "기존 조회 결과 점검", "지급 내역을 대조하는 작업" */
    private static final Pattern EXISTING_NOUN = Pattern.compile("기존[^.。\n]{0,40}?(계산|동작|결과|합계|처리|로직|구현|코드|기능|조회|판정|지급액|금액|산정|집계|마감일|발급|규칙)");
    private static final Pattern CHECK_VERB = Pattern.compile("(대조|검토|확인|점검|검증|비교|살펴)(?!하는 기능|할 수 있는 기능|하는 조회)");
    /** ④ 기존 동작을 기록과 대조·검토하라는 문장인가(작성 결과 검사와 설계도 형식 검사가 같이 쓴다) */
    static boolean comparesExisting(String s) {
        return s != null && !s.contains("→") && ((EXISTING_NOUN.matcher(s).find() && CHECK_VERB.matcher(s).find()) || RECORD_WORK.matcher(s).find());
    }

    private static final Pattern RECORD_WORK = Pattern.compile("(기록|대장|내역|정산|로그|장부)[^.。\n]{0,20}?(대조|검증)|(대조|검증)하는 작업|(대조|검증)(와|과|하고) ");
    private static final Pattern QUOTED = Pattern.compile("\"([^\"]{2,})\"");

    /**
     * 설명·요구사항이 결함 위치를 지목하는가(DEV, 경고만). 결정적으로 세 가지를 본다:
     * ① 결함 클래스 이름(flaws.where), ② 기존 메서드를 검토·대조 대상으로 지목하는 설명 문장("기존 X.f 의 결과를 기록과 대조하세요"),
     * ③ 결함 사례(caughtBy·separatedBy)의 따옴표 입력값이 설명에 그대로 있음. 요구사항의 예 줄("→" 가 있는 줄)은 ②에서 뺀다
     */
    @SuppressWarnings("ConstantValue") // 모델 JSON 배열에 null 원소가 올 수 있어 남긴다
    static GenCheckResultDto flawPointerCheck(BlueprintDto bp, List<String> description, List<String> requirements) {
        List<String> hits = new ArrayList<>();
        String all = String.join("\n", description) + "\n" + String.join("\n", requirements);
        for (String cls : DevBlueprintService.flawClasses(bp)) {
            if (Pattern.compile("(?<!\\w)" + Pattern.quote(cls) + "(?!\\w)").matcher(all).find()) hits.add("결함 클래스 " + cls + " 이름");
        }
        List<String> existing = new ArrayList<>();
        for (String a : bp.api() == null ? List.<String>of() : bp.api()) {
            if (a == null || a.strip().startsWith("추가:")) continue; // "기존:" 이거나 표시가 없는 것(옛 설계도)은 이미 있는 메서드
            var m = Pattern.compile("([A-Za-z_]\\w*)\\s*\\(").matcher(a);
            if (m.find()) existing.add(m.group(1));
        }
        for (String s : sentences(String.join("\n", description))) {
            if (s.contains("→")) continue;
            for (String name : existing) {
                if (Pattern.compile("(?<!\\w)" + Pattern.quote(name) + "(?!\\w)").matcher(s).find() && REVIEW_VERB.matcher(s).find()) {
                    hits.add("기존 메서드 " + name + " 를 검토 대상으로 지목: " + s);
                    break;
                }
            }
        }
        for (String s : sentences(String.join("\n", description))) {
            if (s.contains("→")) continue;
            if (comparesExisting(s)) hits.add("기존 동작을 기록과 대조·검토하라는 문장: " + s.strip());
        }
        boolean strong = !hits.isEmpty(); // ①②④ 는 실패, 아래 ③ 만 있으면 경고
        java.util.Set<String> flawCases = CaseCheckService.flawCaseNames(bp);
        // ③ 결함 사례 입력값: 예(요구사항·설명의 "→" 줄, 설계도 examples)에 이미 나온 값은 뺀다
        StringBuilder exampleText = new StringBuilder();
        for (String line : requirements) exampleText.append(line).append('\n');
        for (String line : description) if (line.contains("→")) exampleText.append(line).append('\n');
        for (var e : bp.examples() == null ? List.<BlueprintDto.Example>of() : bp.examples()) exampleText.append(e.input()).append(' ').append(e.expected()).append('\n');
        StringBuilder descText = new StringBuilder();
        for (String line : description) if (!line.contains("→")) descText.append(line).append('\n');
        String desc = descText.toString();
        for (var c : bp.cases() == null ? List.<BlueprintDto.Case>of() : bp.cases()) {
            if (c.name() == null || !flawCases.contains(c.name().strip()) || c.situation() == null) continue;
            var m = QUOTED.matcher(c.situation());
            while (m.find()) {
                String v = m.group(1);
                if (desc.contains(v) && !exampleText.toString().contains(v)) hits.add("결함 사례 " + c.name() + " 의 입력 \"" + v + "\"");
            }
        }
        if (hits.isEmpty()) return new GenCheckResultDto(TaskPipelineService.FLAW_POINTER_CHECK, true, "설명·요구사항이 결함 클래스·검토할 기존 메서드·결함 사례 입력을 지목하지 않습니다.", GenCheckResultDto.WARN);
        String detail = "설명·요구사항이 결함 위치를 지목합니다: " + String.join(" / ", hits.stream().distinct().limit(5).toList());
        return strong ? new GenCheckResultDto(TaskPipelineService.FLAW_POINTER_CHECK, false, detail)
                : new GenCheckResultDto(TaskPipelineService.FLAW_POINTER_CHECK, false, detail, GenCheckResultDto.WARN);
    }

    /**
     * BIZ: 요청 글(설명·요구사항)과 문항이 필요한 자료를 지목하는가(경고만).
     * 필요한 파일(neededFiles)의 이름(폴더·확장자 뺌)이 띄어쓰기를 빼고 그대로 있거나, 이름의 낱말(2글자 이상, 2개 이상)이 한 문장에 모두 있으면 지목으로 본다.
     * 짧은 이름(띄어쓰기 뺀 7자 미만, 예: '문의 이력', '생산 마감')이나 낱말 일치는 같은 문장에 지목 동사(대조·확인·참고·비교·살펴·보고)가 있을 때만 건다
     */
    private static final Pattern POINTING_VERB = Pattern.compile("대조|확인|참고|비교|살펴|보고(?!서)|검토");
    /** 자료 이름 속 부서명(…팀, …본부, …센터, …실) */
    private static final Pattern DEPARTMENT = Pattern.compile("[가-힣]{2,}(팀|본부|센터|부서|실)");
    /** 이 길이(띄어쓰기 뺀 글자 수)보다 짧은 자료 이름은 지목 동사가 있을 때만 지목으로 본다 */
    private static final int SHORT_NAME = 7;

    private static String deptStem(String dept) {
        return DEPARTMENT.matcher(dept).replaceFirst(m -> m.group().substring(0, m.group().length() - m.group(1).length()));
    }

    static GenCheckResultDto bizMaterialPointerCheck(BlueprintDto bp, List<String> description, List<String> requirements, List<String> questions) {
        List<String> hits = new ArrayList<>();
        java.util.Map<String, List<String>> parts = new java.util.LinkedHashMap<>();
        parts.put("요청 글", new ArrayList<>(description));
        parts.get("요청 글").addAll(requirements);
        parts.put("문항", questions);
        for (String path : bp.neededFiles() == null ? List.<String>of() : bp.neededFiles()) {
            String name = path.substring(path.lastIndexOf('/') + 1).replaceFirst("\\.[A-Za-z0-9]+$", "").strip();
            if (name.isEmpty()) continue;
            String flat = name.replaceAll("\\s+", "");
            List<String> words = java.util.Arrays.stream(name.split("[\\s_()\\-]+")).filter(w -> w.length() >= 2).toList();
            // 이름 속 부서명("고객경험팀 검토 메일" 의 고객경험팀): 요청 글·문항이 그 부서를 말하면 어느 자료인지 짐작된다
            List<String> depts = java.util.Arrays.stream(name.split("[\\s_()\\-]+")).filter(w -> DEPARTMENT.matcher(w).matches()).toList();
            for (var e : parts.entrySet()) {
                for (String s : sentences(String.join("\n", e.getValue()))) {
                    String sf = s.replaceAll("\\s+", "");
                    // 부분 일치도 지목: "서비스기획팀" 이름이면 설명의 "서비스기획 담당자"도 잡는다. 줄기(팀·본부 등을 뺀 말)가 3글자 이상일 때만
                    String dept = depts.stream().filter(d -> sf.contains(d) || (deptStem(d).length() >= 3 && sf.contains(deptStem(d)))).findFirst().orElse(null);
                    if (dept != null) {
                        hits.add("[" + e.getKey() + "] 필요한 자료 '" + name + "' 의 부서명 '" + dept + "': " + s.strip());
                        break;
                    }
                    boolean pointing = POINTING_VERB.matcher(s).find();
                    boolean exact = flat.length() >= 3 && sf.contains(flat) && (flat.length() >= SHORT_NAME || pointing);
                    boolean byWords = words.size() >= 2 && words.stream().allMatch(sf::contains) && pointing;
                    if (exact || byWords) {
                        hits.add("[" + e.getKey() + "] 필요한 자료 '" + name + "': " + s.strip());
                        break;
                    }
                }
            }
        }
        if (hits.isEmpty()) return new GenCheckResultDto(TaskPipelineService.FLAW_POINTER_CHECK, true, "요청 글·문항이 필요한 자료 이름을 대지 않습니다.", GenCheckResultDto.WARN);
        List<String> shown = hits.stream().distinct().limit(5).toList();
        boolean inQuestions = shown.stream().anyMatch(h -> h.startsWith("[문항]")), inRequest = shown.stream().anyMatch(h -> h.startsWith("[요청 글]"));
        String[] stages = !inQuestions ? new String[] {"WRITING"} : inRequest ? new String[] {"WRITING", "QUESTIONS"} : new String[] {"QUESTIONS"};
        return new GenCheckResultDto(TaskPipelineService.FLAW_POINTER_CHECK, false, "요청 글·문항이 필요한 자료를 지목합니다: " + String.join(" / ", shown), GenCheckResultDto.WARN).withStages(stages);
    }

    private static final Pattern FILE_MENTION = Pattern.compile("[\\w가-힣.\\-]+\\.(?:java|md|pdf|csv|json|log|txt|xml|yml)\\b", Pattern.CASE_INSENSITIVE);

    /**
     * 설명·요구사항이 말한 파일 이름(*.java, *.md, *.pdf, *.csv 꼴)이 응시자에게 보이는 파일(경로 끝)에 있어야 한다.
     * 없는 파일을 보라고 하면 응시자가 헷갈린다. 확장자 없이 부른 이름("검토 요청서")은 코드로 알 수 없어 보지 않는다
     */
    static GenCheckResultDto mentionedFilesCheck(String instructionText, java.util.Collection<String> visiblePaths) {
        List<String> visible = visiblePaths.stream().map(p -> p.toLowerCase(java.util.Locale.ROOT)).toList();
        java.util.Set<String> missing = new java.util.LinkedHashSet<>();
        var m = FILE_MENTION.matcher(instructionText == null ? "" : instructionText);
        while (m.find()) {
            String name = m.group().toLowerCase(java.util.Locale.ROOT);
            if (name.matches("\\d+\\.\\w+")) continue;
            if (visible.stream().noneMatch(p -> p.endsWith(name))) missing.add(m.group());
        }
        if (missing.isEmpty()) return new GenCheckResultDto(TaskPipelineService.MENTION_CHECK, true, "설명이 말한 파일이 모두 보이는 파일에 있습니다.");
        return new GenCheckResultDto(TaskPipelineService.MENTION_CHECK, false, "설명·요구사항이 말한 파일이 응시자에게 보이는 파일에 없습니다: " + missing
                + " (보이는 파일: " + visiblePaths + "). 없는 파일을 가리키지 말고 실제 있는 자료 이름만 쓰세요.");
    }

    private static final Pattern FILLER = Pattern.compile("(펼쳤|펼쳐 [놓두]|정돈했|정리해 [놓두]|묶어 [두놓]|옮겨 [적놓]|옮겼|꺼내 [놓두]|훑어보았|넘겨 보았|올려 [놓두])[가-힣 ]{0,6}[.]?$");

    /** 내용 없는 덧붙임 문장("…를 업무 표기로 남겼다", "…에 함께 적었다"): 무엇을 했는지 없이 어디에 남겼는지만 말한다 */
    private static final Pattern EMPTY_NOTE = Pattern.compile("(?:(함께|따로|같이|별도로)\\s*(적었|남겼|적어|기록했|표기했))|(?:(표기|메모|기록|업무 표기|비고)(로|으로)\\s*(남겼|적었|옮겼|적어)[가-힣 ]{0,6}[.]?$)");

    private static final Pattern PERSON_SUBJECT = Pattern.compile("(담당자|팀장|[가-힣]{0,6}팀)(은|는|이|가|에서는)\\s");
    private static final Pattern STATUS_END = Pattern.compile("(중이다|중입니다|요청한다|요청했다|요청하였다|요청합니다|않다|않았다|않습니다|했다|하였다|했습니다|한다|합니다)[.]?$");
    private static final int REPEAT_LIMIT = 3;

    /** 담당자·팀이 주어이고 숫자 없이 동작·상태로만 끝나는 문장("담당자는 … 검토 중이다")이 3개 이상이면 그 문장들. 아니면 빈 목록 */
    static List<String> repeatedFiller(String documentText) {
        List<String> hits = new ArrayList<>();
        for (String s : sentences(documentText)) {
            String t = s.strip();
            if (!t.matches(".*\\d.*") && PERSON_SUBJECT.matcher(t).find() && STATUS_END.matcher(t).find()) hits.add(s);
        }
        return hits.size() >= REPEAT_LIMIT ? hits : List.of();
    }

    /**
     * 경고만: 사람의 동작만 서술하는 문장(서류를 펼쳤다, 메모에 옮겼다 …)이나, 사실·숫자 없이 "담당자는 … 중이다/요청한다" 꼴이 3개 이상 되풀이되면 알린다.
     * 반복은 BizPipelineService 가 작성 단계에 한 번 되돌려 보낸다
     */
    static GenCheckResultDto fillerCheck(String documentText) {
        List<String> hits = new ArrayList<>();
        for (String s : sentences(documentText)) if (FILLER.matcher(s.strip()).find() || (!s.matches(".*\\d.*") && EMPTY_NOTE.matcher(s.strip()).find())) hits.add(s);
        List<String> repeated = repeatedFiller(documentText);
        repeated.stream().filter(r -> !hits.contains(r)).forEach(hits::add);
        // "…에는 …로 등록되어 있다/기재되어 있다" 한 틀의 반복, 사실 뒤에 덧붙이는 부정문("…참고 금액은 아니었다", "…요청은 남아 있지 않다")
        List<String> frames = repeatedFrame(documentText);
        List<String> negations = appendedNegations(documentText);
        List<String> dates = repeatedDates(documentText);
        frames.stream().filter(r -> !hits.contains(r)).forEach(hits::add);
        negations.stream().filter(r -> !hits.contains(r)).forEach(hits::add);
        dates.stream().filter(r -> !hits.contains(r)).forEach(hits::add);
        if (hits.isEmpty()) return new GenCheckResultDto(TaskPipelineService.FILLER_CHECK, true, "동작만 서술하는 문장이 없습니다.");
        String kind = (frames.isEmpty() ? "" : " 같은 틀('…에는 …로 등록·기재되어 있다')이 " + frames.size() + "개 되풀이되고")
                + (dates.isEmpty() ? "" : " 같은 날짜가 " + REPEAT_DATE_LIMIT + "번 넘게 되풀이되고")
                + (negations.isEmpty() ? "" : " 덧붙이는 부정문이 " + negations.size() + "개 있고");
        return new GenCheckResultDto(TaskPipelineService.FILLER_CHECK, false, "문서에 사람의 동작만 서술하거나 같은 꼴로 되풀이되는 문장이 있습니다(" + hits.size() + "개):" + kind + " "
                + String.join(" / ", hits.subList(0, Math.min(CIRCULAR_MIN, hits.size()))), GenCheckResultDto.WARN);
    }

    /** "…에는 … 등록·기재·기록·표기·입력되어 있다 / … 적혀 있다" 한 틀 */
    private static final Pattern RECORD_FRAME = Pattern.compile("(에는|에서는|에도)\\s.*((등록|기재|기록|표기|입력)(되어|돼)\\s*있(다|었다)|적혀\\s*있(다|었다))[.]?$");
    /** 사실 뒤에 덧붙이는 부정문: "…참고 금액은 아니었다", "…요청은 남아 있지 않다", "…기록은 없었다" */
    private static final Pattern NEGATION_TAIL = Pattern.compile("(아니었다|아니다|남아\\s*있지\\s*않(다|았다)|없었다|없다|않았다)[.]?$");
    /** 한 문서에서 이 수 이상이면 반복으로 본다(경고) */
    static final int FRAME_LIMIT = 4;
    static final int NEGATION_LIMIT = 3;

    /** 한 문서에서 같은 날짜가 이 수를 넘게 나오면 경고(10차: 같은 날짜를 20번 넘게 앞에 붙인 나열) */
    static final int REPEAT_DATE_LIMIT = 8;
    private static final Pattern ISO_DATE = Pattern.compile("(?<!\\d)(?:19|20)\\d{2}-\\d{2}-\\d{2}(?!\\d)");

    /** 같은 날짜가 든 문장이 REPEAT_DATE_LIMIT 개를 넘는 날짜가 있으면 그 문장들. 아니면 빈 목록 */
    static List<String> repeatedDates(String documentText) {
        java.util.Map<String, List<String>> byDate = new java.util.LinkedHashMap<>();
        for (String s : sentences(documentText)) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            var m = ISO_DATE.matcher(s);
            while (m.find()) if (seen.add(m.group())) byDate.computeIfAbsent(m.group(), k -> new ArrayList<>()).add(s);
        }
        List<String> out = new ArrayList<>();
        for (List<String> v : byDate.values()) if (v.size() > REPEAT_DATE_LIMIT) out.addAll(v);
        return out;
    }

    /** 같은 "등록되어 있다" 틀 문장이 FRAME_LIMIT 개 이상이면 그 문장들. 아니면 빈 목록 */
    static List<String> repeatedFrame(String documentText) {
        List<String> hits = new ArrayList<>();
        for (String s : sentences(documentText)) if (RECORD_FRAME.matcher(s.strip()).find()) hits.add(s);
        return hits.size() >= FRAME_LIMIT ? hits : List.of();
    }

    /** 숫자 없이 부정으로 끝나는 짧은 덧붙임 문장이 NEGATION_LIMIT 개 이상이면 그 문장들. 아니면 빈 목록 */
    static List<String> appendedNegations(String documentText) {
        List<String> hits = new ArrayList<>();
        for (String s : sentences(documentText)) {
            String t = s.strip();
            if (t.length() <= 60 && !t.matches(".*\\d.*") && NEGATION_TAIL.matcher(t).find()) hits.add(s);
        }
        return hits.size() >= NEGATION_LIMIT ? hits : List.of();
    }

    static final String CIRCULAR_CHECK = "문서가 사건 없이 항목만 나열하지 않음";
    /** 사실 몇 개를 부풀리는 메타·순환 문장("X팀은 Y를 안건으로 다뤘다", "범위에 포함됐다", "항목으로 구성됐다"). 날짜·숫자가 든 문장(사건)은 세지 않는다 */
    private static final Pattern CIRCULAR = Pattern.compile("(안건|논의\\s*사항|검토\\s*항목|점검\\s*항목|확인\\s*항목)(으로|에)\\s*(다뤘|다루었|다뤄|다룬|올렸|올라|포함|상정|들어)"
            + "|(범위|대상|목록|항목)에\\s*(포함|들어|해당)|항목으로\\s*(구성|이루어|정리|나뉘)|(구성|포함)(됐|되었|되어\\s*있|돼\\s*있)"
            + "|[을를]\\s*(다루는|다룬|담은|정리한)\\s*(문서|자료|표|항목)(이다|입니다)"
            // 6차 비개발 검토: "…살피는 업무를 둠", "…항목으로 올렸습니다", "…창구로 정리했습니다", "…로 이어졌으며 …논의함", "…예정함"
            + "|업무[를로]\\s*(두|뒀|둠|올|올림|올렸|맡|배정|취합)"
            + "|항목[으로]*\\s*(올|취합|정리|배정)(림|렸|함|했|려)"
            + "|(창구|담당)(으로|로)\\s*(정리|배정|취합)(함|했|하였)"
            + "|이어졌으며.*(논의|검토|확인)(함|했|하였)"
            + "|예정(함|임|이다|입니다)[.]?$"
            // 9차 비개발 검토: 6개 과제 필요한 문서 대부분이 "…를 …항목으로 올림", "…로 배정함", "…를 정리함", "…로 구분함", "…를 통지합니다" 업무 경로 나열
            + "|항목[으로]*\\s*(반영|구분|연결|통지|안내|보고)(함|했|하였|합니다)"
            // 10차: 쉼표로 이은 긴 목적어와 "연결함, 편성함, 반영함, 계획임, 제안함" 끝말도 잡는다(글자 제한 완화)
            + "|[을를]\\s*[가-힣 ,\\u00B7\\u318D]{1,60}(올림|올렸습니다|배정함|배정했습니다|정리함|정리했습니다|구분함|구분했습니다|구분하였|연결함|연결했습니다|통지함|통지합니다|보고함|보고합니다"
            + "|편성함|편성했습니다|반영함|반영했습니다|제안함|제안합니다)[.]?$"
            + "|(항목|일정|계획)(으로|에)\\s*(편성|반영|제안|연결)(함|했습니다|합니다)[.]?$|할\\s*계획(임|입니다)[.]?$"
            // 11차: "…하는 것으로 협의함", "…로 정함", "…업무 연락입니다", "…를 적었습니다·담았습니다", "…담당으로 놓음"
            + "|(것으로|기로|로)\\s*(협의|합의|정)(함|했|하였|했습니다)[.]?$|의견을\\s*모음[.]?$"
            + "|(업무|전달|연락|검토)\\s*(연락|내용)?(입니다|임)[.]?$"
            + "|[을를]\\s*[가-힣 ,]{0,40}?(적었|담았|두었|남겼|넘겼)(습니다|음)[.]?$"
            + "|(담당|일정)(으로|에)\\s*(놓|올|정)(함|았|기로)"
            // 12차: "~작성함, ~계획, ~일정으로 둠, ~제안함, ~배치함, ~올렸습니다, ~대조 항목, ~확인 업무" 끝말과, 표 상태 칸이 동작 이름뿐인 행("… 대조", "… 확인")
            + "|(작성|제출|검토|확인|배치)함[.]?$|(계획|예정)[.]?$|(일정|담당)으로\\s*(둠|두고|배치함)|제안함[.]?$"
            + "|(올렸|나눴|두었|담았|적었)습니다[.]?$|(대조|확인)\\s*(항목|업무)(이다|입니다|임)?[.]?$"
            + "|[가-힣]\\s(대조|확인|검토|편입|반영|작성|접수|정리)(\\s*중)?[.]?$"
            // 13차: "검토에 반영함, 살피는 절차로 진행함, 논의함, 사용함, 의견 작성, 초안 작성, 제안했습니다, 검토했습니다" 끝말
            + "|(반영|진행|사용|논의|정리|전달|구분)함[.]?$|살피는\\s*절차로\\s*(진행|정리)(함|했습니다)|(의견|초안|보고)\\s*(작성|제출)[.]?$"
            + "|(검토|제안|작성|살폈|살펴봤|진행|논의)(했|하였)?습니다[.]?$|(에|로)\\s*반영(함|했습니다)[.]?$");
    /**
     * 사람이 무엇을 누구에게 넘기거나 확인했다는 것만 적은 문장("정다은 주임이 현장 의견 항목을 확인함", "…를 오수진 팀장에게 전달함").
     * 값·결과 없이 업무 경로만 말해 사실 몇 개를 쪽수로 부풀린다(2026-12-02 백업 library-route-schedule 보고서)
     */
    private static final Pattern ROUTING = Pattern.compile("((?:^[가-힣]{2,4}\\s?(사원|주임|대리|과장|차장|부장|팀장|이사)(이|가|은|는)\\s.*)|(?:에게\\s.*))"
            + "(전달|연결|확인|정리|구분|대조|설명|보고|접수)\\s?(함|됨|받음|했다|하였다|건의함)[.]?$");
    /** 항목 이름을 가리키는 말: 한 문장에 서로 다른 것이 둘 이상 있으면(숫자·날짜 없이) 사건이 아니라 문서 설명이다 */
    private static final Pattern META_NOUN = Pattern.compile("안건|의제|범위|대상|항목|구성|바탕|배경|흐름|연결 관계|논의|담는|다뤘|다루");
    /** 한 문서에서 이 비율(%) 이상이 그런 문장이고 3개 이상이면 실패 */
    static final int CIRCULAR_RATIO_PERCENT = 20;
    static final int CIRCULAR_MIN = 3;

    /** 문서 하나의 글에서 순환·메타 문장의 밀도를 본다. 문서마다 따로 보고 하나라도 높으면 실패(작성 단계를 다시 한다) */
    static GenCheckResultDto circularCheck(List<String> documentTexts) {
        List<String> bad = new ArrayList<>(), samples = new ArrayList<>();
        for (int d = 0; d < documentTexts.size(); d++) {
            int total = circularSentenceCount(documentTexts.get(d));
            List<String> hits = circularHits(documentTexts.get(d));
            if (!hits.isEmpty()) {
                bad.add("문서 " + (d + 1) + ": 문장 " + total + "개 중 " + hits.size() + "개");
                samples.addAll(hits.subList(0, CIRCULAR_MIN));
            }
        }
        if (bad.isEmpty()) return new GenCheckResultDto(CIRCULAR_CHECK, true, "항목만 나열하는 순환 문장이 많지 않습니다.");
        return new GenCheckResultDto(CIRCULAR_CHECK, false, String.join(", ", bad) + "가 사건 없이 항목만 나열합니다('안건으로 다뤘다·범위에 포함됐다·항목으로 구성됐다', 값 없이 '…를 확인함·…에게 전달함' 꼴): "
                + String.join(" / ", samples.subList(0, Math.min(5, samples.size()))));
    }

    /** 순환 검사가 세는 문장(소제목·표 줄·머리 줄·8자 미만 뺌) */
    private static List<String> circularSentences(String documentText) {
        return circularSentences(documentText, false);
    }

    private static final Pattern TABLE_SEPARATOR = Pattern.compile("^\\|?[\\s:|-]*-[\\s:|-]*\\|?$");

    /**
     * withTables 가 참이면 표 한 행을 한 문장으로 센다: 가장 긴 칸(조치, 결정, 상태, 내용 칸)이 끝말 검사를 받고,
     * 나머지 칸은 앞에 붙어 숫자 검사에 쓰인다. 머리글 행과 구분 행은 세지 않는다
     */
    private static List<String> circularSentences(String documentText, boolean withTables) {
        List<String> all = new ArrayList<>();
        String[] lines = withoutHeaderLines(documentText).split(BS_R);
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].strip();
            if (t.isEmpty() || t.startsWith("#")) continue;
            if (t.startsWith("|")) {
                if (!withTables || TABLE_SEPARATOR.matcher(t).matches()) continue;
                if (i + 1 < lines.length && TABLE_SEPARATOR.matcher(lines[i + 1].strip()).matches()) continue; // 머리글 행
                String row = tableRowSentence(t);
                if (row != null) all.add(row);
                continue;
            }
            for (String s : sentences(t.replaceFirst("^[-*]\\s+", ""))) if (s.length() >= 8) all.add(s);
        }
        return all;
    }

    /** 표 한 행을 "나머지 칸 + 가장 긴 칸" 한 문장으로. 가장 긴 칸이 8자 미만이면 null */
    private static String tableRowSentence(String row) {
        String[] cells = row.replaceAll("^\\|", "").replaceAll("\\|$", "").split("\\|");
        String longest = "";
        List<String> rest = new ArrayList<>();
        for (String c : cells) {
            String v = c.strip();
            if (v.isEmpty()) continue;
            if (v.length() > longest.length()) {
                if (!longest.isEmpty()) rest.add(longest);
                longest = v;
            } else rest.add(v);
        }
        if (longest.length() < 8) return null;
        return (rest.isEmpty() ? "" : String.join(" ", rest) + " ") + longest;
    }

    static int circularSentenceCount(String documentText) {
        return circularSentences(documentText).size();
    }

    /** 문서 하나가 순환 검사에 걸리면(3개 이상이고 20% 이상) 사건 없이 항목만 나열한 문장들, 아니면 빈 목록. 걸린 문장만 고쳐 쓰는 단계도 이 목록을 쓴다 */
    static List<String> circularHits(String documentText) {
        List<String> all = circularSentences(documentText);
        // 날짜와 문서번호를 지운 뒤에도 숫자(금액, 건수, 비율)가 있어야 사건이다. 날짜만 앞에 붙인 나열은 센다(10차)
        // 12차: 같은 날짜가 8번 넘게 나오는 문서에서는 그 날짜만 앞에 붙고 숫자가 없는 문장도 나열로 센다
        java.util.Set<String> repeatedDate = overusedDates(all);
        List<String> hits = all.stream().filter(s -> !BizNumbersService.maskDates(s).matches("(?s).*\\d.*")
                && (CIRCULAR.matcher(s).find() || ROUTING.matcher(s).find() || distinctNouns(s) >= 2 || hasAny(s, repeatedDate))).toList();
        return hits.size() >= CIRCULAR_MIN && hits.size() * 100 >= all.size() * CIRCULAR_RATIO_PERCENT ? hits : List.of();
    }

    /** 문장들 중 REPEAT_DATE_LIMIT 개를 넘는 문장에 나온 날짜 */
    private static java.util.Set<String> overusedDates(List<String> sentences) {
        java.util.Map<String, Integer> count = new java.util.HashMap<>();
        for (String s : sentences) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            var m = ISO_DATE.matcher(s);
            while (m.find()) if (seen.add(m.group())) count.merge(m.group(), 1, Integer::sum);
        }
        java.util.Set<String> out = new java.util.HashSet<>();
        count.forEach((d, n) -> { if (n > REPEAT_DATE_LIMIT) out.add(d); });
        return out;
    }

    private static boolean hasAny(String s, java.util.Set<String> dates) {
        return dates.stream().anyMatch(s::contains);
    }

    /**
     * 필요한 문서 전용 끝말: 누가 무엇을 맡고 다루고 취급한다는 업무 경로 문장("…참여함", "…를 다룸", "…구분 항목으로 접수 검토에 사용", "…검토 항목").
     * 사실 문장은 isFact 와 숫자 검사가 먼저 빼므로 여기서는 끝말만 본다(14차: 심사실 보고서 약 85%가 이런 끝말이라 나열 검사가 0건이었다)
     */
    private static final Pattern LIST_END = Pattern.compile("(취급|참여|건의|제시|주관|담당)(함|한다|합니다)[.]?$|(맡음|다룸)[.]?$"
            + "|(검토|확인|점검|협의|준비|작성)\\s*(항목|대상|구분|사항|업무)(으로)?[.]?$|(항목|대상|업무)(으로)?\\s.*(사용|취급|활용)[.]?$");

    /** 필요한 문서에서 나열 문장이 이 비율(%)을 넘으면 다시 쓴 뒤에도 실패(12차 보고서: 직접 읽어 70% 넘는 문서가 12개 중 7개) */
    static final int NEEDED_LIST_FAIL_PERCENT = 25;
    static final String NEEDED_LIST_CHECK = "필요한 문서가 계획·확인 업무 나열이 아님";

    /** 필요한 문서 하나의 나열 문장 비율(%)이 25%를 넘으면 그 문장들(사실 문장 free 제외 뒤). 아니면 빈 목록 */
    static List<String> neededListHits(String documentText, java.util.function.Predicate<String> isFact) {
        List<String> all = circularSentences(documentText, true);
        if (all.isEmpty()) return List.of();
        java.util.Set<String> repeatedDate = overusedDates(all);
        List<String> hits = all.stream().filter(s -> !isFact.test(s) && !BizNumbersService.maskDates(s).matches("(?s).*\\d.*")
                && (CIRCULAR.matcher(s).find() || LIST_END.matcher(s).find() || ROUTING.matcher(s).find() || distinctNouns(s) >= 2 || hasAny(s, repeatedDate))).toList();
        return hits.size() >= CIRCULAR_MIN && hits.size() * 100 >= all.size() * NEEDED_LIST_FAIL_PERCENT ? hits : List.of();
    }

    private static final Pattern EMPTY_LIST_LINE = Pattern.compile("(?m)^[ \\t]*(?:[-*]|\\d+\\.)[ \\t]*$");

    /** 글이 없고 '-' 나 '1.' 만 남은 목록 줄이 있는가(11차 401: 회의록 "1. 안건"이 빈 줄 3개) */
    static boolean hasEmptyListLine(String text) {
        return text != null && EMPTY_LIST_LINE.matcher(text).find();
    }

    /** 빈 목록 줄을 지운다. 바뀐 것이 없으면 같은 목록 */
    static List<String> withoutEmptyListLines(List<String> pages) {
        List<String> out = new ArrayList<>();
        for (String p : pages) out.add(p == null ? null : EMPTY_LIST_LINE.matcher(p).replaceAll("").replaceAll("\\n{3,}", "\n\n"));
        return out.equals(pages) ? pages : out;
    }

    /** 요구사항 문장에 쓰면 함정이 있다고 알리는 말 */
    private static final Pattern REQUIREMENT_META = Pattern.compile("함정|주의할 부분|주의해야 할 부분|주의할 점|혼동하기 쉬운|주의할");
    static final String PLAIN_REQUIREMENT = "자료에 적힌 기준에 따라 값을 계산하고 정리하세요.";
    private static final Pattern REQUIREMENT_NUMBER = Pattern.compile("^\\s*\\d+\\s*[.)]\\s*");

    private static final Pattern REQUIREMENT_NO = Pattern.compile("^\\s*(\\d+)\\s*[.)]");

    private static boolean numbersSequential(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            String r = lines.get(i);
            if (r == null) return false;
            var m = REQUIREMENT_NO.matcher(r);
            if (!m.find() || Integer.parseInt(m.group(1)) != i + 1) return false;
        }
        return true;
    }

    /** 요구사항에 "함정", "주의할 부분" 같은 말이 든 줄은 일반 지시로 바꾼다(답 노출 품질 게이트가 같은 문구를 과제마다 다르게 판정했다: 11차 391 통과, 400 실패) */
    static List<String> plainRequirements(List<String> requirements) {
        if (requirements == null) return List.of();
        List<String> out = new ArrayList<>();
        boolean numbered = false, changed = false;
        List<String> split = splitInlineNumbers(requirements);
        if (!split.equals(requirements)) changed = true;
        for (String r : split) {
            if (r != null && REQUIREMENT_NUMBER.matcher(r).find()) numbered = true;
            if (r == null || !REQUIREMENT_META.matcher(r).find()) { out.add(r); continue; }
            changed = true;
            String plain = PLAIN_REQUIREMENT;
            if (out.stream().noneMatch(o -> o != null && o.endsWith(plain))) out.add(plain);
        }
        // 12차: 목록에 번호가 있는데 일반 문구가 번호 없이 끼거나 줄이 빠지면 1부터 다시 매긴다
        // 14차 459: 번호가 1, 2, 2, 3, 4 로 겹쳐 저장됐다. 줄을 바꾸지 않았어도 번호가 1부터 이어지지 않으면 다시 매긴다
        if (!numbered || (!changed && numbersSequential(out))) return out;
        List<String> renumbered = new ArrayList<>();
        for (String r : out) renumbered.add((renumbered.size() + 1) + ". " + (r == null ? "" : REQUIREMENT_NUMBER.matcher(r).replaceFirst("")));
        return renumbered;
    }

    /** 줄 안에 번호가 또 있는 꼴("3. …하고, 4. …합니다.")의 뒤쪽 번호부터 줄을 나눈다. 소수("3.5")와 번호 없는 줄은 그대로 */
    private static final Pattern INLINE_NUMBER = Pattern.compile("[,，]?\\s+(?=\\d{1,2}\\s*[.)]\\s+[가-힣])");

    static List<String> splitInlineNumbers(List<String> requirements) {
        List<String> out = new ArrayList<>();
        for (String r : requirements) {
            if (r == null || !REQUIREMENT_NUMBER.matcher(r).find()) { out.add(r); continue; }
            for (String part : INLINE_NUMBER.split(r.strip())) if (!part.isBlank()) out.add(part.strip());
        }
        return out;
    }

    private static int distinctNouns(String s) {
        java.util.Set<String> found = new java.util.LinkedHashSet<>();
        var m = META_NOUN.matcher(s);
        while (m.find()) found.add(m.group());
        return found.size();
    }

    /** 반복 군더더기를 작성 단계에 되돌릴 때 붙이는 안내(결함 정보 없이 이전 글의 문장만 인용) */
    static String fillerFeedback(List<String> repeated) {
        return "앞서 쓴 글에 담당자·팀이 한 일이나 상태만 말하는 문장이 되풀이됩니다. 그런 문장은 빼고, 모든 문장이 사실·숫자·판단·요청 중 하나를 담도록 같은 사실 목록으로 처음부터 다시 쓰세요. 고칠 문장:\n- "
                + String.join("\n- ", repeated.subList(0, Math.min(5, repeated.size())));
    }

    static List<String> sentences(String text) {
        List<String> out = new ArrayList<>();
        for (String line : text == null ? new String[0] : text.split("\\R")) {
            for (String s : line.split("(?<=[.!?。])\\s+")) if (!s.isBlank()) out.add(s.strip());
        }
        return out;
    }
}
