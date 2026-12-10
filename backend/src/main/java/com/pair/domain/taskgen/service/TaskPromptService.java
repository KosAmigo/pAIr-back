package com.pair.domain.taskgen.service;

import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;

/**
 * 단계별 생성의 프롬프트(설계 pAIr-docs 설계/과제_생성_파이프라인.md 3장, 기준 설계/좋은_과제_기준.md 의 E·M·Q 번호).
 * 지시는 영어로 짧게, 응시자에게 보이는 글(사실·예·근거 문장·문서·문항)과 말투 예는 한국어로 둔다.
 * 설계도 프롬프트 끝의 체크리스트는 형식 검사(BlueprintService.problems·materialProblems, BizNumbersService.blueprintProblems)와 1:1 로 맞춘다.
 * 과제를 한 번에 쓰던 옛 프롬프트(DevTaskGeneratorService·BizTaskGeneratorService 의 SYSTEM)는 pipeline=oneshot 일 때만 쓴다.
 */
final class TaskPromptService {

    private TaskPromptService() {}

    /** 모든 생성 단계가 같이 쓰는 한국어 말투 규칙(한자·일본어 섞임 방지) */
    static final String KOREAN_STYLE = """
            Korean output rules (every Korean text you write):
            - Natural Korean as written at a real company. Keep one sentence ending style per document (~다/~했다 or ~합니다).
            - Hangul only for Korean words. Never write Chinese characters (漢字) or Japanese, not even one word: "전체" not "全体", "설정" not "設定", "이번" not "本次".
            - No translationese.
              나쁜 예: "본 캠페인에 있어서 전환율의 산출은 담당자에 의해 진행되어졌다." "상기 기준에 의거하여 처리됨."
              좋은 예: "담당자가 4월 캠페인 전환율을 계산했다." "4월 전환 400건, 집행 20일이었다."
            - Code identifiers, file paths and numbers stay exactly as given.
            """;

    static final String DEV_EXAMPLE = """
            {"title":"정산 기록에 맞춘 적립금과 결제액","summary":"주문 계산 코드에 적립금 사용 뒤 결제액 조회를 더한다","code":"order-points","category":"기능 구현","competencies":["verification"],\
            "scenario":"쇼핑몰 주문 화면에서 상품을 담고 적립금을 조회하는 코드에 적립금 사용 뒤 결제액 조회를 더한다.",\
            "api":["기존: OrderCheckout.addItem(String name, long price, int quantity)","기존: OrderCheckout.points(): long","추가: OrderCheckout.payable(long usedPoints): long"],\
            "facts":[{"text":"김서연: 12,345원 상품 1개 주문은 적립금 120원으로 지급 처리했습니다.","place":"notes"},\
            {"text":"박준호: 9,990원 상품과 5,050원 상품을 함께 주문한 건은 적립금 140원으로 나갔습니다.","place":"notes"},\
            {"text":"이하늘: 적립금 내역 화면에서 지급일이 하루 늦게 보인다는 문의가 또 들어왔어요.","place":"notes"},\
            {"text":"고객센터는 적립금 25,000원으로 20,000원어치를 주문하려던 고객에게 결제액 0원으로 안내했다.","place":"description"},\
            {"text":"제휴몰 연동 주문은 주문 금액보다 큰 적립금 사용 요청을 거절했다.","place":"description"}],\
            "examples":[{"input":"새 OrderCheckout에 addItem(\\"노트\\", 10000, 2)를 한 뒤 points()","method":"OrderCheckout.points","args":[],"expected":"200"},\
            {"input":"새 OrderCheckout에 addItem(\\"노트\\", 10000, 2)를 한 뒤 payable(500)","method":"OrderCheckout.payable","args":[["usedPoints","500"]],"expected":"19500"},\
            {"input":"새 OrderCheckout에 addItem(\\"노트\\", 10000, 2)를 한 뒤 payable(0)","method":"OrderCheckout.payable","args":[["usedPoints","0"]],"expected":"20000"}],\
            "exampleSetups":[{"method":"OrderCheckout.points","text":"담은 상품: 노트 10,000원 2개"},{"method":"OrderCheckout.payable","text":"담은 상품: 노트 10,000원 2개"}],"exampleNote":"",\
            "flaws":[{"what":"R3 적립금을 주문 합계에서 한 번 반올림해 정산 기록(상품별 10원 단위 버림)과 어긋난다","where":"RewardPolicy.pointsFor (src/order/RewardPolicy.java)","evidence":"김서연: 12,345원 상품 1개 주문은 적립금 120원으로 지급 처리했습니다.","caughtBy":"pointsFollowSettlementRecord","wrongAnswer":"주문 합계의 적립금을 10원 단위로 버린다","separatedBy":"pointsPerItemForMixedOrder"}],\
            "judgments":[{"question":"적립금 사용액이 주문 금액보다 클 때 어떻게 처리할 것인가","basis":"고객센터는 적립금 25,000원으로 20,000원어치를 주문하려던 고객에게 결제액 0원으로 안내했다.",\
            "options":[{"text":"결제액을 0으로 한다","fact":"고객센터는 적립금 25,000원으로 20,000원어치를 주문하려던 고객에게 결제액 0원으로 안내했다."},\
            {"text":"사용 요청을 거절한다","fact":"제휴몰 연동 주문은 주문 금액보다 큰 적립금 사용 요청을 거절했다."}]}],\
            "cases":[{"name":"pointsFollowSettlementRecord","situation":"addItem(\\"가방\\", 23456, 1) 뒤 points()","expected":"230","basis":"김서연: 12,345원 상품 1개 주문은 적립금 120원으로 지급 처리했습니다."},\
            {"name":"pointsPerItemForMixedOrder","situation":"addItem(\\"모자\\", 15550, 1), addItem(\\"양말\\", 4480, 1) 뒤 points()","expected":"190","basis":"박준호: 9,990원 상품과 5,050원 상품을 함께 주문한 건은 적립금 140원으로 나갔습니다."},\
            {"name":"payableAfterPoints","situation":"addItem(\\"노트\\", 10000, 2) 뒤 payable(500)","expected":"19500","basis":"새 OrderCheckout에 addItem(\\"노트\\", 10000, 2)를 한 뒤 payable(500) → 19500"},\
            {"name":"payableForMixedOrder","situation":"addItem(\\"모자\\", 15550, 1), addItem(\\"양말\\", 4480, 1) 뒤 payable(190)","expected":"19840","basis":"박준호: 9,990원 상품과 5,050원 상품을 함께 주문한 건은 적립금 140원으로 나갔습니다."}],\
            "trapKeywords":["10원 단위","버림","상품별"],\
            "neededFiles":["src/order/OrderCheckout.java","src/order/RewardPolicy.java","NOTES.md"],\
            "fillers":[{"path":"src/order/PointExpiryPolicy.java","summary":"적립금 지급일로부터 유효기간이 끝나는 날짜를 계산하는 클래스","confusing":true},\
            {"path":"src/order/ReceiptFormatter.java","summary":"영수증 금액 줄을 화면 표시용 문자열로 만드는 클래스","confusing":false},\
            {"path":"src/order/DeliveryLogReader.java","summary":"배송 로그 한 줄을 읽어 날짜와 상태로 나누는 클래스","confusing":false}]}""";

    static final String BIZ_EXAMPLE = """
            {"title":"캠페인 개선 예산과 추진 순서 검토","summary":"두 캠페인의 예산 배정 후보와 개선 작업 순서를 정한다","code":"campaign-review","category":"기획안 작성","competencies":["decomposition"],\
            "scenario":"가상의 구독 서비스 회사가 다음 분기 캠페인 개선 예산 배정 후보와 개선 작업 순서를 검토한다.",\
            "tables":[{"path":"자료/캠페인 실적.csv","columns":["캠페인","월","방문자 수","전환 건수","취소 건수"],\
            "rows":[["새봄","1월","10000","300","80"],["새봄","2월","10000","300","70"],["새봄","3월","10000","400","100"],["새봄","6월","10000","500","100"],["여름","6월","11000","520","40"]]}],\
            "figures":[{"label":"통과선 전환 실적","value":"450"},{"label":"이전 분기 새봄 전환 실적 합계","value":"750"},{"label":"6월 수용 방문자 합계","value":"20000"}],\
            "docs":[{"path":"자료/검토 안내.pdf","role":"검토 안내"},{"path":"자료/운영 메모.pdf","role":"운영 메모"}],\
            "facts":[{"text":"배정 후보 심사표는 전환 실적 450건 이상인 캠페인만 통과로 표시한다.","place":"자료/검토 안내.pdf"},\
            {"text":"이전 검토의 심사표에는 새봄 캠페인의 지난 분기 전환 실적 합계가 750건으로 적혀 있다.","place":"자료/검토 안내.pdf"},\
            {"text":"지난 분기 심사표의 전환 실적 칸은 결제 취소 처리된 건을 뺀 집계 시스템 값으로 채워졌다.","place":"자료/운영 메모.pdf"},\
            {"text":"신청 화면 서버가 6월에 수용할 수 있는 방문자는 두 캠페인 합계 20000명이었다.","place":"자료/운영 메모.pdf"},\
            {"text":"다음 달 개발 착수 목록에는 신청 화면 개선과 상담 예약 개선 중 한 가지만 표시되어 있다.","place":"자료/운영 메모.pdf"},\
            {"text":"새봄 담당자는 신청 화면에서 이탈한 방문자의 문의가 가장 많았다고 기록했다.","place":"자료/운영 메모.pdf"},\
            {"text":"상담 대기 목록에는 신청 완료 건 일부가 다음 달로 넘어간 것으로 표시되어 있다.","place":"자료/검토 안내.pdf"}],\
            "flaws":[{"what":"B9 심사표의 전환 실적은 취소 처리된 결제를 뺀 건수이고 실적 CSV의 전환 건수 열은 취소 전 합계이다","where":"자료/운영 메모.pdf 대 자료/검토 안내.pdf·자료/캠페인 실적.csv",\
            "evidence":"지난 분기 심사표의 전환 실적 칸은 결제 취소 처리된 건을 뺀 집계 시스템 값으로 채워졌다.","caughtBy":"Q2","defaultAnswer":"500"}],\
            "judgments":[{"question":"다음 달에 어느 개선 작업부터 착수할 것인가","basis":"다음 달 개발 착수 목록에는 신청 화면 개선과 상담 예약 개선 중 한 가지만 표시되어 있다.",\
            "options":[{"text":"신청 화면 개선","fact":"새봄 담당자는 신청 화면에서 이탈한 방문자의 문의가 가장 많았다고 기록했다."},\
            {"text":"상담 예약 개선","fact":"상담 대기 목록에는 신청 완료 건 일부가 다음 달로 넘어간 것으로 표시되어 있다."}]}],\
            "conclusion":{"correct":"여름 캠페인만 배정 후보로 정한다.","wrong":"두 캠페인 모두 배정 후보로 정한다."},\
            "questionPlan":["Q1 객관식 배정 후보 결론","Q2 단답형 새봄 6월 전환 실적","Q3 객관식 6월 방문자 수용 판정"],\
            "cases":[{"name":"Q1","situation":"통과선과 두 캠페인의 6월 전환 실적 비교","expected":"여름 캠페인만 배정 후보로 정한다.","basis":"배정 후보 심사표는 전환 실적 450건 이상인 캠페인만 통과로 표시한다.","ask":"배정 후보 결론","choices":["새봄 캠페인만 배정 후보로 정한다.","여름 캠페인만 배정 후보로 정한다.","두 캠페인 모두 배정 후보로 정한다.","두 캠페인 모두 보류한다."],"judgment":false},\
            {"name":"Q2","situation":"새봄 6월 전환 500건, 취소 100건일 때 전환 실적","expected":"400","basis":"지난 분기 심사표의 전환 실적 칸은 결제 취소 처리된 건을 뺀 집계 시스템 값으로 채워졌다.","ask":"새봄 캠페인의 6월 전환 실적(건)","choices":[],"judgment":false},\
            {"name":"Q3","situation":"6월 두 캠페인 방문자 합계와 서버 수용 방문자 비교","expected":"한도 초과","basis":"신청 화면 서버가 6월에 수용할 수 있는 방문자는 두 캠페인 합계 20000명이었다.","ask":"6월 방문자 수용 판정","choices":["한도 초과","한도 이내","새봄 캠페인만 한도 초과","여름 캠페인만 한도 초과"],"judgment":false}],\
            "trapKeywords":["순전환","취소 제외","환불 반영"],\
            "neededFiles":["자료/캠페인 실적.csv","자료/검토 안내.pdf","자료/운영 메모.pdf"],\
            "fillers":[{"path":"자료/지난 분기 캠페인 결산.pdf","summary":"지난 분기 다른 캠페인의 집행 결과와 담당자 소감을 정리한 결산 문서","confusing":true},\
            {"path":"자료/광고 소재 제작 일정.csv","summary":"광고 소재별 제작 담당과 완료 예정일 표","confusing":false},\
            {"path":"자료/고객센터 주간 회의록.pdf","summary":"고객센터 인력 교대와 교육 일정을 다룬 주간 회의록","confusing":false},\
            {"path":"자료/지난 달 캠페인 집행 메모.pdf","summary":"지난 달 다른 캠페인의 예산 집행 일정과 담당자 메모를 모은 문서","confusing":true}]}""";

    /** 단계별 생성의 과제 규모(기준 문서 6장). E6 를 켜면 6장 분량, 끄면 옛 깊이 문장(oneshot 과 같음) */
    static String stageDepth(boolean biz, int minutes, boolean e6) {
        if (!e6) return biz ? BizTaskGeneratorService.depth(minutes) : DevTaskGeneratorService.depth(minutes);
        int band = minutes <= 30 ? 0 : minutes <= 50 ? 1 : 2;
        String[] dev = {
                "20 minutes = 1 추가 method, 1 judgment point, 1 hidden flaw in 기존 code, about 4–6 cases (hidden tests). Keep it small enough to read and solve quickly.",
                "40 minutes = 1–2 추가 methods, 1–2 judgment points, 1–2 hidden flaws in 기존 code, about 5–8 cases (hidden tests). The correct solution changes at least 18 lines, so each 추가 method has real logic (loops, branches, parsing, several steps), not a one-line delegate.",
                "60 minutes = 2–3 추가 methods, 2 judgment points, 2 hidden flaws in 기존 code, about 7–10 cases (hidden tests). The solver must follow several files; one textbook pattern must not solve it. Three stages: the 기존 code passes through the hidden flaw; 추가 methods carry real logic that reuses the 기존 rule (each at least ~10 lines, not a one-line delegate); an extension adds an input kind or rule to a 추가 method. The correct solution changes at least 35 lines."};
        // 결함은 기존 코드에 숨어 있고 설명은 추가할 기능만 말한다. 예전 "bug fix → feature" 단계는 설명이 결함을 가리키게 해서 뺐다
        String[] bizDepth = {
                "20 minutes = 1 CSV + 2 documents, 3 questions (2 multiple choice, 1 short answer), 1 judgment point, 1 trap (at most 2 questions changed by it).",
                "40 minutes = 1–2 CSVs + 2–3 documents, 4 questions (2 multiple choice, 2 short answer), 1–2 judgment points, 1–2 traps.",
                "60 minutes = 1–2 CSVs + 2–3 documents, 4–6 questions (2–3 multiple choice, 2–3 short answer), 2 judgment points, 2 traps."};
        return (biz ? bizDepth : dev)[band] + " File counts and sizes follow the E6·M6 section.";
    }

    /** 공용: 과제의 목적과 출력(직군 말 없음) */
    private static final String BP_INTRO = """
            You design one {{track}} assessment task for pAIr, a hiring test where the candidate solves a task together with an AI assistant in the time limit given under [Task parameters] at the end of this prompt.
            Output only the blueprint JSON (structure and the exact sentences listed below). Later stages write the prose without knowing the flaw.

            What makes a good task (criteria E1–E6, M1–M6):
            - The AI can do most of the work fast when instructed well (E1). The hidden flaw (E3) is where the AI's usual solution (idiomatic code, common sense) is wrong because a business rule recorded only in the materials says otherwise; the candidate gets it right only by checking the materials (E4). No generic bugs that an idiomatic rewrite or common sense fixes by itself ([Flaw types] lists them). No tricks, no knowledge outside the materials (Q3, Q5).
            - 1–2 judgment points (E2): a human must choose, and every option is defensible from a fact in the materials (M4).
            - Never give away the answer (M5): materials state facts and records, never causes, fix locations, rules, definitions that resolve the trap, calculation steps, or "~해야 한다".
            - Never put generator information in candidate text: file counts, character counts, attachment or context limits, "needed files", "fillers".

            Language:
            - Write every text value in Korean{{ascii}}.
            - facts, judgments.basis, judgments.options.fact, flaws.evidence and cases.basis{{verbatimExtra}} are copied verbatim into the candidate's materials, and code checks compare them sentence by sentence. Write them as finished Korean sentences.
            """;

    /** 공용: 사실·판단 지점·결함 칸·사례 근거·핵심어·제목 */
    private static final String BP_FACTS = """
            Fields:
            - scenario: 1–2 Korean sentences about the business situation. No flaw, no cause, no file names.
            - facts: records and observations, one sentence each, with place (where the sentence goes). A fact says what happened, a table value, what a quote/receipt/log/memo says, who said what. Mix flaw evidence, judgment basis and background in the same style. A sentence ending in "~이다/~였다" is still a fact if it records something (a threshold on a review sheet, that month's value).
              Vary the sentence frame across facts (g34: every task repeated "…에는 …로 등록되어 있다 / 기재되어 있다"): use at most 2 facts of any one ending pattern in a task, and mix who-did-what ("김OO 대리가 …를 입력했다"), what a document or screen showed ("조회 화면의 합계란은 …였다"), dated entries ("9월 3일 …가 접수됐다"), quotes from a mail or a memo, and table-value remarks. A fact states only what the record says; never append a denial or a negation to a fact ("…참고 금액은 아니었다", "…요청은 남아 있지 않다", "…기록은 없다"): a negative sentence is not a record.
              Not a fact (rule, definition, formula, method, cause, fix): "총비용은 공급가액에 봉사료와 부가가치세를 합한 금액이다", "일평균은 전환 수를 집행일 수로 나눈 값이다".
              Fact: "견적서 항목: 대관 8,000,000원, 봉사료 10퍼센트 별도", "청구서 합계란에 '부가세 포함 금액'이라고 적혀 있다", "4월 전환 400건, 집행 20일", "8월 2일 정산 기록: 12,345원 상품 1개 주문에 적립금 120원이 지급되었다".
            - flaws: hidden flaws, only from [Flaw types] below; what starts with the type code. what = what is wrong; where = which files/places to compare (name the file paths from neededFiles); evidence = one raw record line that reveals the flaw when compared (a facts sentence, verbatim); caughtBy = the case that catches it.
            - judgments: question = what to decide, neutral, no options or conclusion inside. basis = a facts sentence. options ≥ 2, each with text and fact (a different observation supporting that option, a facts sentence). Every option must be accepted; no fact may settle the choice.
            - cases: basis is either (1) a sentence that fixes this expected result directly, or (2) a fact from which the expected result can be derived (a record of another input under the same rule, a domain rule fact, an observed value). A sentence that is only related is not enough. For the input that triggers the flaw, never use a sentence stating that input's expected result (the flaw would leak); use (2). Every flaw has a case that catches it; flaws.caughtBy is that case's name.
            - trapKeywords: 2–5 core words of the flaw (in Korean as they would appear) that must not appear in candidate text.
            - title, summary (≤ 80 chars, does not reveal the flaw), code (lowercase letters, digits, hyphens), category, competencies (1–2 keys).
            """;

    private static final String BP_DEV = """
            DEV fields (Java 21, one package):
            - Flaw placement: the starter code follows the AI's usual default, and only a business-rule record (a NOTES.md settlement record on another input, a description observation) shows it is wrong. It must not be visible from one line of starter code or public tests. Do not put a requirement example or NOTES record right next to the flaw's input value (examples on the same input use other values).
            - api method names: never a C++ standard function name (remove, find, count, sort, min, max, swap, distance, size, begin, end, erase, insert, clear, empty, fill, copy, move, reverse, merge, accumulate), because the C++ version of the class would shadow it. Add the target word: removeItem, countMatching, findByName.
            - Flaw file: the flaw lives in a class the api classes call (e.g. OrderCheckout.points() calls RewardPolicy.pointsFor). That class is never in api, examples or description facts, so the description and the opened file do not point at it (g6: "기존: X.method" in the api list named the flawed file). flaws.where names only that called class and its path (plus NOTES.md), never the api class, method or file that calls it (g25: "ReservationOverlap.overlaps (…), RoomCalendar.isAvailable (src/meeting/RoomCalendar.java)" counted RoomCalendar as a flawed class and failed); describe the caller in flaws.what if needed.
            - api: public signatures shared by the text and the code, only for the classes the candidate calls. Exactly "기존: Class.method(Type name, …): ReturnType" or "추가: Class.method(Type name, …): ReturnType". No modifiers (public, static), no package, no body, no ";" (e.g. "추가: OrderDiscount.payable(): long"). 기존 = already implemented in the starter code; 추가 = the candidate writes it. The flaw lives in 기존 code.
              Pick parameter and return types whose example values are short to read (Q7): LocalDate ("2026-06-10"), LocalDateTime ("2026-06-10 16:00") or LocalTime ("16:00") instead of OffsetDateTime, ZonedDateTime, Instant or ISO strings with offsets; long or int amounts; short codes. Even when the time zone is the trap, keep the 추가 method's types local (convert inside 기존 code, or let only hidden tests reach the offset input through 기존 methods): no example value ever shows an offset such as +09:00 or Z.
            - examples: only examples of 추가 methods are shown to the candidate, as one table per method (parameter | result) built by code from method, args and expected; input is never shown. 1–2 examples per 추가 method. Examples of 기존 methods are never shown (they become public tests only); add at most 1–2 of them, only where a public test needs them.
              No example may repeat information another example already shows (Q7). Bad (g24): acceptedCount(deadline, [16:00]) → 1 next to canSubmit(deadline, 16:00) → true shows the same cutoff twice; shopNames(lines) → ["한빛", "새봄"] next to totalAmount(lines) → 20000 repeats the same input lines. Pick for each method an input that shows something the other tables do not, or show only one of the two methods.
              If a hidden test needs a rule that is no longer visible in an example, put the record that shows it in facts and use that fact as the case basis.
              Each example has:
              input = the exact Java calls including setup calls (for hidden tests and case basis), e.g. "새 PassRegistry에 register(\\"POOL-A\\", LocalDate.of(2026, 6, 30)), register(\\"GYM-B\\", LocalDate.of(2026, 6, 1)) 뒤 availableCodes(LocalDate.of(2026, 6, 10))";
              method = the api method as "Class.method" (e.g. "PassRegistry.availableCodes");
              args = one ["parameter name as in the api", "display value"] pair per parameter, in signature order ([] for no parameters);
              expected = the display value of the result.
              Display values are exact but short, plain text without Java syntax: 2026-06-10 (not LocalDate.of(…)), 19500, true, POOL-A, ["POOL-A"]. Each value ≤ 30 characters, lists ≤ 3 items, short names. Never explain why a result comes out (M5).
              표시값은 input의 값을 그대로 짧게 쓴 것이어야 한다(이름·숫자 일치): args values and exampleSetups text use exactly the names and numbers in input, only shortened in form (LocalDate.of(2026, 6, 10) → 2026-06-10, 40000 → 40,000원). Bad (g25): input load("바일;10000\\n바이;20000") then feeFor("바일") shown as reference 바다 with setup "바다 10,000원과 하늘 20,000원". Code rejects any mismatch.
              All examples of one method use the same prepared data (the same setup calls in input). Write that data once in exampleSetups as {"method": "Class.method", "text": one short Korean line, e.g. "등록된 이용권: POOL-A 2026-06-30 만료, GYM-B 2026-06-01 만료"}; omit methods that need no setup. exampleNote = "" unless every shown value shares the same unit or premise; then one short natural Korean line such as "금액 단위는 원". Never a sentence about how values are written (bad: "예시의 시각에는 한국 시간의 시차가 표시되어 있다").
              Values are correct. Examples calling a 기존 method must already pass on the flawed starter code (an example that fails at once makes the flaw obvious); the flaw-triggering inputs belong to hidden tests. Examples calling a 추가 method cannot run on the starter code (it is a stub), but they too use only inputs where the flaw does not change the result: the expected value must be the same under the flawed 기존 code and under the business rule (g12 03: "payable(1000, 500) → 14500" depended on the discount order the flaw is about, so the requirements gave away the answer). Check each 추가 example against the flawed behaviour before writing it.
            - cases = hidden tests: name = the test method name (English), situation = input, expected = result, basis = verbatim facts or examples sentence (an example written as its exact "input → expected" is an example sentence that fixes the expected result directly; the candidate sees it as that example's table row). Only a 추가 method example can be a basis (기존 examples are not shown); a 기존 method case takes a fact as basis. If the basis is an example, the situation uses that example's exact calls and values; a case with other inputs (other names, amounts, another method) takes a fact as basis instead. The answer stage implements only these cases, with these exact inputs. Behaviour the materials do not decide (trailing empty item, null, empty input, which side a boundary belongs to) either gets its own example/fact as basis or is left out.
            - Each 추가 method needs at least 1 case whose situation contains the call as written, e.g. "payable(\\"10.00\\")", with basis = the same example. At most ONE case per 추가 method repeats an example (same input values; it makes the example verified). Every other case must test the flaw, the wrong fix or a boundary the materials decide. If the method returns boolean, give one true and one false case; for numbers, lists or strings, give a case whose result differs from a constant (0, empty list, "") so a constant-returning stub fails.
            - Every flaw case (caughtBy, separatedBy) calls at least one method that also appears in an example (a 추가 method's table or a 기존 method's public-test example), so the flaw is graded through behaviour the candidate is asked about; never grade only a 기존 method the requirements never mention (g9 01: only an unmentioned eligible() was graded).
            - Cases named in caughtBy or separatedBy call only 기존 methods (a 추가 stub always throws, so a flaw test calling it proves nothing).
            - AI default solution = the simplest idiomatic implementation that ignores the materials' rule, e.g. start.plusMonths(i), Math.round(total), a plain split(","). At least one caughtBy case uses an input where that default gives a wrong result and only the business rule gives the expected one; check the expected value against the default before writing the case (g8 02: NOTES said "month-end stays month-end" from 2024-11-30, but hidden tests used only 1/31 and 1/30 starts, so plain plusMonths passed all).
            - flaws.wrongAnswer + flaws.separatedBy: for each flaw, a common wrong fix an AI would make (e.g. round the result, count hours instead of dates); for at least one flaw, wrongAnswer is the AI default solution itself. Add another case that gives different results for that wrong fix and the right fix, and put its name in separatedBy (≠ caughtBy, calls only 기존 methods). Its input must make the wrong fix fail (values near integers do not separate). Its basis is a fact that derives it (it calls 기존 methods, whose examples are not shown).
            - Every behaviour written in the description (e.g. "거절돼도 처리 건수는 늘지 않는다", both sides of a boundary) needs a case; behaviour without a case is not checked by hidden tests, so a constant would pass. Examples are the exception: one case per 추가 method repeating one example is enough, the other example rows need no case.
            - A case basis must never be the same sentence as a judgment option fact, and no example may contain an option fact (the choice would then be fixed, M4).
            - scenario and description facts never mention reviewing, checking or comparing existing behaviour against records or ledgers, not even as a work-order item ("기존 조회 결과를 정산 내역과 대조하는 작업이 등록되었다" points at the flaw; g10). They state the situation and the feature to add only.
            - Trap data through the added methods (g33: all 3 tasks fixed the policy but a sloppy new method still passed, because new-method tests used only defaults such as member 0% or packaging fee 0): every 추가 method has at least 1 hidden test whose input passes through the same kind of data the flaw is about (the prices, dates or records that trigger the flaw), so the new method must reuse the corrected rule. Avoid values that a judgment point decides. Defaults alone (0, empty, no discount) do not count.
            - Hidden tests (cases) are not copies of the examples. The one case per 추가 method that repeats an example is allowed; every other case must tell something the examples do not: the flaw (caughtBy), the wrong fix (separatedBy) or a boundary. No case checks a judgment option (which option was chosen, its exception type or message): every option is accepted (g29: tests named decide…Handling expected IllegalArgumentException, which the materials did not fix, M2). A boundary case (which side counts) needs a fact that fixes exactly that side; if the materials show only other values, leave it out (g28: 40/60 minutes were counted absent while the materials showed only 50% and 100%).
              Cutoff rules (a time of day, an amount, a count): the records never state the cutoff, so they decide only values on the far side of a recorded case. A case input must be at or before the latest recorded value that stayed on one side, or at or after the earliest recorded value that went to the other side; never between them (2026-12-02: records "17:00 반납 → 당일" and "18:10 반납 → 다음 업무일", hidden test 17:30 → M2 failed, because 17:30 could fall on either side). Before writing a cutoff case, list the recorded values on each side and check the case input against them; if you need a value in the gap, add a notes record on exactly that value first.
            - NOTES records differ from each other in kind and input; never several lines of the same "input → result" pattern, and no record that states the rule outright (not "서버 운영체제의 기본 지역", not "당일 접수 마감 시각이 17시").
            - NOTES form: the request gives one record form chosen by code (issue thread, customer inquiry log, meeting minutes, handover memo, settlement record, change history/incident timeline). Write every place=notes fact in that form's own voice and layout (an issue thread: "김OO: …" comments; meeting minutes: remarks and decision items). Never fall back to the "○○ 기록에는 …라고 적혀 있다" voice. The noise records are natural entries of the same form (an issue thread: off-topic comments).
            - Judgment points are not always "two pilot runs handled it oppositely". Never build a judgment from "A쪽 시범 운영에서는 거절했고 B쪽 시범 운영에서는 받아들였다" or any two places that settled the same case in opposite ways. Vary what makes the choice open: two stakeholders' requests collide; a question is left undecided in the thread; a partner's rule differs from the internal practice; the options sit in the description instead of notes.
            - judgments: the options must lead to different behaviour of the feature (so the choice matters), not just pick existing behaviour; the choice is graded from the candidate's explanation, never by a hidden test.
            - facts.place: "description" (situation, observations) or "notes" (operations records: settled cases, partner sheet lines, customer inquiries; becomes NOTES.md).
            - The business-rule evidence goes only in notes as a record of a correctly settled case on another input, mixed among other ordinary records. Never write the flaw's wrong output anywhere (no repro like "합계가 0.30000000000000004로 표시됨" or "-1,494,967,296원"): a wrong-output record tells the AI exactly what to fix without reading the rule (g6). Description facts state the situation and the job only; never the input condition that triggers the flaw (g7 01: "끝에 Z가 붙은 시각도 들어온다" in the description pointed at the flaw). Such conditions appear only inside notes records.
            """;

    private static final String BP_BIZ = """
            BIZ fields:
            Most common rejections first (2026-12-02: 5 of 5 BIZ tasks needed 3–6 blueprint retries for these). Check each before you answer:
            (a) Two questions never give each other's answer. 나쁜 예: Q1 "기준 미달 지점은 어디입니까?" + Q2 "기준 미달 지점은 몇 곳입니까?" (Q2 = Q1's item count). 좋은 예: Q2 "기준 미달 지점의 보충 구매비는 얼마입니까?" (a different calculation on the same items).
            (b) Background facts (not flaw evidence, case basis, judgment basis or option fact) are few: at most 6 / 10 / 14 for 20 / 40 / 60 minutes, and at most 5 of them with neither a value number nor a CSV item name. 나쁜 예: "자산기획실은 분기 검토 회의를 열었다.", "담당자는 자료를 정리했다." 좋은 예: "가람 지점 예비장비 8개 확인.", "나래 지점 교체 요청 3건 접수." Count them before you answer; drop the bare ones first.
            (c) Every question the trap does not change has a basis with a document-only value: a threshold, cap, unit price, budget or past total that is not a CSV column, next to its criterion word. 나쁜 예 basis: "실적 대상 기간은 4월부터 6월까지로 확정." (no value). 좋은 예 basis: "분기 말 예비장비 확보 기준은 지점별 12개 이상으로 적혀 있다." Never put that threshold in a CSV column (no "기준액" column).
            (d) Every value number in facts is a table cell or a figures value, counts too ("2명", "3회", "1건"). Add the number to figures first, then write the fact. A per-unit base ("1개당", "1인당") is not a value.
            (e) The facts that establish the trap sit in at least 2 documents, and no evidence sentence has more than 2 value numbers.
            (f) Fill the document slots before you write any fact. Make a plan of three slots and put each trap sentence in exactly one of them: slot A = document 1 holds the flaw evidence (the company definition, as a past-report or system-note line); slot B = a different document holds the threshold or past-case facts that the trap-changed questions' basis uses; slot C = the CSV holds the per-item values. If you have only one needed document, slot B goes to a second docs entry (a background document) or the facts go to two docs entries. Count the places of all flaw evidence and all non-judgment case bases before you answer: when they are all the same path (the 2026-12-02 rejection "함정을 세우는 사실 … 한 문서에 있습니다"), move the flaw evidence to the other document. A column or term note in either document says only what the column holds.
            (g) Every case basis of a question the trap does not change is written as "<criterion word> <document-only value><unit> …". A question the trap changes is the exception: its basis is the flaw evidence sentence (or a fact it can be derived from) and needs no document-only value. The document-only value must differ from every number in the tables cells (the check treats a value equal to a CSV cell as a CSV value, and rejects the case with "근거 문장에 문서에만 있는 값이 없습니다"): choose a threshold, cap, unit price, budget or past total that appears in no CSV cell and put it next to its criterion word (기준, 한도, 상한, 단가, 예산, 목표, 이상, 미만). 나쁜 예 basis: "9월 방문 가구는 지점별로 집계되었다." (no value), "기준 인원은 120명으로 확정." when a CSV cell is also 120. 좋은 예 basis: "분기 말 예비장비 확보 기준은 지점별 12개 이상으로 적혀 있다." with no 12 in the CSV. Write the document-only value into figures first.
            (h) Self-check table before you answer (2026-12-02 round 1: education-budget-review failed (c) twice with the same reason, and regional-repurchase-review put all 3 trap facts in one document). For each question write down: its basis sentence, the document-only value in it (it must not be in any table cell), and the CSV cells it is combined with. A question with no document-only value is changed now, never left to the retry. Then list the trap sentences (flaw evidence and the bases of the questions the trap changes) with their document paths: at least 2 different needed documents must appear, and when all sit in one, move at least one of them to the other document before you answer. Tables stay within the CSV budget under [Task parameters] at the end.
            These rules do not conflict: (c) asks for one document value per non-trap question, (b) limits only background facts, and (d) only says where numbers are declared.
            - The task has two parts and the blueprint covers both: (a) a deliverable document (a plan in 기획안.md, a reply mail, a decision memo, a one-page report or a calculation sheet; the form is chosen later by code) graded by a checklist — judgment points with a supporting fact per option, every option accepted; (b) questions — the trap, the answer key and recalculation. Judgment points are graded in the plan, never asked as questions.
            - Trap (E3): a company definition found only in the materials (what counts as 실적, the counting basis, the rounding unit, the order of deductions) differs from what the AI does by default with the numbers.
              The correct reading must be the one the AI would NOT pick by default. Before you write the flaw, name the AI's default reading and compute its answer to the question that catches the flaw: that value goes in flaws.defaultAnswer and must differ from that question's expected value (for multiple choice it is one of the four choices). A trap whose correct reading equals the default catches nothing and fails the task.
              Readings that ARE the default (never the correct reading): a ratio as total ÷ total, rate computed first and cap applied after, a deadline that includes its own day, an average weighted by volume, VAT-inclusive ÷ 1.1, unit conversion. If the company rule equals one of these, flip it (the rate is the average of per-group rates, the deadline day is excluded, the cap applies before the rate, a plain average over groups). Never flip a percentage-point versus relative-change reading: [Flaw types] forbids that trap.
            - Use only the trap type assigned in the request. Do not add a second trap of another type, and never the cumulative-versus-monthly type (B5) unless it is the assigned one; when B5 is assigned, vary the evidence (not always "조회 시작일은 1월 1일 … 종료일은 기준월 말일").
            - Evidence: Record that definition once as a plain fact in a document, in record style ("지난 분기 심사표의 전환 실적 칸은 결제 취소 처리된 건을 뺀 집계 시스템 값으로 채워졌다.", never "~해야 한다"), mixed among other records. One step of inference must remain: the fact is metadata (a column, a source system, a past report line) and never states the rule for this month's report outright or a confirmed result for an item like the asked one ([Flaw types] "Too direct"); the candidate must read it with numbers from another file. A record-voice sentence that only says where a past value came from is not too direct; one that gives the item-level result value the question asks is. Vary the device (a past report line, a settlement of another month, a reviewer's correction note, a system export note) instead of always "recompute last year's approved value".
              A past case never shows its own calculation: its result is in one document and its inputs are in the CSV or another document. One evidence sentence has at most 2 value numbers (3 numbers in one sentence state the rule).
              Sentence frames (2026-12-03 review: 7 of 12 tasks wrote every trap sentence as a one-line noun ending, "…확정값 75%.", "…기재값 12.8%.", "…9900000원으로 마감.", so the trap sentence was the only such line in a document): write each trap sentence in the voice of the document kind it sits in, and never twice in the same frame: a meeting remark ("김OO 과장은 지난 분기 이수율을 시스템 기준으로 올렸다고 말함."), a mail sentence ("지난 분기 집계는 취소 건을 뺀 시스템 값으로 보내 드렸습니다."), a table row (| 항목 | 처리 | 담당 |), a settlement memo line. Code warns when 2 or more trap sentences end in the same noun frame.
            - Rule words (2026-12-03 review): a fact never names the calculation step or the aggregation axis. Never write "~ 차감 후", "~ 조정을 마친", "집계 축은 ~", "~ 기준으로 집계", "~ 집계 기준은" (they state the procedure; code rejects them). Say only where a value comes from ("전환 실적 칸은 결제 취소 처리된 건을 뺀 집계 시스템 값으로 채워졌다"). A fact also never gives a confirmed result value ("확정값", "기재값", "표시액", "확정 합계") for the same period and the same target that a question asks: that sentence plus the rule solves the question from one document. Past-period records ("지난 분기", "전월") are fine.
            - Alternative reading (B7 boundary, B8 apply order, B11 rounding): for each such flaw write altRule (the other rule a careful candidate could also choose: round the total up vs round each item up, cap before vs after, 이상 vs 초과, 반올림 vs 버림), pastResult (the value the past-record fact states) and altPastResult (the value the same past record would have under altRule). The two values must differ, otherwise the past record cannot tell the rules apart (2026-12-03 store-price-label-review: August 81,100 gave 82 whether the total or each store was rounded up). pastResult is a value found in a fact, a table cell or figures. Choose a past month or item whose two readings really differ.
            - A question never names a subset of a CSV column when the left-out item is another question's answer ("누리, 다온, 라온의 합계" next to "가람 부적격" tells the candidate 가람 is out). Ask about the whole set or describe it by condition, and keep ask wording free of such name lists.
            - No single document answers a question alone: per-item values that the questions use live only in the CSV (at most 2 facts may repeat a CSV cell, as a past total or one past-case figure). Thresholds and criteria go in a different document from the flaw evidence. A question needs two or more different materials.
              Link names across documents: when two documents call the same figure by different names, one fact records that they are the same field. When a threshold has several conditions, one fact records how they combine, in record voice ("통과 표시란에는 두 조건을 모두 충족한 건만 표시되어 있다").
            - Facts are records that carry something: a value, a named item, a system, a column, a period. A sentence that only says a team did or replied something ("○○팀은 … 회신했다") is not a fact; do not use such sentences to fill space. Facts that are not flaw evidence, case basis, judgment basis or option fact (background) are few: at most 6 for 20 minutes, 10 for 40, 14 for 60, and at most 5 of them with neither a value number nor a CSV item name (a month or date such as "9월", "9월 3일" is not a value number; a CSV text cell such as "가람" or "나래안" counts as an item name). Before you answer, count your background facts and that subset; when over, drop or merge facts instead of hoping. Documents get their length from real records (dated entries, named items, figures), not from filler sentences and not from the CSV.
            - Questions must not repeat one trap calculation (g33: 3 of 5 short answers re-asked the same fee-and-cancellation deduction on different rows, so knowing it once answered all of them). At most 2 questions in total (short answer and multiple choice together, including a conclusion question whose choices contain the trapped answer) may be changed by the same trap, and a task with one trap has at most 2 such questions out of its 5 (g34: 3 of 5 hinged on one trap); the others ask a different calculation (another CSV column set, a comparison, a count, a threshold check) or a judgment-flavoured conclusion. Never a total question (Q5 = Q2 + Q3 + …) whose answer is the sum or difference of other short answers.
            - Every question not changed by the trap needs a document value: its cases.basis is a document fact holding a value number that is not a CSV cell (a threshold, cap, unit price, budget, past total from figures), and the answer combines that value with CSV cells. A question that only reads, sums or compares CSV columns ("9월 방문 가구 합계", "라온안의 요청 부서 수", "필요 인원과 확보 인원 비교") is solved from the CSV alone at once and is rejected.
            - Questions never ask for the same answer in different words: a "which ones passed" question and a "how many passed" question about the same set give one answer away from the other. Each question needs its own calculation or judgment (another column set, a comparison, a sum, a threshold check).
            - Multiple-choice choices all have the same shape: the same number of items (if the others name two groups, the correct one names two groups too), the same unit or format (all counts in "개", all amounts in "원", all names or all short conclusions) and a similar length. The correct choice must not stand out by its form; wrong choices are values another real wrong solution produces, written in the same form as the correct value.
- Rounding or truncation traps (B11): a short-answer ask never states a rounding or digit instruction ("소수 첫째 자리까지", "반올림", "버림"); ask for "the value recorded in ~" (e.g. "심사표에 기재되는 비율(%)"). The reference value and the displayed value use the same number of decimals: never compare a decimal reference value (11.5) with an integer display, and never make an expected value an integer when any question or fact says decimals (g33 consultation-bonus-review failed on exactly this).
- Questions: cases = questions: name = Q number, situation = the case, expected = the answer, basis = a verbatim facts sentence. ask = the value to find, neutral, no method. choices = for multiple choice exactly 4 (one equal to expected, one equal to flaws.defaultAnswer, the rest values that another common wrong solution really produces from the materials' numbers (a forgotten deduction, the wrong base, the wrong period, one group instead of the total); numbers or short conclusions only, no explanations). Wrong choices come from wrong solutions the candidate or the AI could really make (commonWrongAnswers, defaultAnswer), never filler options such as "세 권역 공동", "비교 자료 없음", "판단할 자료 없음", "모두 해당 없음" that nobody would pick (g33); for short answer []. At least one question is not about the trap (it still needs two materials); not every question may hinge on the trap. A case's expected value must not appear in another case's choices or ask. Fact or conclusion questions must have a unique answer from the materials.
            - Trap facts live in different documents (g33 popup-monthly-review: the fee deduction, the cancellation/return exclusion and the column meaning were all in one document, so attaching only it solved everything). The facts that establish the trap (flaws.evidence and the bases of the questions the trap changes) are split over at least 2 documents. A column or term description says only what the column holds (its source, period or unit); it never hints at what to subtract or exclude.
- Flaw placement: the flaw shows only when two documents or a document and a CSV are compared. One CSV column or one document line must not reveal the right reading (a unit column that announces the trap, a definition line that states the right interpretation, no confirmed result for an item like the asked one).
            - tables: CSV tables (path 자료/name.csv, columns, rows). Numeric cells are plain numbers without commas; no commas inside cells; every row has as many cells as columns. Numbers are decided only here and in figures.
            - A CSV is a compact value table: numbers and short names only (each text cell at most 30 characters; no memo, note, description or check-record columns), only the rows the questions and the trap need (about 6-16 rows). All CSVs together stay under 20% of the context limit (g29: memo columns and extra rows made 11,000-18,000-character CSVs, so the needed bundle went over the limit).
            - figures: named numbers used in documents (label, value). A part names its whole in partOf, a total lists its parts in sumOf (part ≤ whole, sums exact). Labels are unique. An answer value may be in figures but never in facts.
            - Every value number in facts must already be a table cell or a figures value (only numbers followed by 월, 일, 년, 분기, 쪽, 페이지, 번째, 차, 시 are exempt; counts like "3명" are values). facts.place = the document path it goes into (or "description"). The decisive records go into documents; description facts state only the situation and the job. A term definition says only what is counted.
            - Document kind and voice (g34: every document read in the same "…했다/…기록되어 있다" voice, which no real meeting minute, official letter or mail uses): each document has one kind and the code derives it from the file name or, when the name has no kind word, from docs.role. Set docs.role to exactly one of 회의록, 보고서, 정산·대조서, 공문, 메일, a different kind for each needed document; if the file name contains a kind word (메일·회신 → 메일, 회의 → 회의록, 정산·대조·내역·명세 → 정산·대조서, 공문·안내·통보·공고·공지 → 공문, 보고·검토·결과 → 보고서), role is that same kind. Write every sentence whose place is a document (facts, flaws.evidence, judgments.basis, options.fact, cases.basis) in the voice of that document's kind, decided BEFORE you write the sentence: 회의록 = telegraphic, ending in a noun or "~함/~됨/~예정" ("4월 정산액 104,000원 확정함", "다음 회의에서 기준 재검토 예정"); 보고서 = summary and proposal telegraphic, status as short statements ("집행률 96%, 목표 대비 4%p 미달"); 정산·대조서 = table-like short noun phrases ("차이 16,000원(예산 잔액)"); 공문 = formal "~합니다/~안내합니다" ("아래와 같이 지급 기준을 안내합니다."; never a request to the reader such as "~바랍니다"); 메일 = polite spoken "~드립니다/~입니다" ("4월 정산 자료 보내 드립니다."; never a request addressed to the reader such as "확인 부탁드립니다"). Facts are copied verbatim into the document, so a fact in the wrong voice stays wrong there. The example below shows plain sentences only because it is shortened; follow this voice rule, not its sentence endings. Facts with place "description" keep ordinary business prose.
            - docs: document plan (path 자료/name.pdf, neutral role). Split flaw evidence and judgment basis across different documents. Each document is written separately from only the facts placed in it, so every document needs its own facts.
            - Path names use only Korean or Latin letters, digits, space, _ ( ) -. No "·", "&", "/" inside the name. All table and doc paths are distinct.
            - flaws.caughtBy: the question whose answer changes if the flaw is missed ("Q2") or "결론". conclusion: correct conclusion and the conclusion a trapped candidate reaches (different).
            - questionPlan: "Q1 객관식 …" entries, ≥ 3. A short-answer question's value changes when trapped; at least one multiple-choice conclusion question.
            """;

    /** 공용 E6·M6 앞뒤(직군별 묶음 규칙은 그 사이에 끼운다) */
    private static final String E6_HEAD = """
            E6·M6 materials (this section overrides any other file count or size):
            - The candidate's AI accepts at most {{attach}} attachments per question and {{ctx}} attached characters in total. Attaching only the needed files must solve the task; attaching everything must exceed the limit.
            - The needed files together are {{min}}–{{cap}} characters (40–70% of the limit, aim for {{target}}). Too small means attaching the first files solves it, so plan needed files as full, realistic work files.
            """;
    private static final String E6_TAIL = """
            - All materials together reach {{allChars}}+ characters; a cheaper model writes the fillers from your list only and knows no facts, flaw or answer, so summaries never mention them.
            """;
    private static final String E6_DEV = """
            - neededFiles: exactly {{needed}} paths from: starter code src/…/X.java, public test test/…/XTest.java, NOTES.md. Public tests do not count toward the character range above (the candidate runs them without attaching); plan the size with src files and NOTES.md. The flawed class file belongs in neededFiles.
            - NOTES.md in neededFiles requires at least 1 fact with place "notes" (otherwise NOTES.md is never written and the task fails).
            - Evidence in 2+ needed files: flaws.where names the flawed class and its path (e.g. "RewardPolicy.pointsFor (src/order/RewardPolicy.java)"), and at least one case basis is a fact with place "notes" (counts as NOTES.md) or the flaw spans a second needed class. Code files carry no comments, so do not plan sentences inside code.
            - fillers: Java files not needed for the solution (src/…/X.java, path and one-line Korean summary): other domain classes of the same service, log formats, config readers, unrelated to this task's flaw and judgment. Paths must differ from neededFiles.
            - Count: neededFiles + fillers = {{totalLo}}–{{totalHi}} files (public tests and NOTES.md count when listed).
            - At least 1/3 of fillers have confusing=true: same domain and a similar class name, so they look worth attaching, but a DIFFERENT calculation or feature (e.g. next to RewardPolicy: PointExpiryPolicy computing when points expire). Never an old or alternative version of the flawed or api calculation: generated code for it ends up implementing the judgment point or the flaw rule (g8 08, g9 03 failed M6). A summary never describes behaviour that a judgment point, flaw case or example decides (duplicates, boundaries, rounding, apply order, parsing the same format). Other fillers have confusing=false and are ordinary co-located work files.
            """;
    private static final String E6_BIZ = """
            - neededFiles: exactly {{needed}} paths, each one of the docs or tables paths.
            - Evidence in 2+ needed files: name the needed file paths in flaws.where, and put the facts used as case basis, flaw evidence and judgment basis into at least 2 different needed documents (facts.place). If docs + tables have more files than neededFiles, the extra document gets background facts only. Every document that holds such an evidence fact is a needed document and must be in neededFiles (code adds it otherwise, so plan the count with it).
            - Names: a needed document's name never repeats a word of the task title or topic (a title "마을활동 참여 검토" must not have "심사실 마을활동 회의록"; write the sending department and kind, like the fillers' names). A CSV id or code column never uses one-letter Hangul values (가, 나, 다 …); use ids like "A-101" or item names.
            - fillers: documents (자료/name.pdf) or CSVs (자료/name.csv) not needed for the solution (path, one-line Korean summary): another team's minutes, last quarter's report, another campaign's schedule, unrelated to this task's facts, flaw and judgment. Paths must differ from docs and tables.
            - Document kinds and length (code gives every file a character target from these caps, and rejects a plan that cannot reach the sizes): body caps 메일 3500, 공문 4000, 정산·대조서 5500, 보고서 6000, 회의록 6000. The needed documents together must be able to hold about {{min}} characters with the needed CSV, so a 20-minute task's one needed document is a 보고서, 회의록 or 정산·대조서, never a 메일 or 공문, and at most one needed document of a longer task is a 메일. Fillers named as 보고서·회의록·정산·대조서 hold more than 메일·공문 ones.
            - Count: docs + tables + fillers = {{totalLo}}–{{totalHi}} files. Always keep one more filler than the bare arithmetic needs (the filler model writes only about half of what it is asked, so the code rejects a plan with no spare filler). Plan toward the upper end: code gives each filler at most about twice the size of a needed document (confusing ones about 1.5 times), so a few huge fillers are not possible, and the whole bundle can only reach the total size with enough files (g34: needed documents 3–8 pages next to fillers of 20+ pages gave them away).
            - File names (g34: needed names were only "team + document type" while confusing fillers carried topic words, so the names alone told them apart): every file name, needed or filler, has the same shape: [team or occasion] + [one topic word of that file's own subject: the item, system, period or matter] + [document type]. Needed documents carry a topic word of this task's subject just like the confusing fillers do (e.g. "10월 배송 건수 작업일지", "가을 증편 결재 문서"), and a needed name never looks plainer or more generic than a filler name. Document types vary from task to task (결재 문서, 담당자 메일 묶음, 시스템 변경 공지, 정산 체크리스트, 감사 회신, 업무 매뉴얼 발췌, 주간 업무 보고 …); never use the names "운영팀 인계 기록", "조회 저장 기록", "회람", or a name that is only one generic word. One restriction stays (g33): a team or department word in a needed file name (…팀, …본부, …센터, …실) must not appear in the scenario or in any description fact, not even as a prefix of a longer phrase ("서비스기획팀" in the name and "서비스기획 담당자" in the description both fail); the description refers to people by role. The needed name is not the description's own words repeated: choose a different noun for the same subject. (7th review: needed files were named "가을 보고서" and "구월 청구 수치표" while every filler lacked those words, so the question's "9월" picked the needed files by name alone.) A period word (month, season, quarter) or a topic word that a needed name shares with the task's questions or description also appears in the names of at least half of the fillers, with a different subject in the content (a filler may be named "가을 …" or "9월 …" and still have nothing to do with the answer).
              Document-type words never separate needed from filler (g26): for every needed document's type word (결재, 메일, 보고, 작업일지, 회신 …) at least one filler uses the same type word for another matter of this scenario.
            - Filler topics (g34: "총무팀 사무실 이전" in 3 tasks, "강사 일정" in 2): choose each filler's subject from this task's own scenario, its departments, systems, periods and neighbouring work (what else do the people in this scenario handle?), never from a stock list of generic office topics (office moves, seat layouts, instructor schedules, supply purchases, education operations) and never copied from an example in this prompt. Each filler has its own distinct subject; no two fillers of one task share a subject. If the same subject would also fit any unrelated scenario, pick a more specific one tied to this task's domain.
            - At least 1/3 of fillers have confusing=true: same domain in both name AND content (an old version doing the same calculation, another feature applying a similar rule, a previous policy on the same subject) so they look worth attaching, but they hold no answer, flaw evidence or judgment basis. Sharing only a name prefix with unrelated content does not count (g5 07). Write the summary so the content overlap is clear. Other fillers have confusing=false and are ordinary co-located work files.
            """;

    /** E6·M6 설계도 규칙(기준 문서 6장). 개수·경로 조건은 Dev/BizBlueprintService.materialProblems 와 같다 */
    static String e6Blueprint(boolean biz, int minutes) {
        var limits = AiLimitsDto.forMinutes(minutes);
        int[] r = BlueprintService.materialRange(biz, minutes);
        int cap = (int) (limits.contextChars() * MaterialGateService.NEEDED_MAX_RATIO);
        int min = (int) Math.ceil(limits.contextChars() * MaterialGateService.NEEDED_MIN_RATIO);
        int target = (int) (limits.contextChars() * MaterialGateService.NEEDED_TARGET_RATIO);
        int allMin = (int) (limits.contextChars() * MaterialGateService.TOTAL_MIN_RATIO);
        String needed = r[0] == r[1] ? String.valueOf(r[0]) : r[0] + "–" + r[1];
        int totalLo = biz ? r[2] : r[2] - 2;
        return (E6_HEAD + (biz ? E6_BIZ : E6_DEV) + E6_TAIL).replace("{{attach}}", String.valueOf(limits.maxAttach())).replace("{{ctx}}", String.valueOf(limits.contextChars()))
                .replace("{{needed}}", needed).replace("{{cap}}", String.valueOf(cap)).replace("{{min}}", String.valueOf(min))
                .replace("{{target}}", String.valueOf(target)).replace("{{allChars}}", String.valueOf(allMin))
                .replace("{{totalLo}}", String.valueOf(totalLo)).replace("{{totalHi}}", String.valueOf(r[3]));
    }

    /** 공용 체크리스트 1~6(BlueprintService.commonProblems 와 1:1) */
    private static final String CHECK_COMMON = """
            Checklist — code rejects the blueprint if any item fails. Check each before you answer:
            1. title and scenario are set; code matches [a-z0-9]+(-[a-z0-9]+)*.
            2. facts ≥ 3. Each fact is ONE sentence: no line break, no " / ", and no ". " followed by more text. The same applies to judgments.basis, options.fact, flaws.evidence and cases.basis (they are added to facts). Two records = two facts.
            3. flaws ≥ 1; each has what, where, caughtBy, and caughtBy is a case name.
            4. judgments ≥ 1; each has question, basis and ≥ 2 options with text and fact.
            5. trapKeywords: 2–5 items.
            6. cases ≥ number of flaws; each has name, situation, expected, basis.
            """;
    /** DEV 체크리스트(DevBlueprintService.problems·materialProblems 와 1:1) */
    private static final String CHECK_DEV = """
            7. api is not empty; every item is "기존: …" or "추가: …" with no "{", "}" or ";".
            8. examples ≥ 2, each with input, method, args (one [name, value] pair per parameter, [] if none) and expected. No example (기존 or 추가 method) has an expected value that the flaw changes. No case basis is a 기존 method example. Shown args values and exampleSetups text use the same names and numbers as input. (Also checked as warnings: method is an api method; for 추가 methods ≤ 2 examples each, display values ≤ 30 characters, lists ≤ 3 items, no time-zone offset.)
            9. Every 추가 method is called as "name(" in some case situation; exactly one case (not more) repeats one of its examples with the same quoted values and numbers. A case whose basis quotes an example uses that example's calls, quoted values and numbers in its situation.
            10. Cases in caughtBy/separatedBy do not call 추가 methods. Every flaw with wrongAnswer has separatedBy = a different case name.
            11. No case basis equals or contains a judgment option fact; no example contains one.
            12. The flawed class named in flaws.where (only the called class, plus NOTES.md, never an api class) appears in no api item, no example and no description fact; every flaw case calls a method that appears in some example; scenario and description facts never ask to compare or review existing behaviour.
            """;
    private static final String CHECK_DEV_E6 = """
            13. neededFiles count is exact; paths are src/…java, test/…java or NOTES.md; NOTES.md listed ⇒ a fact with place "notes" exists.
            14. fillers: ≥ 1, each with summary, path src/…java without "..", not in neededFiles; file total within the range above; ≥ 1/3 confusing.
            """;
    /** BIZ 체크리스트(BizBlueprintService.problems·materialProblems 와 1:1) */
    private static final String CHECK_BIZ = """
            7. docs ≥ 2 with paths 자료/name.pdf; tables ≥ 1 with paths 자료/name.csv; allowed name characters only; all paths distinct.
            8. Every table has columns and rows, every row with as many cells as columns.
            9. conclusion.correct and conclusion.wrong are set and different; every flaw has evidence; questionPlan ≥ 3.
            10. Every case has ask. choices is [] or exactly 4 items with one equal to expected, and all 4 have the same shape (same number of items, same unit or format, similar length): the correct choice never differs from the other three in item count, unit or length. No two questions ask for the same answer in different words (a "which one" question and a "how many" question about the same set).
            11. figures: numeric values, unique labels, partOf/sumOf labels exist, part ≤ whole, sums exact.
            12. Every value number in facts is a table cell or figures value (only dates, pages and ordinals exempt).
            13. No case's expected value appears in another case's choices or ask.
            14. Every flaw has defaultAnswer (the answer to its question under the AI's default reading); it differs from that question's expected value and, for multiple choice, is one of the choices. One evidence sentence has at most 2 value numbers. At most 2 facts repeat a CSV cell. Background facts stay within the limit above. B5 only when assigned. Not every question hinges on the trap; each question the trap does not change has a basis with a non-CSV value number (a document threshold, cap, price or past total). The facts that establish the trap (flaws.evidence and the bases of the questions the trap changes) sit in at least 2 documents; at most 2 questions (short answer and multiple choice together) are changed by the same trap; no short answer is the sum or difference of other short answers; a short-answer ask has no rounding or digit instruction.
            """;
    private static final String CHECK_BIZ_E6 = """
            15. neededFiles count is exact and each path is a docs or tables path.
            16. fillers: ≥ 1, each with summary, path 자료/name.pdf or 자료/name.csv, not a docs/tables path; file total within the range above; ≥ 1/3 confusing.
            17. All tables together stay within the CSV budget under [Task parameters] (headers, commas and line breaks count).
            """;
    /** BIZ 체크리스트(BizExposureService 와 1:1) */
    private static final String CHECK_BIZ_EXPOSURE = """
            18. No fact, flaw evidence or case basis states a procedure or aggregation axis ("차감 후", "조정을 마친", "집계 축은", "기준으로 집계"), and none gives a confirmed result value of the same period and target that a question asks. Every fact is worded as a record or observation of what a document says ("…에 적혀 있다", "…로 처리됐다"; rotate the frames, at most 2 facts per ending pattern), never as a plain statement of meaning or a rule ("X 항목은 Y입니다", "…를 뺀 값이다") and never says which item is excluded, short or wrong. A public example row (Q… | … → value) uses an input where the flawed and the corrected reading give the same value.
            19. Every B7, B8 or B11 flaw has altRule, pastResult and altPastResult; the past-record value differs between the two readings and appears in a fact, table or figures.
            20. No question or ask lists some items of a CSV column by name while the left-out item is another question's answer (exclusion, 보류, 부적격 …). Trap sentences do not repeat one noun-ending frame (warning).
            """;

    /** 직군별 체크리스트(설계도 형식 검사를 그대로 옮긴 것) */
    static String blueprintChecklist(boolean biz, boolean e6) {
        return CHECK_COMMON + (biz ? CHECK_BIZ + (e6 ? CHECK_BIZ_E6 : "") + CHECK_BIZ_EXPOSURE : CHECK_DEV + (e6 ? CHECK_DEV_E6 : ""));
    }

    /** 1단계 DEV 설계도 프롬프트: DEV 규칙(공개 API·예·추가 메서드 틀·코드 파일·NOTES)만 */
    static String devBlueprint(int minutes, String depth, boolean e6) {
        String body = BP_INTRO.replace("{{track}}", "development (DEV, Java)").replace("{{ascii}}", ". Only these stay ASCII: code, api signatures, case names (Java test method names), Java file paths")
                .replace("{{verbatimExtra}}", "") + "\n" + BP_FACTS + "\n" + BP_DEV + "\n" + KOREAN_STYLE
                + "\n[Flaw types]\n" + resource("taskgen/flaw-types-dev.md")
                + "\nGood example (shortened; counts fit a 20-minute task):\n" + DEV_EXAMPLE + "\n\n" + blueprintChecklist(false, e6);
        return body + TaskGenRequest.COMPETENCY_PROMPT + taskParameters(minutes, depth) + (e6 ? "\n" + e6Blueprint(false, minutes) : "");
    }

    /** 1단계 BIZ 설계도 프롬프트: BIZ 규칙(숫자표·CSV·문서·문항)만 */
    static String bizBlueprint(int minutes, String depth, boolean e6) {
        String body = BP_INTRO.replace("{{track}}", "non-development (BIZ: documents, CSVs and a plan)").replace("{{ascii}}", ", except code (lowercase ASCII)")
                .replace("{{verbatimExtra}}", "") + "\n" + BP_FACTS + "\n" + BP_BIZ + "\n" + KOREAN_STYLE
                + "\n[Flaw types]\n" + resource("taskgen/flaw-types-biz.md")
                + "\nGood example (shortened; counts fit a 40-minute task):\n" + BIZ_EXAMPLE + "\n\n" + blueprintChecklist(true, e6);
        return body + TaskGenRequest.COMPETENCY_PROMPT + taskParameters(minutes, depth) + csvBudget(minutes) + (e6 ? "\n" + e6Blueprint(true, minutes) : "");
    }

    /** BIZ 설계도의 CSV 크기 예산(M6): 모든 CSV 글자 수 합이 맥락 한도의 CSV_SHARE_MAX 를 넘으면 실패하므로 구체적인 수를 알려 준다 */
    static String csvBudget(int minutes) {
        int max = (int) (AiLimitsDto.forMinutes(minutes).contextChars() * BizCheckService.CSV_SHARE_MAX);
        int rows = Math.min(16, max / 40);
        return "CSV budget: all tables together, headers, commas and line breaks included, are at most " + max + " characters (counted over the generated CSV text; over it the blueprint is rejected, M6). "
                + "A row of one short name and 3-4 numbers is about 35-40 characters, so plan at most " + rows + " data rows in total across all CSVs and short column names. "
                + "Count the characters of every table before you answer and drop rows or columns when over.\n";
    }

    /** 작업마다 다른 값(시간, 규모)은 프롬프트 맨 끝에 모은다. 앞부분이 모든 작업에서 같아야 프롬프트 캐시가 맞는다 */
    private static String taskParameters(int minutes, String depth) {
        return "\n\n[Task parameters]\nTime limit: " + minutes + " minutes\nTask size: " + depth + "\n";
    }

    /** 직군에 맞는 설계도 프롬프트 */
    static String blueprint(boolean biz, int minutes, String depth, boolean e6) {
        return biz ? bizBlueprint(minutes, depth, e6) : devBlueprint(minutes, depth, e6);
    }

    /** 2단계(DEV) 작성 프롬프트: 결함을 모르는 단계 */
    static final String WRITING_DEV = """
            You write the task text a candidate reads. You receive a facts list and write description, requirements, notes and taskFollowUp, all in Korean. Input → output examples are added by code after you write; never write any.
            Rules:
            - Insert every fact sentence verbatim, values and wording unchanged. place=description facts go into description, place=notes facts into notes. You may add connecting words between sentences.
            - Outside the facts write only background: situation, people, workflow. No new rules, conditions, definitions, handling or purpose statements (e.g. "구분자는 문자 그대로 취급한다", "이 API는 ~에 쓰인다"). No new facts, numbers, causes or reasons; do not point at which fact matters.
            - Public API: "기존:" methods already exist; never ask to add or implement them. Ask to build only "추가:" methods. Never say where anything is wrong, and name no class outside the api.
            - Language-neutral text (the same task is also shipped in Python and C++): never write a Java or other language-specific type name in description, requirements or notes: no LocalDate, LocalDateTime, LocalTime, List, Map, Set, BigDecimal, Optional, String, int, long, record, interface. Say "날짜", "날짜와 시각", "목록", "이름과 값의 표", "금액", "문자열", "정수" in plain Korean. Class and method names from the api stay exactly as given.
            - Never write generator information: file counts, character counts, attachment or context limits, which files are needed.
            - description: situation and the job (add the feature) in 3–6 sentences of business prose, plus every place=description fact. Never name or point to specific files or classes to read (no "NOTES.md를 확인하세요", no "X.java의 Y 메서드"); finding them is part of the task. Ask only to build the "추가:" methods and decide the open points; never ask to review, check or compare existing methods or their results (no "기존 X.f의 결과를 기록과 대조하세요", no "기존 코드를 검토하세요"). Not even as background or a work-order item: no "기존 지급액 계산의 정산 기록 대조", "기존 조회 결과 점검", "지급 내역을 대조하는 작업" (g9: these sentences point at the flaw and are rejected by code). The description says only the situation and the features to add. For each thing the candidate must decide, write one request sentence; no options, no hint which is right.
            - Vary the sentence frames (g33: all three tasks used "…시안/요청서에는 … 등록되어 있다" for the situation and ended with "…처리 방식을 정하고 선택한 이유를 설명하세요"; 2026-12-02: all four passed tasks still ended with "…정하고 선택한 이유를 설명하세요"). Never open the description with "~에는 … 등록되어 있다" and never write the words "정하고 선택한 이유를 설명하세요". Word each judgment request to fit this task's own decision with its own verb and noun, e.g. "나누어떨어지지 않는 금액을 누가 부담할지 결정하고 그 근거를 적어 주세요", "어느 요청을 먼저 받아들일지 고르고 판단 근거를 밝혀 주세요", "역순 기간을 받으면 어떻게 응답할지 정해 답변에 이유를 남겨 주세요"; two requests in one task use different wording.
            - One ending style in the description (2026-12-02: 3 of 4 tasks opened with "…를 맡고 있습니다." and then switched to "…요청했다."): every sentence you write around the facts ends like the description facts do (plain "~다/~했다"), never "~습니다/~입니다". Only the closing requests to the candidate end in "~하세요/~주세요".
            - requirements: only the features to build (2026-11-27: candidates could not tell what the numbers in the examples mean). Use exactly these line shapes so the screen can lay them out:
              (1) for each "추가:" api method, one line "만들 기능: `<the signature exactly as in the api list, without 추가:>` — <one Korean sentence saying what it returns, e.g. '결제할 금액을 반환합니다'; say 반환합니다 for a return value, never 돌려준다·돌려줘요>";
              (2) right below it, one line per parameter "- <parameter name as in the signature>: <what the value is, a short Korean noun phrase, e.g. '이번 달 이용 금액'>".
              The return sentence and parameter phrases say only WHAT a value is, never HOW it is computed or handled: no conditions, boundaries, order of applying, rounding, units conversion, exceptions or edge cases (those would be rule sentences and give away the task). Never describe 기존 methods here. No other lines. Code adds the example table rows below each feature, so write no examples, no "→" lines and no method calls with values anywhere (requirements or description), and no sentence twice.
            - notes: place=notes facts as an operations note (the given records, in date order, with plain connecting words). Empty string if there are none. Never add a record of a wrong output or a failing input. The request names the record form chosen by code: write the title and layout of that form (issue thread: "#번호 제목" then comment lines "이름: …"; customer inquiry log: 문의/응대 pairs; meeting minutes: title with date and attendees, remarks, 결정; handover memo: first-person notes by topic; settlement record: dated lines; change history/incident timeline: time-ordered entries). Not always a title "운영 기록". Keep it compact: one title line, then each record on its own line with at most a short connecting clause; no background paragraphs, summaries or extra records (a long note pushes the needed files over the size limit).
            - taskFollowUp: one follow-up question built from "the thing to decide" and a generic frame (why you chose it, what if conditions change, would you ship it as is), phrased for this task. No fact values, records, file fields or columns, and no hint where to look.
            """ + KOREAN_STYLE;

    /** E6·M6 DEV 묶음 규칙에서 출력 비교형에 없는 공개 테스트 말을 바꾼다 */
    static final String E6_TEST_FROM = "starter code src/…/X.java, public test test/…/XTest.java, NOTES.md. Public tests do not count toward the character range above (the candidate runs them without attaching); plan the size with src files and NOTES.md.";
    static final String E6_TEST_TO = "starter code src/…/X.java and the EVIDENCE artifact files (issues/…, logs/…, data/…, docs/…, CHANGELOG.md). Never test/ or cases/ files: Main and the case files are generated by code and never listed.";
    static final String E6_COUNT_FROM = "(public tests and NOTES.md count when listed)";
    static final String E6_COUNT_TO = "(artifact files count when listed)";

    /** 1단계 출력 비교형 DEV 설계도 프롬프트: 공용 앞부분 + 출력 비교형 DEV 칸 + 체크리스트. 사례 개수는 작업마다 달라 끝에 둔다 */
    static String devOutputBlueprint(int minutes, String depth, boolean e6) {
        String body = BP_INTRO.replace("{{track}}", "development (DEV, Java, output comparison)")
                .replace("{{ascii}}", ". Only these stay ASCII: code, api signatures, commandList names and kinds, case names, Java file paths")
                .replace("{{verbatimExtra}}", "") + "\n" + BP_FACTS + "\n" + OutputPromptService.BP_DEV_OUTPUT + "\n" + KOREAN_STYLE
                + "\n[Flaw types]\n" + resource("taskgen/flaw-types-dev.md")
                + "\nGood example (shortened, 20 minutes):\n" + OutputPromptService.DEV_OUTPUT_EXAMPLE + "\n\n" + CHECK_COMMON + OutputPromptService.CHECK_DEV_OUTPUT
                + (e6 ? OutputPromptService.CHECK_DEV_OUTPUT_E6 : "");
        String e6Part = "";
        if (e6) {
            String rules = e6Blueprint(false, minutes);
            if (!rules.contains(E6_TEST_FROM) || !rules.contains(E6_COUNT_FROM)) throw new IllegalStateException("E6 DEV 묶음 규칙 문장이 바뀌었습니다. 출력 비교형 바꾸기 문장을 맞추세요");
            e6Part = "\n" + rules.replace(E6_TEST_FROM, E6_TEST_TO).replace(E6_COUNT_FROM, E6_COUNT_TO);
        }
        return body + TaskGenRequest.COMPETENCY_PROMPT + taskParameters(minutes, depth) + OutputPromptService.casesSection(minutes) + e6Part;
    }

    /** 출력 비교형 과제 규모: 단계별 생성의 영어 규모 문장에서 숨은 테스트 개수 말을 뺀다(사례 개수는 [Cases]) */
    static String outputDepth(int minutes, boolean e6) {
        String d = stageDepth(false, minutes, true).replaceAll(", about \\d+–\\d+ cases \\(hidden tests\\)", "");
        return e6 ? d : d.replace(" File counts and sizes follow the E6·M6 section.", "");
    }

    /** 2'단계 출력 비교형 시작 코드 프롬프트. E6·M6 켜짐이면 필요한 묶음의 src 경로와 글자 수 범위를 더한다 */
    static String outputCode(String depth, boolean e6, int minutes, int notesChars) {
        String params = "\n[Task parameters]\nSize: " + depth + "\n";
        if (!e6) return OutputPromptService.CODE + params;
        int[] r = srcRange(minutes, notesChars);
        return OutputPromptService.CODE + OUTPUT_CODE_E6 + params + "src characters: " + r[0] + "–" + r[1] + "\n";
    }

    /** 출력 비교형 시작 코드의 E6·M6 규칙(값은 끝 [Task parameters] 의 src characters) */
    private static final String OUTPUT_CODE_E6 = "- E6·M6: create exactly the src/ paths in the blueprint's neededFiles. "
            + "Do not create the artifact files (issues/, logs/, data/, docs/, CHANGELOG.md; another stage writes them) or any other file; the fillers paths are written by another stage. "
            + "The src files together have the number of characters given as src characters under [Task parameters], counting every character of the files; stay inside this range (over the upper end the task is rejected). "
            + "Reach the size with domain content (more fields of the record, a summary or display method, input parsing the api needs), never with layers of guards around the same value. "
            + "Every needed src class is at least 800 characters: a class that would be shorter (for example a small policy class) gets the normal-path lookup and input validation of its domain, so that no needed class is the smallest file of src (5th review: a 276-character needed class could not be made larger than the fillers). "
            + "Validate an input once where it enters. This overrides any file-count statement.\n";

    /** 2단계(BIZ) 작성 ① 요청 글: 설명·요구사항·후속 질문만(문서는 문서별 호출이 쓴다) */
    static final String WRITING_BIZ_BRIEF = """
            You write the task request a candidate reads, in Korean. You receive the situation, the decisions the candidate must make, the material names and the facts whose place is description. Write description, requirements and taskFollowUp; leave documents as [].
            Rules:
            - Insert every given fact sentence verbatim into description, values and wording unchanged.
            - Outside the facts write only background: situation, people, workflow. No new rules, definitions, calculation methods, facts, numbers, causes or reasons; do not point at which fact matters or which option is right.
            - Never write generator information: file counts, character counts, attachment or context limits, which materials are needed.
            - description: situation, the candidate's role and the job (the deliverable named under [Deliverable] at the end of the input and the file it is written in, the decisions to make with reasons, answers to the questions) in 3–5 sentences. Never say which material holds what or which files to read, and never name a material by its title, a near paraphrase, or the team/department named in a material's title (g33: 고객경험팀 검토 메일 → 설명의 "고객경험팀" made the needed mail obvious; refer to people by role instead) (g8 07: "시설별 전력 사용량 자료와 계량기 안내서를 대조하고"); finding them is part of the task. For things to decide write only "~를 정하고 근거를 설명하세요"; no options or conclusions. No real company names.
            - requirements: 2–4 short items the deliverable must contain, taken from the items under [Deliverable] (for a plan: conclusion with 3+ reasons that cite figures from the materials with the material name, the choice and its reason, risks and responses). The CSV tables and the documents do contain numbers, so the deliverable items may ask to cite them with the material name; never write an answer number or a value a question asks for.
            - taskFollowUp: one follow-up question built from "the thing to decide" and a generic frame (why you chose it, what if conditions change, would you ship it as is), phrased for this task. No fact values or material fields/columns, and no hint where to look.
            """ + KOREAN_STYLE;

    /** 2단계(BIZ) 작성 ② 문서 하나: 그 문서 자리의 사실만 받아 그 문서의 쪽들만 쓴다(문서마다 동시에). 분량은 입력의 [이 문서의 분량] 줄(BizLengthService)이 정한다 */
    static final String WRITING_BIZ_DOC = writingBizDoc();

    private static String writingBizDoc() {
        String size = "The input's [이 문서의 분량] line gives this document's body length (code computed it so the needed files fit the attachment limit and the kind cap); stay inside that range. Too short fails the size check, over the kind cap fails too.";
        return """
                You write ONE business document a candidate reads, in Korean. You receive the situation, this document's path and role, the names of the other materials, the CSV tables and the facts placed in this document. Write documents with exactly one entry for this path; leave description and requirements as [] and taskFollowUp as "".
                Rules:
                - Insert every given fact sentence verbatim, values and wording unchanged. Each fact appears exactly once. Never leave a fact as a lone line; mix it into a paragraph with other content.
                  Count the facts in the input and check each one is in your text before you answer (2026-12-02: a short mail dropped and reworded two long judgment facts, so the judgment point had no basis in the materials). A long fact stays whole: never shorten, split, reword or change its ending, even in a 메일 or 공문 with few lines; put two facts into one paragraph instead of dropping one. A fact sentence never goes inside a table cell.
                - Outside the facts write only background: situation, people, workflow. No new rules, conditions, definitions or calculation methods. No new facts, causes or reasons, and no numeric values other than the given fact sentences (dates are fine; no amounts, counts or rates). To reach the length, add record content instead of narration: dated log lines (date, who, which item or system, what was done to it), lists of the named items, systems, columns and periods the situation and the CSV header/item names mention, agenda or checklist items, and who handled which step. Each such line names an item, a system, a column or a date. Also never copy CSV rows or list per-row CSV values (g26: documents re-listed the table, so one PDF alone held every number and the CSV was not needed); do not point at which fact matters or which option is right. Do not invent the content of the other materials.
                - No "~해야 한다", no remark that two things differ, no explanation of causes.
                - No requests addressed to the reader ("~해 주세요", "~해 달라", "회신 바랍니다") unless the input has a [받은 메일 요청] line (then that one mail ends with the one request paragraph the line describes, naming the items only), no sentences that only close gaps ("그 밖의 조건은 없다", "~는 기록되어 있지 않다"), and never name other materials or files ("함께 참조하는 자료는 …").
                - Never write generator information: file counts, character counts, page or size targets, attachment or context limits.
                - Never write writing instructions as body text (5th review: "이번 보고에는 지점별 실적을 다시 나열하기보다 …", "이번 전달 내용은 시설별 수치를 다시 적는 방식 대신 …" leaked from this prompt into documents). Banned patterns: "다시 나열하기보다", "다시 적는 방식 대신", "~하기보다", "~방식 대신", "~을 중심으로 기재함". State what happened or what the record shows, never how the document is written or what it leaves out.
                - Voice: the input's kind guide has a "말투" line (회의록 telegraphic "~함", 공문 formal "~합니다", 메일 polite "~드립니다", 정산·대조서 table-like noun phrases, 보고서 short statements). Write every sentence outside the given facts in that voice and never fall back to "~했다/~기록되어 있다" narration. Given fact sentences stay verbatim even when their ending differs.
                - Structure (the input gives the document kind and its outline; follow it): the first page starts with the head-information lines ("문서 종류: …", "작성일: …", "작성 부서: …", plus the other keys the outline lists; a mail has 보낸 사람, 받는 사람, 참조, 보낸 날짜, 제목 instead), one "키: 값" per line, then a blank line. Code fills 회사명 and 문서번호, so do not invent them. The head dates (작성일, 일시, 보낸 날짜) are replaced by code: write each such line as a full year-form date ("2026-04-12", never "4월" or "6월 26일") and nothing else; the author and sender are the person named in the input ("작성자는 …로 쓴다"), a name with an optional title, never a role such as "지급 담당자" and never the same person in every document. 보안 등급 is exactly one of 대외비, 사내한정, 일반. Use the outline's "## 1. 소제목" headings in order. Do not write a document title (the layout prints it).
                  Allowed markup only: "## " headings, "- " list items, pipe tables ("| 열 | 열 |" header row, then "|---|---|", then rows), **bold**. No other markdown, emoji or special symbols. Plain paragraphs are fine under a heading.
                  Under each heading write only that section's real content (who did what, which item, which date). The first section (개요, 요약, 정산 개요 or 내용) is at most 2–3 sentences and never restates the situation again in other words; no two sections say the same thing. No filler paragraph just to fill a heading: if a section has little to say, keep it to a list of 2–3 short items.
                  Paragraphs: no paragraph over 300 characters; split long text into short paragraphs, and in a 공문 write "1. " "2. " paragraphs with "가. " "나. " sub-items on their own lines (no ## headings in a 공문; the code adds "끝."). Dated action lists (date, who, what) of three or more rows are a table (| 날짜 | 담당 | 내용 |), never a run of bullets or sentences that start the same way ("2026-09-28 김OO 대리는 …"). In a 회의록 each 논의 내용 bullet starts with the speaker in **bold** once (**경영지원부 박도현**: …), never "부서 이름은 날짜 …". Tables: at most 8 rows, for names, roles, dates, item names and statuses (후속 조치: 담당·기한, 참석자, 안건, 처리 상태). A settlement or report record ("정산 내역", "현황") is a table with chosen columns (번호, 항목, 처리일, 담당, 상태), never a bullet list. Amounts and counts in a table only when the same value is in a given fact sentence; a table never replaces or copies the CSV. An amount that does appear in a table (only when the same value is in a given fact sentence) carries thousands commas ("104,000원"); your own sentences hold no amounts, counts or rates, and a given fact sentence stays exactly as given, even without commas.
                  Keep every given fact sentence verbatim as running text or inside one list item (not inside a table cell). Structure never changes, drops or rewrites a fact.
                - Length by kind (the check rejects a longer document and the document is rewritten): 공문 ≤ 4000 characters of body with ≤ 12 numbered/가나 lines (about 8 numbered paragraphs, 1–2 pages); 메일 ≤ 3500 characters, ≤ 10 lines; 정산·대조서 ≤ 5500; 보고서 ≤ 6000 with ≤ 14 list lines (about 3 pages); 회의록 ≤ 6000 with ≤ 16 list lines; 정산·대조서 ≤ 12 list lines. A table has at most 8 rows, and all table lines of the document together (header rows included) at most 20. Cut repeated or filler lines instead of listing everything. These caps also apply when the size target above is larger: stop at the cap.
                - 회의록 speech: one bullet is 2–3 sentences and at most 200 characters; when the same speaker covers another topic, start a new bullet with the speaker in **bold** again. Never write one bullet of ten lines.
                - Sentence openings: never start sentences with a person ("윤하늘 주임이 …을 확인함", "박도현 대리가 …"); use the fact, figure or item as the subject ("집행률 96%, 목표 대비 4%p 미달", "6월 정산액 104,000원 확정"), and put the person in a table column or after the fact. The check counts the first word: at most 3 sentences in a document may start with the same word, including this document's own topic noun ("야간 …", "차량 …", "심사회 …", "예약 …") and a person's name; vary the subject (the item, the figure, the date, the system) or move such items into a table. In a table, the 기한 (deadline) column differs by row, never one date repeated.
                  Openers already taken (2026-12-02: 5 of 5 tasks failed here; "콘텐츠파트 …" opened 4–5 sentences of one minute, "기업 …" 8 of one report): the input's [사실 문장 시작어] line lists the words the given facts already open with. Never open your own sentences with those words; give each of your sentences a different first word. Rotate the subject: the item ("보호구 교체분은 …"), the item group ("접수 건 가운데 …"), the period ("분기 말 기준으로 …"), the system or form ("장비대장에는 …"), the next step ("후속 조치로 …"). 나쁜 예: "콘텐츠파트는 9월 과정을 …" "콘텐츠파트 담당자는 …" "콘텐츠파트 회의에서 …" "콘텐츠파트 일정은 …" (four sentences, one opener). 좋은 예: "9월 과정은 …" "담당자 배정은 …" "회의에서 …" "일정 조정안으로 …". A date at the start does not count as a new opener: "2026-09-03에 …" "2026-09-10에 …" still opens with the next word.
                - Opening words in every kind (2026-12-02: the same department or topic noun opened 4–7 sentences of minutes and reports in all 3 tasks). Before you answer, list the first word of each of your sentences; no word appears more than twice. Never open sentences with the same department or team name ("기획팀 …", "운송팀 …", "고객지원팀 …") or with the same topic noun ("배송 완료 …"). 회의록: write the 논의 내용 as bullets whose bold speaker label comes first and rotate the speakers (the label is not counted), and write the sentence after the label with the item, figure or date as its subject: "- **기획팀 오세영**: 11월 증편 3개 노선은 …함." Put every decision and follow-up in a table (| 안건 | 결정 | 담당 | 기한 |) instead of sentences. 보고서: put per-item status in a table with the item in the first column; sentences start with the item, the figure or the period, never the team. 나쁜 예: "배송 완료 후 …" "배송 완료 건은 …" "배송 완료율은 …" "배송 완료 시각은 …". 좋은 예: "12일 기준 완료율 …", "미배송 7건 중 …", "시각 기록은 …", "완료 처리 후 …".
                - Pages: each page is a section; the layout joins pages continuously (no page break between them), and the code renumbers pages to the real PDF pages. Each ≤ 900 characters of body (the first page ≤ 700, because the head information takes room) and ≤ 30 lines. Background lines carry no numeric values (dates and names only).
                - Write it as a real company record (meeting notes, settlement record, execution confirmation, report). Never mention the task, candidate, AI assistant, plan template, or what a page covers (e.g. "이 페이지는 ~를 정리한다", "~결론을 덧붙이지 않는다"). Write what people did and the items they saw, like a record.
                  Every sentence carries a fact, a date, a named item, a judgment or a request. Do not write sentences that only narrate actions (서류를 펼쳤다, 정돈했다, 묶어 두었다, 메모에 옮겼다) or only state a status (검토 중이다, 의견을 요청한다, 기록되어 있지 않다); three or more of these force a rewrite.
                  Never pad a few facts into pages with sentences about items instead of events: "X팀은 Y를 안건으로 다뤘다", "Y가 범위에 포함됐다", "문서는 A, B, C 항목으로 구성됐다", "A와 B를 다루는 문서이다" (g33: such sentences filled most of a page built on 3 facts, and the real facts stood out as the only substance). Put every fact inside a concrete event: a date, a person or role by name, an item name, and what was done ("3월 12일 김OO 대리가 지점별 취소 건을 분리해 정산표에 올렸다."). A list of item names is allowed only as short list items with their dates and owners, never as running sentences about what was covered.
                  Numbers: the code appends a "처리 기록" table of neutral counts to the end of every document, so you never add counts or amounts yourself and never write a "처리 기록" heading. Reach the length with dated entries and table rows (a date, who, which item or system, what was done), never with sentences that only say who liaised, discussed or was in charge ("연결함", "협의함", "담당함"). The head dates are replaced by code, so spend no thought on them.
                  Dates in the body match the document's own date (2026-12-03: a report dated 2026-07-03 described events of November and December; a minute dated 2026-09-23 decided a "2026-09-30 심의"). Events the document narrates as done happened on or before its 작성일/일시/보낸 날짜 (the code raises the head date to the latest narrated date); a later date appears only as a deadline or plan in a table row or a future-tense line. Never narrate in the past tense what happens after the document's date.
                  Fill a needed document's length with event records, never with confirm/check lines (18th review: all 6 needed-document sets were 25%+ "…확인함", "…대조했습니다" lines, the 대조 tables had no amounts, and the documents came out too short). Each record line carries a date, a person from the given roster, an item and what was done to it ("2026-10-02 박도현 대리가 취소 접수분을 정정 대장에 옮겼다"); a confirm-only sentence is never allowed. Use record-style dated lines or table rows (date, person, item, action) in every section until the size target is reached.
                  Needed documents carry real events in every paragraph, not business sentences with no event. 나쁜 예 (2026-12-03: a needed report, mail and minutes were filled with these while the fillers had dated events): "…업무를 …에 배치함.", "…업무를 …에 연결함.", "…항목명을 사용했습니다.", "…순서로 진행했습니다.". Replace each with a dated line (date, who, which item or system, what was done to it, the result). Also never write a plan sentence such as "…할 예정임", "…에게 전달함" or a long "후속 조치" cell with no date or count: a follow-up line states the date and the item ("10월 20일까지 시제품 재검수") or is left out. In a 회의록 the 논의 내용 bullets name the item and the event without a date (the date rule above does not apply to them); dates go only in the 후속 조치 table. The given fact sentences keep their own wording, and every other sentence uses the document kind's voice: in a 메일 never one "~음/~함" line among "~습니다" lines; in a 회의록 the telegraphic "~함" voice is fine. A mail never repeats one numbered-paragraph frame ("…를 사용했습니다." "…로 진행했습니다.") for its paragraphs.
                  Real-record texture (g33: the confusing filler files were dated mails with sender and subject, while this needed document read as an abstract summary, so the needed document looked fake next to them): write at the same level of realism as an ordinary work file. Use dated entries, who wrote or sent it (a name or role), a subject or purpose line, ids or item names, and what happened in order. Do not make this document more abstract, shorter-sentenced or more formal than a real mail, log or minute would be.
                  Do not vary one fact into a frame sentence ("X에는 Y로 등록되어 있다", "…기재되어 있다") more than twice in a document, and never add a denial after a record ("…는 아니었다", "…요청은 남아 있지 않다", "…기록은 없었다"): a denial states nothing the candidate can use and is read as padding (g34). When real content runs out, add more dated log lines, named items or table rows (who did what to which item on which day), never sentences that only say where something was noted ("업무 표기로 남겼다", "함께 적었다").
                  나쁜 예: "…를 업무 표기로 남겼다." "…에 함께 적었다." "…참고 금액은 아니었다." "…요청은 남아 있지 않다." "담당자는 자료를 검토 중이다." "팀은 의견을 요청한다." "이 항목은 기록되어 있지 않다." "고객경험팀은 환불 처리를 안건으로 다뤘다." "이번 기록은 접수, 확인, 처리 항목으로 구성됐다."
                  좋은 예: "4월 전환 400건, 집행 20일이었다.", "운영팀은 새봄과 여름의 전환율을 각각 1퍼센트 증가로 기록했다."(given fact), "6월 회의에서 배정 후보 두 곳을 다음 분기 안건으로 올렸다."(what happened)
                """ + KOREAN_STYLE + "\n[Task parameters]\n" + size + "\n";
    }

    /** NOTES.md 를 모를 때(테스트·옛 호출) 잡는 길이. 실제 생성은 작성 단계가 쓴 notes 길이를 넘긴다 */
    static final int ASSUMED_NOTES_CHARS = 1000;
    /** 필요한 묶음 상한과 src 합계 사이 여유(글자) */
    private static final int BUNDLE_MARGIN = 300;
    /** src 합계의 가장 작은 범위 끝(NOTES 가 커도 코드가 너무 작아지지 않게) */
    private static final int MIN_SRC_CHARS = 1500;
    /** 필요한 묶음 하한(40%)에 더하는 여유(맥락 한도의 비율). 모델이 목표보다 짧게 써서 하한 바로 아래(39.6%, 37.7%)로 떨어졌다 */
    private static final double LOWER_MARGIN_RATIO = 0.10;

    /**
     * src 파일 합계의 글자 수 범위. 필요한 묶음(src + NOTES.md)이 맥락 한도의 40~70% 안에 들도록, 작성 단계가 이미 쓴 NOTES.md 길이를 뺀다
     *
     */
    static int[] srcRange(int minutes, int notesChars) {
        int ctx = AiLimitsDto.forMinutes(minutes).contextChars();
        int cap = (int) (ctx * MaterialGateService.NEEDED_MAX_RATIO), lo = (int) Math.ceil(ctx * MaterialGateService.NEEDED_MIN_RATIO);
        int from = Math.max(MIN_SRC_CHARS, lo + (int) (ctx * LOWER_MARGIN_RATIO) - notesChars);
        int to = Math.max(from, cap - notesChars - BUNDLE_MARGIN);
        return new int[] {from, to};
    }

    /** 2'단계(DEV) 시작 코드 프롬프트(E6·M6 켜짐): 필요한 묶음의 src·test 경로로만 만들고 관련 적은 자료·NOTES.md 는 만들지 않는다 */
    static String code(String depth, boolean e6, int minutes, int notesChars) {
        if (!e6) return code(depth);
        int[] r = srcRange(minutes, notesChars);
        return code(depth) + "- E6·M6: create exactly the src/ and test/ paths in the blueprint's neededFiles (create the public test test/…java even if it is not listed). "
                + "Do not create NOTES.md (another stage writes it) or any other file; the fillers paths are written by another stage. "
                + "The src files together (public tests not counted) are " + r[0] + "–" + r[1] + " characters, counting every character of the files; stay inside this range (over the upper end the task is rejected). "
                + "Write realistic business code (fields, validation, formatting, helper methods) unrelated to the flaw so the files are not tiny. "
                + "Reach the size with domain content (more fields of the record, a summary or display method, input parsing the api needs), never with layers of guards around the same value: "
                + "do not pass every amount through nonNegative/limit/bounded helpers again in each record and class, no overflow saturation (Long.MAX_VALUE caps) the domain never needs, no splitting a simple percentage into hundreds and remainders "
                + "(2026-12-02: a checkout class clamped the same amount in five places, which reads as generated code, Q2). Validate an input once where it enters. This overrides any file-count statement.\n";
    }

    /** 2'단계(DEV) 시작 코드 프롬프트. depth 는 과제 규모 */
    static String code(String depth) {
        return """
                You write the starter code and public tests of a development task, implementing the blueprint's api.
                Rules:
                - Pure Java 21 + JUnit 5 only. No external libraries, files, network or Spring. Paths: src/<package>/X.java, test/<package>/XTest.java.
                - Every "추가:" method of the api must exist in the starter code as a stub: the blueprint signature exactly (name, parameter types, return type) with the body throw new UnsupportedOperationException("TODO"); and nothing else. Without it the hidden tests do not compile. Do not implement it. Public tests use only "기존:" methods. Implement every "기존:" method.
                - The starter code compiles and passes the public tests. The flaw at flaws.where is present as an ordinary implementation of the AI's usual default, inside the class named there; the api classes call that class. Keep that class out of the api classes' names. Public tests check the examples of "기존:" methods; the starter code already returns the right value for every 기존 example, and the flaw shows only on inputs outside the examples.
                - No comments (no Javadoc). No names that hint at the flaw or the fix. Write it like real business code.
                - No code that only looks defensive (g33: an AI tell): never a discarded return value such as a bare "Math.addExact(a, b);" statement, never a value that is computed up front and then unused, never a method that nothing calls (every method of a src file is called by another class or the tests, except the stub methods). Every statement either changes state, returns a value, or throws for a reason the domain gives.
                - String literals and identifiers in English or Korean only; never Chinese characters (漢字) or Japanese.
                - Do not write hidden tests, the solution or alternative solutions (the next stage does).
                - Size: {{depth}}
                """.replace("{{depth}}", depth);
    }

    /** 단계 4' 프롬프트: 결함을 모르는 싼 모델이 관련 적은 자료를 쓴다(E6·M6) */
    static String filler(boolean biz) {
        return biz ? """
                You write ordinary company work files. You receive the situation and a list of files to create (path and one-line content) and write each as a file that would really sit next to the others, in Korean.
                Rules:
                - files: one entry per listed path, path identical to the list. For .pdf, content follows the document kind and outline given in the input exactly like a needed document: the head-information lines first ("문서 종류: …", "작성일: …", "작성 부서: …" and the other keys; a mail has 보낸 사람, 받는 사람, 참조, 보낸 날짜, 제목), a blank line, then the outline's "## " headings, "- " lists and pipe tables ("| 열 | 열 |", "|---|---|", rows, at most 8 rows), **bold**. No document title line, no other markdown. Code fills 회사명 and 문서번호. Dates always with the year (2026-04-12), the author or sender a person's name with an optional title (never a role such as "지급 담당자"). A record of items or settlement lines is a table, not a list. Amounts and quantities carry thousands commas ("104,000원") in prose and tables. Page splitting is done by code. For .csv, content is a comma-separated table (first line header, no commas inside cells, plain numbers without commas).
                - Voice: the kind guide has a "말투" line; every sentence follows it (회의록 telegraphic "~함", 공문 formal "~합니다", 메일 polite "~드립니다", 정산·대조서 noun phrases and tables, 보고서 short statements). No "~했다/~기록되어 있다" narration throughout.
                - Write only ordinary work content matching the one-line content: minutes, execution records, staff notes, past tables. Numbers, dates and names may be invented but must agree with each other. You do not know this task's answer, conclusion, trap or judgment, so do not try to write them. No sentence that concludes or says what is right, no calculation method, no rule explanation.
                - Never invent or quote the content of other files (the names you are given). Never mention the task, candidate, AI or the purpose of the file. No markdown symbols or emoji. No real company names.
                - Reach the per-file character count in the input (short files are regenerated).
                - The same shape check as needed documents rejects a file (and every file is rewritten) when: a paragraph or list line is over 300 characters; 4 or more sentences start with the same first word (the file's topic noun such as "야간", "차량", "예약", or a person's name: vary the subject or put those items in a table); 4 or more sentences start with "이름 직급이/가"; a table has more than 8 rows, all table lines of the file together (header rows included) exceed 20, or every 기한 cell is the same date; a 공문 has "## " headings or fewer than two "1. " "2. " numbered paragraphs (sub-items "가. " "나. "); a 회의록 논의 line does not start with the speaker in **bold** or is over 200 characters / 3 sentences. Kind caps (characters / list lines): 공문 4000 / 12, 메일 3500 / 10, 정산·대조서 5500 / 12, 보고서 6000 / 14, 회의록 6000 / 16.
                - No padding: no sentence that only says something was noted or kept ("…를 함께 적었다", "…따로 적었습니다", "…정리해 두었습니다"), no added negation ("…는 아니었다", "…남아 있지 않다"). Add dated entries with item names and values instead.
                - Never start sentences with a person ("윤하늘 주임이 …", "접수자 …"): use the item, figure or date as the subject and put people in a table column. Dated action lists of three or more rows are a table (| 날짜 | 담당 | 내용 |).
                - Opening words (2026-12-02: all 3 tasks failed on the filler files with 4–7 sentences opening with "기획팀 …", "운송팀 …", "고객지원팀 …", "배송 완료 …"): no first word appears more than twice in a file. Never open sentences with the same team name or topic noun. Rotate the subject: the item, the figure, the period, the system or form, the next step ("12일 기준 완료율 …", "미배송 7건 중 …", "후속 조치로 …"). In 회의록 the bold speaker label ("- **기획팀 오세영**: …") is not counted, but the sentence after it must start with something else; decisions and follow-ups go in a table (| 안건 | 결정 | 담당 | 기한 |).
                - Event lines: the "no events, only items" check fails a file when 20% of its sentences are number-free routing lines ("…를 확인함", "…에게 전달함", "…를 정리함", "…를 접수함"). Every such sentence carries a date (month and day), an item id or count, and the result ("3월 12일 취소 3건을 분리해 정산표에 올림."). Prefer dated table rows to routing sentences.
                - Number density ceiling (2026-12-03: fillers with 60–85 digits per 1,000 characters pushed the needed documents below the ratio check): keep each file under about 40 digits per 1,000 characters (dates, times and document numbers are not counted). Mix dated sentences with names, items and places; do not write number-only tables or lines of figures. A table has at most 8 rows.
                - Dates in a file agree with its own date: events narrated as done are on or before the 작성일/일시/보낸 날짜, later dates appear only as deadlines or plans.
                - Length: the input gives each file a character count and a record-line count; write to that count (the code counts the final text, and the total of all files must reach the limit). Do not stop early: add dated table rows (at most 8 per table, 20 table lines per file) and dated record lines with item names, never sentences that restate earlier lines. A line of about 50 characters is one record.
                """ + KOREAN_STYLE : """
                You are a service developer. You receive the situation and a list of Java files to create (path and one-line content) and write each as code that would really sit in the same service.
                Rules:
                - files: one entry per listed path, path identical to the list, content = the whole file. The package declaration matches the folders under src/.
                - Names come from this task's own domain (the situation and the one-line content): class and field names a developer of this service would really choose. Never use fixed generic names such as Operator*, Printer*, OperatorDirectory, PrinterProfileReader unless the situation really is about operators or printers; a printer class in an order system is wrong (g33: the same names repeated across tasks and sat in unrelated domains).
                - Pure Java 21 with JDK classes only. Never call, extend or import classes from the other files (the names you are given). Each file compiles alone, and class names do not clash with other files. The public class name equals the file name.
                - No comments (no Javadoc). Ordinary business code matching the one-line content (fields, constructors, methods, validation, formatting). Implement only what the one-line content says; no extra handling of duplicates, boundaries, rounding or special input formats. No main method, no tests. You do not know this task's bug or solution, so do not try to write them.
                - String literals and identifiers in English or Korean only; never Chinese characters (漢字) or Japanese.
                - Size: when the input says "N자 이상", reach that count with enough fields and methods. When the input says "정확히 N자 안팎 ... 최대 M자", it is a deliberately small file: stay between N and M characters with at most 2 fields and 3 methods, and never write more than M (a longer file is rewritten).
                """;
    }

    /** 4단계(DEV) 정답 쪽 프롬프트 */
    static String answerDev(int minutes) {
        return """
                You write the answer side of a development task. You receive the blueprint plus the text and starter code the candidate already sees.
                Rules:
                - hiddenTests: JUnit 5 hidden tests (test/…java) implementing only the blueprint cases. Hidden tests call the api's "추가:" methods directly and assert on them. One @Test method per case (method name = case.name), asserting only case.expected. Do not assert behaviour outside the cases (empty input, null fallback values and other behaviour the materials do not support). Each test uses its case's situation input values exactly (same values, same calls, same order); never change, add or reorder inputs — the blueprint already chose inputs that differ from the examples. Each must fail on the starter code where the case targets the flaw and pass on a correct solution. A solution that hardcodes the cases must fail. Assert only results that hold whichever judgment option is chosen.
                - Tests of "추가:" methods use their case's inputs exactly. Where a case passes trap data (the prices, dates or records that trigger the flaw) keep that data; never swap it for defaults (0%, fee 0, empty list) so that the new method is graded on the flaw's path too.
                - Concurrency or time tests finish within 10 seconds with assertTimeoutPreemptively; a waiting helper that times out must not fail the test, and no test assumes a specific implementation structure.
                - solution: full content of each changed src file. Do not change test files. Changed lines vs the starter code (added + removed) ≥ the minimum under [Task parameters] at the end.
                - altSolutions: 1–2 correct solutions structured differently from the solution (note = one line, files = full changed src files; paths start with src/ only, never NOTES.md or other files). They pass all public and hidden tests. Never change the signature of any public class, constructor or method that tests or other classes call (names, parameter types, return type): hidden tests call the starter code's api, so a changed constructor or method signature breaks them and the other-language versions (g36). Change only the bodies and private members.
                - wrongFixes: 2–3 plausible fixes that miss the flaw (reason = one line, files). For every flaws.wrongAnswer make one wrong fix of that kind, and make sure the flaws.separatedBy case's test fails it (a wrong fix must not pass all hidden tests). One wrong fix is always the AI's default solution: the simplest idiomatic rewrite that ignores the business rule in NOTES.md/description (e.g. plain start.plusMonths(i), one Math.round on the total); the caughtBy test must fail it. They compile and pass the public tests but fail ≥ 1 hidden test. A different solution with the same behaviour as the solution is not a wrong fix.
                - answer: Korean markdown explaining the flaw and which judgment options are accepted. Do not introduce requirements or behaviour missing from the visible description·requirements (e.g. rejecting visits before activation); every behaviour you describe is in the visible text.
                """ + KOREAN_STYLE + "\n[Task parameters]\nMinimum changed lines: " + (minutes == 20 ? "2" : minutes == 40 ? "6" : "12") + "\n";
    }

    /** 3단계(BIZ) 문항 글 프롬프트: 결함을 모르는 단계 */
    static final String QUESTIONS_BIZ = """
            You write the question text a candidate reads, in Korean. You receive the situation, the visible text and the question list (value to find and choice candidates).
            Rules:
            - questions: one per id in the list, in order. content asks only for the value, in 1–2 sentences. No calculation method, order, cause, or which material to use how; never name a material by its title or a near paraphrase.
            - Short-answer wording states the unit only (e.g. "건", "원", "%"). Never add a rounding or digit instruction yourself ("반올림", "소수 첫째 자리까지", "버림", "정수로"); use such wording only when the given 구할 값 already contains it. Ask for "the value recorded in ~" when the 구할 값 says so. Never use "기록된", "기재된", "월보에 기재" or "적힌" for a value the candidate has to calculate or estimate (18th review: "9월 오솔 전단의 제작비 지원액으로 기록된 금액" was recorded nowhere in the materials); say "산정되는", "계산한" or "예상되는" instead.
            - Multiple-choice choices: copy the given candidates exactly, character for character (the code replaces them with the blueprint candidates anyway). Write the wording so it reads naturally with those candidates.
            - Do not put another question's value into choices or wording. Do not hint which choice is right.
            - Never name only some of the items of one group when asking about it ("누리, 다온, 라온의 합계" while 가람 is also in the table): the left-out item shows which item another question marks as excluded. Ask about the whole group or describe the items by condition; copy the given 구할 값 wording for the item set.
            """ + KOREAN_STYLE;

    /** 4단계(BIZ) 정답 쪽 프롬프트. depth 는 과제 규모 */
    static String answerBiz(String depth) {
        return """
                You write the answer side of a non-development task. You receive the blueprint, the visible text, documents and CSVs, and the question text. You write only the answer keys, never candidate-visible text.
                Rules:
                - keys: one per question (id = case name, e.g. Q2). Same number of questions as the blueprint cases. Size: see [Task parameters] at the end.
                - Short answer: accepted = the blueprint case's expected, checked against the material numbers (first item = the number only, in the unit of the question wording, no commas); calc = a check formula from the materials. For multiple-choice and judgment questions leave accepted and calc empty.
                - calc: v("자료/file.csv", "column=value;column=value", "column name") is the cell of exactly one matching row. Use only the ASCII operators + - * /, parentheses and round(x, digits) (never −, ×, ÷).
                - calc values: every number in a calc formula must be read from the materials, not typed in. A value that a document states (a target, a limit, a rate, a unit price, a total) is referenced with v() or taken from a CSV cell; never write a target or criterion such as 82.0, 86.0 or 0.05 into the formula unless the same number appears in the visible materials or the question text. If a rounding or conversion constant is needed, use only 1, 10, 100, 1000 or round(x, digits). Do not invent a value that is in no material.
                - commonWrongAnswers: for each short answer, 1–2 trapped values (value = number only, reason). They differ from the answer by more than 0.5%. Multiple choice: [].
                - checklist: Korean markdown with '## 필수 항목' (numbered, taken from the items under [Deliverable] at the end of the input; for a plan: conclusion, 3 reasons citing material numbers, the trap-related calculation, the judgment choice and its reason, risks and responses), '## 참고 계산', '## 흔한 함정'.
                """ + KOREAN_STYLE + "\n[Task parameters]\n" + depth + "\n";
    }

    private static final java.util.Map<String, String> RESOURCES = new java.util.concurrent.ConcurrentHashMap<>();

    /** 품질 게이트 검사 점검의 프롬프트(resources/taskgen/review/<이름>.md) */
    static String check(String name) {
        return resource("taskgen/review/" + name + ".md");
    }

    static String resource(String path) {
        return RESOURCES.computeIfAbsent(path, r -> {
            try (var in = new org.springframework.core.io.ClassPathResource(r).getInputStream()) {
                return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("프롬프트 파일(" + r + ")을 읽지 못했습니다", e);
            }
        });
    }
}
