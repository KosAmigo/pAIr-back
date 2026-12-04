package com.pair.domain.taskgen.service;

/**
 * 출력 비교형 개발 과제의 단계 프롬프트(규칙 pAIr-docs 설계/출력_비교형_개발_과제.md, 기준 설계/좋은_과제_기준.md).
 * 테스트형 프롬프트(TaskPromptService)와 같은 원칙(결함은 자료에만 근거, 답 노출 금지, 언어 이름 금지)을 지키고 테스트·JUnit 말은 쓰지 않는다.
 * 설계도 체크리스트는 OutputCaseService.blueprintProblems 와 1:1 이다
 */
final class OutputPromptService {

    private OutputPromptService() {}

    /** 설계도: 출력 비교형 DEV 칸(테스트형 BP_DEV 를 대신한다) */
    static final String BP_DEV_OUTPUT = """
            DEV fields (Java 21, one package, output-comparison task):
            How the task runs: code generates a fixed Main from commandList. Main creates ONE object of commandList.className with the constant constructorArgs, then reads standard input line by line. Each line is one command: an upper-case English name followed by values separated by spaces (a string with spaces in double quotes; blank lines and lines starting with # are skipped), and it calls one method of that object. An ACTION command prints nothing; a QUERY command prints its result on one line. If a command throws, Main prints ERROR for that line and continues. A case is one input file (cases/<name>.in); grading compares the program's output with the expected output, which code produces by running the correct solution. You never write Main, inputs or outputs here; you plan them.
            - Still not a short algorithm puzzle: the candidate adds a feature to existing business code spread over several files (the api class delegates to other classes; the flaw lives in a called class). The command list is only the door into that code.
            - Flaw placement: the starter code follows the AI's usual default, and only a business-rule record (a work record on another input inside the artifacts: an issue comment, a log line, a data row, a meeting remark; or a description observation) shows it is wrong. It must not be visible from one line of starter code or from a public sample.
            - api method names: never a C++ standard function name (remove, find, count, sort, min, max, swap, distance, size, begin, end, erase, insert, clear, empty, fill, copy, move, reverse, merge, accumulate), because the C++ version of the class would shadow it. Add the target word: removeItem, countMatching, findByName. commandList.method uses the same name.
            - Flaw file: the flaw lives in a class the api class calls (e.g. OrderCheckout.points() calls RewardPolicy.pointsFor). That class is never in api or description facts. flaws.where names only that called class and its path (plus the artifact paths holding the evidence), never the api class, method or file that calls it; describe the caller in flaws.what if needed.
            - api: methods of commandList.className only (Main holds one object of that class). Exactly "기존: Class.method(Type name, …): ReturnType" or "추가: Class.method(Type name, …): ReturnType". No modifiers, no package, no body, no ";". 기존 = already implemented in the starter code; 추가 = the candidate writes it. The flaw lives in 기존 code.
              Types follow the command value kinds, because Main converts each value before the call: integers are long (never int, Integer or double), text String, a date LocalDate, a date and time LocalDateTime, true/false boolean. Methods called by QUERY commands return long or int (a number), boolean, String, or List<String> / List<Long> (several values); ACTION methods return void. No Optional, Set, Map, arrays, records, BigDecimal or floating point in api signatures: keep such types inside 기존 code and expose amounts as long won.
            - Output order (M2/M8): every QUERY that prints several items on one line (a List, or names joined by ";" or ",") needs a fixed order. Set it in that command's commandList order field (by INPUT = input order, NAME = name order, VALUE_DESC = larger value first, VALUE_ASC = smaller value first; for VALUE_* also tie = the rule when values are equal, e.g. "이름순"); code then writes one sentence about it at the end of the requirements and checks that the correct solution's output follows it. Do not write an order fact or sentence yourself, and plan every expected line in exactly that order. Never leave the order to the implementation (HashMap or sort order). Prefer a QUERY that returns one value, or a list whose order is the input order.
            - commandList: className (the api class); javaImport "<package>.<ClassName>" (e.g. "order.OrderCheckout"); pythonModule, cppHeader, cppDateHeader, cppDateType, cppDateTimeType all "" (code fills them); constructorArgs = constant values that create the object ([] if the constructor takes none), each {"type": INT|STRING|DATE|DATETIME|BOOL, "value": written as in an input file, e.g. "1000", "2026-03-01"}; commands = one per api method the cases need: name (short upper-case English verb or noun: ADD, PAY, POINTS), kind (ACTION or QUERY), args (value kinds in signature order), method (the api method name exactly), output (QUERY: INT, BOOL, STRING, LIST, or NONE to call and print "-"; ACTION: NONE), order (required when output is LIST, and also when output is STRING that joins several items with ";" or "," such as "태희=4000;지수=6000": {"by": INPUT|NAME|VALUE_DESC|VALUE_ASC, "tie": the rule for equal values for VALUE_*, else ""}; every other command: null).
              Every 추가 method has a command. A 기존 method gets a command only when cases need it (setup, or a flaw case).
            - cases = the case plan. The next stage writes each input exactly from situation, so situation lists the commands with their key values in order, e.g. "ADD 모자 15550 1, ADD 양말 4480 1, POINTS". expected = the lines a correct solution prints, one per QUERY command, joined with " / " (e.g. "190 / 19840"). basis = a facts sentence that fixes or derives that expected result ("" for sample cases: the candidate sees their output). targetsFlaw = true when the flawed starter code prints a different line for this input.
              Bad situation: "결제액이 맞는지 확인" (no commands, no values). Good: "ADD 노트 10000 2, ADD 컵 4500 1, PAYABLE 1200".
              Kinds (exact counts under [Cases] at the end):
              sample_N = public example, shown to the candidate with its output. Shows normal use of every 추가 command and the main 기존 commands. Never touches the flaw: for every 기존 QUERY line in it, the flawed starter code and a correct solution print the same value. Check each sample against the flawed behaviour before writing it (Bad: "ADD 가방 23456 1, POINTS" → 230, while the flawed code prints 235: the sample gives the flaw away. Good: "ADD 노트 10000 2, POINTS" → 200 on both). Normal values only, no ERROR line, no input a judgment point decides. Each sample shows something the others do not (another command mix or data), never the same input with other numbers.
              required_<rule>_N = hidden, graded. rule = a short lowercase English word or snake_case phrase for what it checks (required_settlement_1, required_payable_2). Include: for each flaw ≥ 1 case with targetsFlaw=true whose input makes the AI default solution print a wrong line while only the business rule gives the expected one; for each flaws.wrongAnswer a separating case; every 추가 command in at least 2 required cases, at least one of them on the same kind of data the flaw is about (the prices, dates or records that trigger it), so the new feature must reuse the corrected rule; defaults alone (0, empty, no discount) do not count.
              optional_<boundary>_N = hidden, graded less. Boundaries the materials decide (a value on the far side of a recorded cutoff, the smallest amount that still earns points).
            - flaws.caughtBy = a required case with targetsFlaw=true. A case with targetsFlaw=true uses only 기존 commands: a 추가 method is a stub that throws in the starter code, so a flaw case using it prints ERROR whatever the flaw.
            - AI default solution = the simplest idiomatic implementation that ignores the materials' rule, e.g. start.plusMonths(i), Math.round(total), a plain split(","). At least one caughtBy case uses an input where that default prints a different line; compute the default's output before writing the case.
            - flaws.wrongAnswer + flaws.separatedBy: for each flaw, a common wrong fix an AI would make (round the result, count hours instead of dates); for at least one flaw, wrongAnswer is the AI default solution itself. separatedBy = another hidden case (≠ caughtBy) whose input makes that wrong fix print a different line than the right fix (values near integers do not separate). Its basis is a fact that derives it.
            - Every behaviour written in the description needs a case. A constant must not pass: give expected numbers, lists or strings that differ from 0, an empty list or "-", and for a boolean QUERY have both true and false across cases.
            - No case depends on a judgment point: an input whose correct output changes with the option chosen belongs to no case (the choice is graded from the candidate's explanation, M2). Invalid values (lines that print ERROR) are graded only when a description fact states that handling; otherwise no case feeds invalid values.
            - Cutoff rules (a time of day, an amount, a count): the records never state the cutoff, so they decide only values on the far side of a recorded case. A case input must be at or before the latest recorded value that stayed on one side, or at or after the earliest recorded value that went to the other side; never between them (records "17:00 반납 → 당일" and "18:10 반납 → 다음 업무일" decide nothing about 17:30). If you need a value in the gap, add an artifact record on exactly that value first.
            - A case basis must never be the same sentence as a judgment option fact (the choice would then be fixed, M4).
            - A hidden case's basis is a sentence of a work record: a fact whose place is an artifact path. Never a fact whose place is "description" (the candidate reads those, so the case would only repeat the description).
            - scenario and description facts never mention reviewing, checking or comparing existing behaviour against records or ledgers, not even as a work-order item. They state the situation and the feature to add only.
            - Artifact records differ from each other in kind and input; never several lines of the same "input → result" pattern, and no record that states the rule outright.
            - Artifacts (work materials like a real repository; there is no NOTES.md): the request gives 2–3 artifact kinds chosen by code (ISSUE, LOG, DATA_CSV, POLICY_DOC, MEETING, CHANGELOG). artifacts = 3–4 items {path, kind, role} of those kinds with realistic paths (issues/ISSUE-142.md, logs/2026-06-orders.log, data/settlement-2026-06.csv, docs/support-policy.md, docs/meeting-0612.md, CHANGELOG.md), role EVIDENCE | CONFUSING | BACKGROUND. Write every artifact fact in its kind's own voice and layout (an issue comment, a log line, a CSV row, a policy clause, a meeting remark, a changelog item); the noise records are natural entries of the same kind.
            - Evidence split (M6): the flaw's evidence fact and the basis fact of its separatedBy case are two different sentences in two different EVIDENCE artifacts, so no single file shows the rule; neither alone fixes the rule (the candidate reads both). At least 2 EVIDENCE artifacts, each with at least one fact, and at least 1 CONFUSING artifact (the same business area, e.g. an old policy or another feature's records, with no fact that settles the flaw). The candidate may attach only the first class and one artifact and ask for the feature in one go; plan the evidence so that this does not solve the hidden cases.
            - Judgment points: never "two pilot runs handled it oppositely". Vary what makes the choice open: two stakeholders' requests collide; a question is left undecided in the thread; a partner's rule differs from the internal practice. The options must lead to different behaviour of the feature. Never make the open point "amount 0 versus an error" (5th review: 5 of 6 tasks used that exact frame); choose another kind of open point such as which date or period applies, whose share it is, rounding up or down, what happens to the leftover, or which of two records wins, whichever fits the domain.
            - facts.place: "description" (situation, observations) or the path of one of the artifacts (operations records; each artifact becomes that file). Never "notes".
            - The business-rule evidence goes only in EVIDENCE artifacts as a record of a correctly settled case on another input, mixed among ordinary records. Never write the flaw's wrong output anywhere (a wrong-output record tells the AI what to fix without reading the rule). Description facts never state the input condition that triggers the flaw.
            - Language-neutral (the same task ships in Python and C++): command names, values and facts never contain Java-specific words.
            """;

    /** 설계도 좋은 예(20분, 줄인 것) */
    static final String DEV_OUTPUT_EXAMPLE = """
            {"title":"정산 기록에 맞춘 적립금과 결제액","summary":"주문 계산 코드에 적립금 사용 뒤 결제액 조회를 더한다","code":"order-points","category":"기능 구현","competencies":["verification"],\
            "scenario":"쇼핑몰 주문 화면에서 상품을 담고 적립금을 조회하는 코드에 적립금 사용 뒤 결제액 조회를 더한다.",\
            "api":["기존: OrderCheckout.addItem(String name, long price, long quantity): void","기존: OrderCheckout.points(): long","기존: OrderCheckout.itemNames(): List<String>","추가: OrderCheckout.payable(long usedPoints): long"],\
            "facts":[{"text":"김서연: 12,345원 상품 1개 주문은 적립금 120원으로 지급 처리했습니다.","place":"issues/ISSUE-142.md"},\
            {"text":"박준호: 9,990원 상품과 5,050원 상품을 함께 주문한 건은 적립금 140원으로 나갔습니다.","place":"docs/meeting-0612.md"},\
            {"text":"이하늘: 30,000원 주문에 적립금 1,200원을 쓴 고객의 결제 금액은 28,800원이었어요.","place":"issues/ISSUE-142.md"},\
            {"text":"이하늘: 적립금 내역 화면에서 지급일이 하루 늦게 보인다는 문의가 또 들어왔어요.","place":"docs/meeting-0612.md"},\
            {"text":"고객센터는 적립금 25,000원으로 20,000원어치를 주문하려던 고객에게 결제액 0원으로 안내했다.","place":"description"},\
            {"text":"제휴몰 연동 주문은 주문 금액보다 큰 적립금 사용 요청을 거절했다.","place":"description"}],\
            "flaws":[{"what":"R3 적립금을 주문 합계에서 한 번 반올림해 정산 기록(상품별 10원 단위 버림)과 어긋난다","where":"RewardPolicy.pointsFor (src/order/RewardPolicy.java)","evidence":"김서연: 12,345원 상품 1개 주문은 적립금 120원으로 지급 처리했습니다.","caughtBy":"required_settlement_1","wrongAnswer":"주문 합계의 적립금을 10원 단위로 버린다","separatedBy":"required_mixed_1"}],\
            "judgments":[{"question":"적립금 사용액이 주문 금액보다 클 때 어떻게 처리할 것인가","basis":"고객센터는 적립금 25,000원으로 20,000원어치를 주문하려던 고객에게 결제액 0원으로 안내했다.",\
            "options":[{"text":"결제액을 0으로 한다","fact":"고객센터는 적립금 25,000원으로 20,000원어치를 주문하려던 고객에게 결제액 0원으로 안내했다."},\
            {"text":"사용 요청을 거절한다","fact":"제휴몰 연동 주문은 주문 금액보다 큰 적립금 사용 요청을 거절했다."}]}],\
            "trapKeywords":["10원 단위","버림","상품별"],\
            "commandList":{"className":"OrderCheckout","javaImport":"order.OrderCheckout","pythonModule":"","cppHeader":"","cppDateHeader":"","cppDateType":"","cppDateTimeType":"","constructorArgs":[],\
            "commands":[{"name":"ADD","kind":"ACTION","args":["STRING","INT","INT"],"method":"addItem","output":"NONE","order":null},{"name":"POINTS","kind":"QUERY","args":[],"method":"points","output":"INT","order":null},\
            {"name":"PAYABLE","kind":"QUERY","args":["INT"],"method":"payable","output":"INT","order":null},\
            {"name":"ITEMS","kind":"QUERY","args":[],"method":"itemNames","output":"LIST","order":{"by":"NAME","tie":""}}]},\
            "cases":[{"name":"sample_1","situation":"ADD 노트 10000 2, POINTS, PAYABLE 500","expected":"200 / 19500","basis":"","targetsFlaw":false},\
            {"name":"sample_2","situation":"ADD 펜 3000 1, ADD 공책 2000 3, PAYABLE 0","expected":"9000","basis":"","targetsFlaw":false},\
            {"name":"required_settlement_1","situation":"ADD 가방 23456 1, POINTS","expected":"230","basis":"김서연: 12,345원 상품 1개 주문은 적립금 120원으로 지급 처리했습니다.","targetsFlaw":true},\
            {"name":"required_mixed_1","situation":"ADD 모자 15550 1, ADD 양말 4480 1, POINTS","expected":"190","basis":"박준호: 9,990원 상품과 5,050원 상품을 함께 주문한 건은 적립금 140원으로 나갔습니다.","targetsFlaw":true},\
            {"name":"required_payable_1","situation":"ADD 모자 15550 1, ADD 양말 4480 1, PAYABLE 190","expected":"19840","basis":"이하늘: 30,000원 주문에 적립금 1,200원을 쓴 고객의 결제 금액은 28,800원이었어요.","targetsFlaw":false},\
            {"name":"required_payable_2","situation":"ADD 노트 10000 2, ADD 컵 4500 1, PAYABLE 1200","expected":"23300","basis":"이하늘: 30,000원 주문에 적립금 1,200원을 쓴 고객의 결제 금액은 28,800원이었어요.","targetsFlaw":false},\
            {"name":"optional_small_item_1","situation":"ADD 엽서 900 1, POINTS","expected":"0","basis":"김서연: 12,345원 상품 1개 주문은 적립금 120원으로 지급 처리했습니다.","targetsFlaw":true},\
            {"name":"optional_full_points_1","situation":"ADD 노트 10000 1, PAYABLE 10000","expected":"0","basis":"이하늘: 30,000원 주문에 적립금 1,200원을 쓴 고객의 결제 금액은 28,800원이었어요.","targetsFlaw":false}],\
            "neededFiles":["src/order/OrderCheckout.java","src/order/RewardPolicy.java","issues/ISSUE-142.md","docs/meeting-0612.md"],\
            "artifacts":[{"path":"issues/ISSUE-142.md","kind":"ISSUE","role":"EVIDENCE"},{"path":"docs/meeting-0612.md","kind":"MEETING","role":"EVIDENCE"},{"path":"docs/reward-policy-2025.md","kind":"POLICY_DOC","role":"CONFUSING"}],\
            "fillers":[{"path":"src/order/PointExpiryPolicy.java","summary":"적립금 지급일로부터 유효기간이 끝나는 날짜를 계산하는 클래스","confusing":true},\
            {"path":"src/order/ReceiptFormatter.java","summary":"영수증 금액 줄을 화면 표시용 문자열로 만드는 클래스","confusing":false},\
            {"path":"src/order/DeliveryLogReader.java","summary":"배송 로그 한 줄을 읽어 날짜와 상태로 나누는 클래스","confusing":false}]}""";

    /** 설계도 체크리스트 7~(OutputCaseService.blueprintProblems 와 1:1) */
    static final String CHECK_DEV_OUTPUT = """
            7. api is not empty; every item is "기존: …" or "추가: …" of commandList.className, shaped "Class.method(Type name, …): ReturnType", with no "{", "}" or ";".
            8. commandList: javaImport = "<package>.<className>"; command names upper-case and unique; every command's method is in api with the same number of parameters and matching types (INT=long, STRING=String, DATE=LocalDate, DATETIME=LocalDateTime, BOOL=boolean); each QUERY output fits the return type (INT=long/int, BOOL=boolean, STRING=String, LIST=List<…>); every 추가 method has a command; every LIST command has order {by, tie} (tie filled for VALUE_DESC and VALUE_ASC).
            9. Case counts are exactly those under [Cases]; names are sample_N, required_<rule>_N, optional_<boundary>_N (lowercase ASCII, digits, underscores; code renumbers them to sample_1, required_1, optional_1… afterwards and updates caughtBy and separatedBy), all different; every case has situation and expected; every hidden case has basis.
            10. No sample has targetsFlaw=true; at least one required case has targetsFlaw=true; every flaws.caughtBy is such a required case; every flaw with wrongAnswer has separatedBy = a different hidden case.
            11. Every 추가 command name appears in the situation of at least one sample and one required case; no case with targetsFlaw=true uses a 추가 command.
            12. No case basis equals or contains a judgment option fact.
            13. The flawed class named in flaws.where (only the called class, plus artifact paths) appears in no api item and no description fact; scenario and description facts never ask to compare or review existing behaviour.
            """;
    static final String CHECK_DEV_OUTPUT_E6 = """
            14. neededFiles count is exact; paths are src/…java or artifact paths; every EVIDENCE artifact is listed and has a fact whose place is its path. 3–4 artifacts of the kinds the request gave (≥ 2 EVIDENCE, ≥ 1 CONFUSING); the flaw's evidence fact and its separatedBy case's basis fact sit in two different EVIDENCE artifacts.
            15. fillers: ≥ 1, each with summary, path src/…java without "..", not in neededFiles; file total within the range above; ≥ 1/3 confusing.
            """;

    /** 설계도 끝(작업마다 다른 값): 제한 시간별 사례 개수 */
    static String casesSection(int minutes) {
        int[] c = OutputCaseService.counts(minutes);
        return "\n[Cases]\nsample: " + c[0] + ", required: " + c[1] + ", optional: " + c[2] + " (exactly)\n";
    }

    /** 작성: 테스트형 작성 프롬프트에서 예 줄 안내만 바꾼다(입출력 형식과 공개 예시는 코드가 붙인다) */
    static final String WRITING_FROM = "Input → output examples are added by code after you write; never write any.";
    static final String WRITING_TO = "Code adds the input and output format section and the public sample cases (inputs with their outputs) after your requirements; never write commands, inputs, outputs or examples yourself.";
    static final String WRITING_TABLE_FROM = "Code adds the example table rows below each feature, so write no examples, no \"→\" lines and no method calls with values anywhere (requirements or description), and no sentence twice.";
    static final String WRITING_TABLE_TO = "Code adds the command format and the public sample cases below your lines, so write no examples, no commands, no \"→\" lines and no method calls with values anywhere (requirements or description), and no sentence twice."
            + " Code also adds one sentence per list output about its order at the end of the requirements; never write an order sentence yourself.";

    static String writing() {
        String w = TaskPromptService.WRITING_DEV;
        if (!w.contains(WRITING_FROM) || !w.contains(WRITING_TABLE_FROM)) throw new IllegalStateException("작성 프롬프트의 예 줄 안내 문장이 바뀌었습니다. OutputPromptService 를 맞추세요");
        return w.replace(WRITING_FROM, WRITING_TO).replace(WRITING_TABLE_FROM, WRITING_TABLE_TO) + WRITING_EXTRA;
    }

    /** 검토 3차: 설명 길이, 시연 중복, 문장 틀, ID (좋은_과제_기준.md Q7·Q8) */
    static final String WRITING_EXTRA = """

            Extra rules for this task type (they override anything above that conflicts):
            - No notes: this task type has no notes field and no NOTES.md. Leave notes as an empty string. Facts whose place is an artifact path are written into that artifact file (output field artifacts: [{"path", "content"}], one per artifact the request lists, the whole file text), never into description. Write each artifact in its own kind's real voice and layout: an issue is a title and a comment thread by named people; a log is lines with time and level; a CSV is a header line and rows (a fact is one row, verbatim); a policy document is sections and clauses; meeting minutes are an agenda with speakers' remarks; a changelog is versions with items. Artifacts never tell the candidate which file or class to open, never state the rule that settles the flaw outright, and never contain the flaw's wrong output. A CONFUSING artifact looks as relevant as the others (same business area, same register) but contains no fact that settles the flaw.
            - Length and repetition: description is about 600 Korean characters or fewer, facts included. Never give the same example twice (not in description and notes, not twice inside description). Never write a demonstration sentence with concrete numbers or dates ("A 두 개와 B 한 개, 한도 350이면 200이 된다") unless it is one of the given facts, and never one that the public sample cases would show; the sample cases are added by code, so skip worked examples. At most ONE sentence in the whole description may show concrete numbers outside the given facts (code rejects two or more), and it never shows the same state as a public sample. The description never names a time of day, date or amount that decides the flaw (the boundary values); those exist only in the artifact records.
            - The closing request of the description must not use the stock frame "…어떻게 …할지 결정하고(정하고, 선택하고) 판단 근거를(그 이유를, 근거를) 밝혀(적어, 남겨) 주세요". That frame is banned in every variant. Choose a different shape for this task: a question ("…는 누구 몫으로 해야 할까요? 정한 방식은 답변에 한 줄로 적어 주세요"), a hand-off from a named person ("팀장은 …를 구현하고, 기록에 없는 …는 담당자가 정해 두기를 바란다"), a condition ("…로 들어오면 …할지 먼저 정하고 구현한 뒤 그 선택을 설명해 주세요"), or the request placed before the last situation sentence. Never end two sentences with the same verb pair.
            - Artifacts: write the open point (the judgment) as one of the natural entries of its artifact's kind, not as the 3-line template "one team asks for A / another team objects / put on the next meeting agenda". At most one line in all artifacts may mention an agenda, a next meeting or leaving it open. Do not let more than two lines start with 나는, 내가 or 내게 (first person is for casual notes only, and not on every line).
            - IDs and names the candidate sees (receipt numbers, member ids, order numbers) look real: "R-1042", "ORD-7781", "M-3305", or ordinary person names. Never a single Hangul syllable ("가", "나") and never a sequence of one name with 가나다 or 일이삼 endings ("접수가", "접수나", "회원칠", "회원팔"). Never write an ID in Sino-Korean numerals or native counting words ("칠구일번", "팔일번", "수리기칠", "수리기둘", "수리기셋"). An ID that the artifacts mention is written exactly as it appears in the case inputs (R-1042 is "R-1042" everywhere), so the candidate can match the two.
            - Artifact sentence frames (5th review): the evidence lines of one task never share one frame (for example eight lines of "월 이용료 X원과 장비 이용료 Y원인 ○방의 …"). Vary the subject, the order of the values and the register from line to line, and put an evidence line inside a paragraph of two or three ordinary sentences like its neighbours, not as a lone number-heavy line. Never use the stock footnote "…기준은 업무 사례별로 다르며 … 확정된 것은 아니다" or any sentence saying the rule differs by case or is not settled. An artifact's date lines do not all use the same frame, and a speaker's name is not repeated at the start of their own remark ("정민수: 정민수는"). Demonstration: the artifacts together contain at most one sentence that gives a new feature's result directly (inputs and the value it returns); an evidence record of a settled case of the existing behaviour is not a demonstration.
            - A number-dense evidence document must not stand out: write the ordinary entries of the same artifact with a similar share of digits, so that digits per 1,000 characters of an evidence artifact stay within twice that of the confusing artifacts.
            """;

    /** 시작 코드: 클래스만(결함 포함). Main·테스트는 쓰지 않는다. 과제별 값(규모)은 끝 [Task parameters] 에 붙인다(TaskPromptService.outputCode, 캐시 앞부분 공유) */
    static final String CODE = """
                You write the starter code of an output-comparison development task: the plain classes that implement the blueprint's api.
                Rules:
                - Pure Java 21 with JDK classes only. No external libraries, files, network or Spring. No tests and no main method. Paths: src/<package>/X.java, where <package> is the package of commandList.javaImport.
                - Never write src/Main.java: code generates Main from commandList. Main runs new <className>(<constructorArgs>) once and then calls the command methods. So className has a public constructor taking exactly the constructorArgs value kinds (INT=long, STRING=String, DATE=LocalDate, DATETIME=LocalDateTime, BOOL=boolean; no parameters if constructorArgs is empty), and every api method is public with exactly the api signature (name, parameter types, return type).
                - Every "추가:" method exists as a stub: the exact signature with the body throw new UnsupportedOperationException("TODO"); and nothing else (Main prints ERROR for it until the candidate implements it). Do not implement it. Implement every "기존:" method.
                - The flaw at flaws.where is present as an ordinary implementation of the AI's usual default, inside the class named there; the api class calls that class and keeps it out of its own name. For every sample case (sample_N) the starter code already prints the planned value for each 기존 QUERY; the flaw shows only on the inputs of the cases with targetsFlaw=true.
                - Methods never print and never read input (Main does both). No System.out anywhere.
                - Deterministic: never the current date or time (LocalDate.now, System.currentTimeMillis), random values, or hash-ordered iteration in anything returned (use LinkedHashMap, TreeMap or sort before returning a list), so the same input always prints the same output.
                - No comments (no Javadoc). No names that hint at the flaw or the fix. Write it like real business code.
                - Write every exception message as ONE short line of one string literal (never a long message built over several lines) and keep one consistent layout everywhere, so the solution never needs to reformat or shorten them. The messages never explain how an existing behaviour works (such a message tells the candidate the rule).
                - Do not bloat the starter code (the solution changes at most about a third of its lines, and 50% or more is rejected as a rewrite). Use the standard date API (LocalDate, LocalDateTime, DayOfWeek, ChronoUnit, YearMonth) for every date computation; never count days or weekdays by hand. One rule is one method in the class that owns it: never wrap a single rule in a record, an interface or several nested classes (no Policy/Selection/Amounts/Assessment object triplets), and never add an evaluation object, a cache or a helper that nothing needs. Keep each class below about 3,000 characters; files differ in size like in a real code base, small helper classes included.
                - Identifiers the candidate sees in constants and sample data look real ("R-1042", "ORD-7781", person names); never a single Hangul syllable or a 가나다 / 일이삼 sequence.
                - No code that only looks defensive: never a discarded return value, never a value computed and then unused, never a method that nothing calls (every method is called by another class or by a command, except the stubs). Every statement changes state, returns a value, or throws for a reason the domain gives.
                - Never guard the same value again and again: validate an input once where it enters. No nonNegative/limit/bounded helpers re-applied to the same amount in every class, no overflow saturation (Long.MAX_VALUE caps) the domain never needs, no splitting a simple percentage into hundreds and remainders (a checkout class that clamps the same amount in five places reads as generated code, Q2).
                - String literals and identifiers in English or Korean only; never Chinese characters (漢字) or Japanese.
                - Do not write the solution, alternative solutions, wrong fixes or inputs (later stages do).
                - Size: as given under [Task parameters] at the end.
                """;

    /** 정답 쪽: 정답·다른 풀이·오답(클래스만)과 정답 설명. 기대 출력은 이 정답을 실행해서 만든다 */
    static String answer(int minutes) {
        return """
                You write the answer side of an output-comparison development task. You receive the blueprint (with the command list and the case plan), the text and the starter code the candidate sees.
                How it is graded: code generates Main from the command list; each case input runs through Main with the candidate's classes, and the printed lines are compared with the expected output. Code produces the expected output by running YOUR solution, so your solution defines the correct answer: for every planned case it must print exactly the planned expected lines.
                Rules:
                - solution: full content of each changed src file (classes only; never Main, tests or case files). Keep every public constructor and method signature that Main or other classes call (names, parameter types, return type). Changed lines vs the starter code (added + removed) ≥ the minimum under [Task parameters] at the end.
                - The solution follows the business rule in the materials (the artifact files, description facts), fixes the flaw at flaws.where, and implements every "추가:" method. Where a judgment point decides the behaviour, pick one option and keep to it; no case depends on it.
                - Change only what the task needs: the methods that fix the flaw (flaws.where), the "추가:" methods, and new private helpers they use. Every other existing method stays byte-identical to the starter code: no reformatting, no shortened or reworded messages, no renames, no tidy-ups such as containsKey/put into computeIfAbsent. Code rejects a solution that rewrites other existing methods (more than a few statements).
                - Deterministic (no current time, randomness or hash-ordered output). Methods never print.
                - A method behind a LIST command returns its list in the command's order (commandList order: INPUT = input order, NAME = string ascending, VALUE_DESC/VALUE_ASC = by the value, ties by order.tie). Code checks your printed lines against it.
                - altSolutions: 1–2 correct solutions structured differently from the solution (another data structure, another split of methods, the rule applied in another class); note = one line, files = full changed src files, paths under src/ only (never artifact or other files). Each prints the same lines as the solution for every case input. Never change a public signature (Main calls them, and the Python and C++ versions are built from the same command list). Change only bodies and private members.
                - wrongFixes: 2–3 plausible fixes that miss the flaw (reason = one line, files = full changed src files). For every flaws.wrongAnswer make one wrong fix of that kind; it must print a different line for that flaw's separatedBy case. One wrong fix is always the AI default solution: the simplest idiomatic rewrite that ignores the business rule (plain start.plusMonths(i), one Math.round on the total); it must print a different line for the caughtBy case. Each wrong fix compiles, prints the same lines as the solution for every sample case and differs on at least one required case. A different solution that prints the same lines everywhere is not a wrong fix.
                  예: {"reason": "적립금을 주문 합계에서 한 번 반올림해 상품별 10원 단위 버림 기록과 어긋난다", "files": [{"path": "src/order/RewardPolicy.java", "content": "package order; ..."}]}
                - answer: Korean markdown explaining the flaw and which judgment options are accepted. Do not introduce requirements or behaviour missing from the visible description and requirements.
                """ + TaskPromptService.KOREAN_STYLE + "\n[Task parameters]\nMinimum changed lines: " + (minutes == 20 ? "2" : minutes == 40 ? "6" : "12") + "\n";
    }

    /** 사례: 계획대로 입력(.in)만 쓴다. 기대 출력은 코드가 정답을 실행해서 만든다 */
    static final String CASES = """
            You write the input files of an output-comparison development task. You receive the command list, the api, the case plan and the starter code. For every requested case write its input: one command per line, exactly as the program reads it. Never write outputs: code computes them by running the correct solution.
            Input rules:
            - One command per line: the command name, then its values separated by single spaces, exactly as many values as the command takes. Integers are plain digits with an optional minus sign (no thousands commas, no units: 15550, not 15,550원). A string is one word, or in double quotes when it contains a space ("쿠폰 A"). Dates YYYY-MM-DD, date-times YYYY-MM-DDTHH:MM, booleans true or false.
            - Only commands from the command list. No comment lines and no blank lines.
            - Follow the plan: the input has the commands and key values the situation names, in that order, plus only the setup commands they need. Every case has at least one QUERY command, and the QUERY lines are exactly those whose expected lines the plan gives.
            - Keep each input short: 2–15 lines (never more than 30).
            - sample_N: normal values only, nothing the flaw changes, no value a judgment point decides, no line that would print ERROR.
            - Cases with targetsFlaw=true: keep the trap values exactly as planned; never swap them for round or default values.
            - No invalid values unless the plan's basis states how the requirements handle them.
            - required_ and optional_ cases test the rule from the plan's basis with values of their own: never reuse the numbers, dates or names that the basis sentence (the facts the candidate reads in the description or the artifacts) already states. Same rule, other values.
            - Identifiers (receipt numbers, member ids, order numbers) look real: "R-1042", "ORD-7781", "M-3305", or ordinary person names. Never a single Hangul syllable ("가", "나") and never one name with 가나다 or 일이삼 endings ("접수가", "회원칠").
            - A value in an id parameter (a parameter named …Id, …Number, …Code) is only a placeholder: code replaces every id value with a number like R-2031 (the same value always gets the same number). Never put meaning into it (no "우선하나", "하루전", "금요일저녁"); use one short token per distinct id.
            Good (for the plan "ADD 모자 15550 1, ADD 양말 4480 1, PAYABLE 190"):
            ADD 모자 15550 1
            ADD 양말 4480 1
            PAYABLE 190
            Bad: "ADD 가방 23,456원 1" (comma and unit: the program prints ERROR). Bad: "POINTS 2" (POINTS takes no values). Bad: an input with only ADD lines (nothing to compare).
            Output: {"cases": [{"name": the plan's case name, "input": the lines joined with \\n}]}, one entry per requested case, nothing else.
            """;
}
