package com.pair.domain.taskgen.service;

import java.util.List;
import java.util.Random;

/**
 * DEV 과제의 NOTES.md 기록 형식을 코드가 정한다(2026-12-01: AI 에게 맡기면 4개 과제가 모두 "운영 기록 / ○○ 기록에는 …라고 적혀 있다" 틀이라
 * 응시자가 요령을 익힐 수 있었다). 과제마다 형식 하나를 무작위로 골라 설계도·작성 프롬프트의 사용자 입력에 넘긴다.
 * 파일 이름은 늘 NOTES.md 이다.
 */
final class NotesFormatService {

    private NotesFormatService() {}

    /** 형식 하나: 이름과 쓰는 법(영어 지시, 말투 예만 한국어) */
    static final List<String> FORMATS = List.of(
            "이슈 스레드 — an issue thread: a title line like \"#142 …\", then comments from several named people, each line \"김OO: …\". Off-topic comments between people are the noise.",
            "고객 문의 응대 기록 — customer inquiry handling log: each entry has an inquiry (문의) and the agent's reply (응대) with a date. Inquiries about other topics are the noise.",
            "회의록 — meeting minutes: a title with date and attendees, then speaker remarks and 결정/남은 질문 items. Agenda items about other topics are the noise.",
            "인수인계 메모 — a handover memo from one person to the next: informal first-person notes by topic (\"~는 이렇게 해 왔다\", \"~는 아직 모른다\"). Notes about other chores are the noise.",
            "정산·대조 기록 — a settlement or reconciliation record: dated lines of settled cases, partner sheet lines and operations entries. Entries about other topics are the noise.",
            "변경 이력·장애 대응 타임라인 — a change history or incident timeline: time-ordered entries \"10:20 …\" with who did what and what was seen. Unrelated entries are the noise.");

    /** 형식 하나를 무작위로 고른다 */
    static String pick(Random random) {
        return FORMATS.get(random.nextInt(FORMATS.size()));
    }

    /** 설계도 입력에 붙는 줄 */
    static String blueprintLine(String format) {
        return "\nNOTES.md 기록 형식(코드가 정함): " + format
                + "\nWrite every place=notes fact in this form's voice (its own speakers, entries and wording), not as \"○○ 기록에는 …라고 적혀 있다\". Noise records are natural entries of the same form.";
    }

    /** 작성 입력에 붙는 줄 */
    static String writingLine(String format) {
        return "\nNOTES.md 기록 형식(코드가 정함): " + format;
    }
}
