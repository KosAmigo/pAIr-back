package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import java.util.List;
import java.util.function.Consumer;

/**
 * 과제 1개를 만드는 방법(설계 pAIr-docs 설계/과제_생성_파이프라인.md 3장). 단계별 생성은 Dev/BizPipelineService 가 하고,
 * 옛 방식(한 번에 과제 전체)은 TaskGeneratorService 안의 OneShotRun 이 같은 모양으로 한다.
 * start 는 과제 1개마다 상태(단계 결과)를 쥔 Run 을 돌려주므로 실패한 단계부터 다시 돌릴 수 있다.
 */
public interface TaskPipelineService<D> {

    /** 1 설계도, 2 작성, 2' 시작 코드(DEV), 3 문항 글(BIZ), 4 정답 쪽, 4' 관련 적은 자료(FILLER, 싼 모델, E6), REVIEW·REVIEW2·FILLER_REVIEW 품질 게이트 검사(직군마다 생성과 다른 회사 모델). 순서대로 앞 단계 결과가 뒤 단계의 입력이다 */
    /** 순서가 곧 단계 순서다(StageRouteService.from 이 ordinal 로 뒤 단계를 고른다). CASES 는 출력 비교형 DEV 의 사례 단계 */
    enum Stage { BLUEPRINT, WRITING, CODE, QUESTIONS, ANSWER, CASES, FILLER, REVIEW, REVIEW2, FILLER_REVIEW }

    String STEP_BLUEPRINT = "설계도 작성 중";
    String STEP_WRITING = "글 작성 중";
    String STEP_CODE = "시작 코드 작성 중";
    String STEP_QUESTIONS = "문항 글 작성 중";
    String STEP_ANSWER = "정답 쪽 작성 중";
    String STEP_FILLER = "관련 적은 자료 작성 중";
    String STEP_CASES = "사례 입력 작성과 기대 출력 실행 중";

    /** 코드가 단계 결과를 보고 확인하는 검사 이름(실행·계산 검사와 같이 results 에 들어간다) */
    String BLUEPRINT_CHECK = "설계도 형식";
    String FACTS_CHECK = "사실·예가 글에 그대로 들어감";

    /** 품질 게이트 검사(AI) 이름. 답 노출은 Sonnet 과 terra 가 따로 본다 */
    String LEAK_A_GATE = "답 노출 점검(1차)";
    String LEAK_B_GATE = "답 노출 점검(2차)";
    String KEY_GATE = "정답 키 점검";
    String BACKING_GATE = "테스트 근거 점검";
    String ALT_GATE = "다른 풀이 실행 점검";
    /** 일관성 에이전트가 확정한 모순(C1~C3)을 보는 개발 품질 게이트 */
    String CONSISTENCY_GATE = "일관성 점검(에이전트)";

    String FILLER_GATE = "관련 적은 자료 점검(M6)";
    String M6_NEEDED_CHECK = "필요한 묶음이 맥락 한도 안(M6)";
    String M6_EVIDENCE_CHECK = "결함 근거가 필요한 파일 2개 이상(M6)";
    String FLAW_POINTER_CHECK = "설명이 결함 위치를 지목하지 않음";
    String M6_NEEDED_MIN_CHECK = "필요한 묶음이 맥락 한도의 40% 이상(M6)";
    String M6_CONFUSING_CHECK = "헷갈리는 자료가 1/3 이상(M6)";
    String M6_DENSITY_CHECK = "필요한 문서의 숫자 밀도가 필러의 2배 이하(M6)";
    String M6_TOTAL_CHECK = "자료 전체가 맥락 한도를 넘음(M6)";

    String BASIS_CHECK = "사례 근거 문장이 글에 그대로 있음";

    /** 옛 이름(관문 → 품질 게이트로 바꾸기 전): 이미 저장된 생성 작업의 step, report checks 이름에 남아 있어 읽을 때 새 이름과 같게 본다 */
    String OLD_BLUEPRINT_SENTENCE_CHECK = "설계도 문장이 관문에 걸림";
    String OLD_STEP_REVIEW = "관문 검사 중";
    String OLD_GATE_SKIPPED = "관문 검사 호출 실패";

    /** 저장된 단계 문구·검사 이름이 옛 이름이면 새 이름으로 바꿔 돌려준다. 비교는 이 값으로 한다 */
    static String canonicalName(String name) {
        if (OLD_BLUEPRINT_SENTENCE_CHECK.equals(name)) return BLUEPRINT_SENTENCE_CHECK;
        if (OLD_STEP_REVIEW.equals(name)) return TaskGeneratorService.STEP_REVIEW;
        if (OLD_GATE_SKIPPED.equals(name)) return TaskGeneratorService.GATE_SKIPPED;
        return name;
    }

    String BLUEPRINT_SENTENCE_CHECK = "설계도 문장이 품질 게이트에 걸림"; // 품질 게이트가 지적한 문장이 설계도의 사실·근거·예 문장이거나, 같은 실패가 되풀이됨: 글 단계가 아니라 설계도를 고친다
    String STUB_CHECK = "추가하라는 메서드가 시작 코드에 틀로 있음"; // 시작 코드 단계(DEV): '추가:' 메서드는 설계도 시그니처 그대로 UnsupportedOperationException 틀로 있어야 숨은 테스트가 컴파일된다
    String ADDED_CALLED_CHECK = "추가하라는 메서드를 숨은 테스트가 호출함"; // 정답 쪽 단계(DEV): 새로 만들 메서드를 숨은 테스트가 한 번도 안 부르면 구현 여부를 못 가린다
    String DUPLICATE_CHECK = "같은 문장이 자료에 한 번만 나옴";
    String META_CHECK = "자료에 과제 설계자의 말이 없음";
    String GEN_META_CHECK = "응시자 글에 생성기 내부 정보 없음";
    String DESC_STYLE_CHECK = "설명 말투가 하나이고 고정 문구가 없음"; // Q2: 설명 안에서 ~다와 ~습니다가 섞이거나 판단 요청이 과제마다 같은 문구
    String MENTION_CHECK = "설명에서 말한 파일이 실제로 있음";
    String FILLER_CHECK = "군더더기 문장 없음";
    String HAN_CHECK = "한자가 섞이지 않음";
    String TEXT_CHECK = "글이 깨지지 않음";

    String CHOICE_CHECK = "보기에 다른 문항 정답·판단 지점 객관식 없음";
    String CASES_CHECK = "숨은 테스트·문항이 설계도 사례와 같음";
    String SOURCE_PATH_CHECK = "문항 근거 경로가 실제 자료임";

    Run<D> start(TaskGenRequest form);

    interface Run<D> {

        /** 1단계부터 끝까지 만든다 */
        D create(Consumer<GenStepDto> onStep);

        /**
         * 실패한 검사들이 어느 종류의 문제인지: "text"(글 단계 WRITING·QUESTIONS 만 고치면 됨), "test"(정답 쪽·시작 코드 등). 다시 만들기 예산을 종류별로 센다.
         * 기본: 답 노출 품질 게이트는 text, 나머지는 test
         */
        default java.util.Set<String> kinds(List<GenCheckResultDto> failed) {
            return StageRouteService.kinds(failed, c -> StageRouteService.gateOwners(c, false));
        }

        /**
         * 설계도 형식 실패가 부분 수정 뒤에도 남았을 때 글, 코드, 문항을 만들지 않고 바로 설계도부터 다시 시작해도 되는지 묻는 쪽을 알린다(남은 재시작 예산이 있고 쓰면 true).
         * 인자는 남은 문제 목록. 단계별 생성이 아니면 쓰지 않는다
         */
        default void earlyRestart(java.util.function.Predicate<List<String>> allow) {}

        /**
         * 답 노출 품질 게이트가 설계도 사실이 아닌 문장만 지적했으면 단계를 다시 만들지 않고 그 문장만 고친 Draft 를 돌려준다(검사 결과도 새로 만든다).
         * 고칠 것이 없거나 못 고치면 null. 단계별 생성이 아니면 null
         */
        default D fixLeakSentences(List<GenCheckResultDto> failed) {
            return null;
        }

        /**
         * 마지막 실패 직전 마무리 수정(GenFixService): 남은 실패가 모두 고칠 수 있는 코드 검사일 때 과제 수정 에이전트가 draft 의 글을 사본에서 고친다.
         * 이 직군이 안 쓰거나 안 돌렸으면 null. 돌렸으면 못 고친 경우에도 쓴 비용과 기록을 담아 돌려준다(draft 가 null). 고쳤으면 이 실행의 글 상태도 고친 글로 바꾸고 검사를 새로 만든다
         */
        default com.pair.domain.taskgen.dto.GenFixOutcomeDto<D> finalFix(D draft, List<GenCheckResultDto> failed, GenFixService fixer) {
            return null;
        }

        /** 출력 한도 끊김(StageOutputLimitException)으로 stage 에서 멈췄을 때 그 단계부터 끝까지 이어 만든다. 단계별 생성이 아니면 지원하지 않는다 */
        default D resumeFrom(Stage stage, Consumer<GenStepDto> onStep) {
            throw new UnsupportedOperationException("단계별 생성만 이어 만들 수 있습니다");
        }

        /** 실패한 검사를 낸 단계부터 다시 만든다. 단계를 정하지 못하면 설계도부터 처음부터 */
        D redo(List<GenCheckResultDto> failed, Consumer<GenStepDto> onStep);

        /** 지금 Draft 에 대해 코드가 단계 결과로 확인한 검사 결과 */
        List<GenCheckResultDto> checks();

        /** 지금까지 부른 단계 호출의 토큰 기록 */
        List<StageUsageDto> usage();

        /** 지금 설계도(단계별 생성이 아니면 null) */
        default com.pair.domain.taskgen.dto.BlueprintDto blueprint() {
            return null;
        }

        /** failed 로 redo 하면 다시 돌 단계 이름들(비용 어림용). 모르면 빈 목록 */
        default List<String> plannedStages(List<GenCheckResultDto> failed) {
            return List.of();
        }

        /** 마지막 redo 가 다시 돌린 단계 이름들(없으면 빈 목록) */
        List<String> redone();

        /** 설계도 형식 검사에 걸려 설계도를 다시 받을 때마다 그 문제 목록(마지막 항목은 재시도를 다 쓰고도 남은 문제일 수 있다). 단계별 생성이 아니면 빈 목록 */
        default List<List<String>> blueprintRetries() {
            return List.of();
        }

        /** 설계도 기계적 수정·부분 수정 기록(report blueprintFixes). 단계별 생성이 아니면 빈 목록 */
        default List<String> blueprintFixes() {
            return List.of();
        }

        /** failed 로 redo 하면 설계도부터 다시 만드는가(설계도 문제이거나 어느 단계 탓인지 모를 때). 단계별 생성이 아니면 false */
        default boolean restartsFrom(List<GenCheckResultDto> failed) {
            return false;
        }

        /** sentences 중 지금 응시자 글에 정규화(글자와 숫자만 비교)하면 실제 들어 있는 문장들. 같은 실패로 멈출 때 검사 오탐 의심을 가린다. 단계별 생성이 아니면 빈 목록 */
        default List<String> presentInText(List<String> sentences) {
            return List.of();
        }

        /** 이 Run 이 만드는 도중에 테스트 근거 점검(품질 게이트)을 이미 통과했는가. true 면 마지막 품질 게이트 단계에서 같은 점검을 다시 하지 않는다 */
        default boolean backingChecked() {
            return false;
        }
    }
}
