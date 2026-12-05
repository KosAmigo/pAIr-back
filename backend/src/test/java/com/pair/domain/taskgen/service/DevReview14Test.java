package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.dto.OutputTranslationDto;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 14차 검토 고치기: 사례 ID 접두어 맞춤, 글 되먹임, 번역 핵심 클래스 빈 응답, 빈 내용 껍데기 파일 */
class DevReview14Test {

    private static final List<String> API = List.of("추가: DeliverySettlement.record(String deliveryId, long amount): void", "기존: DeliverySettlement.total(String driver): long");

    private static CommandListDto list() {
        return new CommandListDto("DeliverySettlement", "delivery.DeliverySettlement", null, null, null, null, null, List.of(),
                List.of(new Command("REC", Kind.ACTION, List.of(ArgType.STRING, ArgType.INT), "record", Output.NONE),
                        new Command("TOTAL", Kind.QUERY, List.of(ArgType.STRING), "total", Output.INT)));
    }

    private static OutputCaseDto hidden(String name, String input) {
        return new OutputCaseDto(name, "", false, "", input, null);
    }

    @Test
    @DisplayName("shared, complaint: 사례 모델이 쓴 번호 꼴 ID 도 작성 단계가 받은 접두어로 맞추고 숫자는 살린다")
    void foreignPrefixIsRewrittenKeepingDigits() {
        String prefix = OutputIdService.prefixOf(list());
        List<OutputCaseDto> cases = List.of(hidden("required_1", "REC D-1042 100\nREC R-2185 200\nREC D-1042 300\nTOTAL 김하늘"),
                hidden("required_2", "REC CIV-3096 50\nREC " + prefix + "-4000 70\nTOTAL 김하늘"));
        List<OutputCaseDto> out = OutputIdService.filled(list(), API, cases);
        String[] first = out.getFirst().input().split("\n");
        assertThat(first[0]).isEqualTo("REC " + prefix + "-1042 100");
        assertThat(first[1]).isEqualTo("REC " + prefix + "-2185 200");
        assertThat(first[2]).isEqualTo("REC " + prefix + "-1042 300"); // 같은 값은 같은 번호
        assertThat(first[3]).isEqualTo("TOTAL 김하늘");
        String[] second = out.get(1).input().split("\n");
        assertThat(second[0]).isEqualTo("REC " + prefix + "-3096 50");
        assertThat(second[1]).isEqualTo("REC " + prefix + "-4000 70"); // 이미 같은 접두어면 그대로
    }

    @Test
    @DisplayName("바뀐 번호가 이미 쓰인 번호와 겹치면 다음 번호로 피한다")
    void rewrittenIdAvoidsCollision() {
        String prefix = OutputIdService.prefixOf(list());
        List<OutputCaseDto> cases = List.of(hidden("required_1", "REC " + prefix + "-1042 1\nREC D-1042 2\nTOTAL a"));
        String[] lines = OutputIdService.filled(list(), API, cases).getFirst().input().split("\n");
        assertThat(lines[0]).isEqualTo("REC " + prefix + "-1042 1");
        assertThat(lines[1]).matches("REC " + prefix + "-\\d{4} 2").isNotEqualTo(lines[0].replace(" 1", " 2"));
    }

    @Test
    @DisplayName("접두어를 맞춘 사례와 그 접두어로 쓴 글이면 ID 꼴 검사를 통과한다(14차 shared, print 회귀)")
    void idShapePassesAfterPrefixAlignment() {
        String prefix = OutputIdService.prefixOf(list());
        List<OutputCaseDto> cases = OutputIdService.filled(list(), API, List.of(hidden("required_1", "REC D-1042 100\nREC R-2185 200\nTOTAL a")));
        String text = "회의록: " + prefix + "-2031 건은 김하늘 기사가 처리했다.";
        assertThat(OutputQualityService.idShape(list(), API, cases, text).ok()).isTrue();
        assertThat(OutputQualityService.idShape(list(), API, cases, "회의록: 김하늘 기사가 처리했다.").ok()).isFalse();
    }

    @Test
    @DisplayName("글 되먹임에 ID 꼴 검사의 안내가 들어간다(기본 문구만 가지 않는다)")
    void writerFeedbackExplainsIdShape() {
        GenCheckResultDto failed = new GenCheckResultDto(OutputQualityService.ID_SHAPE_CHECK, false, "명령은 [AP-NNNN] 꼴 ID 를 받는데 업무 자료에는 그 꼴의 ID 가 없습니다");
        String feedback = TaskWritingService.writerFeedback(List.of(failed), "");
        assertThat(feedback).contains("접두어").contains("ID 를 빼지 않는다").doesNotContain("이 확인을 통과하도록 쓴다");
    }

    @Test
    @DisplayName("freight C++: 핵심 클래스 호출이 경로 한 글자에 내용이 빈 껍데기만 주면 빠진 것으로 본다")
    void stubCoreTranslationIsMissing() {
        List<FileDraft> core = List.of(new FileDraft("src/freight/FreightSettlement.java", "class FreightSettlement {}"), new FileDraft("src/freight/TransportFileReader.java", "class TransportFileReader {}"));
        List<FileDraft> solution = List.of(new FileDraft("src/freight/TransportFileReader.java", "class TransportFileReader { int fixed; }"));
        OutputTranslationDto stub = new OutputTranslationDto(List.of(new FileDraft("x", "")), List.of());
        List<String> missing = TranslationService.missingCore(core, solution, stub);
        assertThat(missing).contains("src/freight/FreightSettlement.java", "src/freight/TransportFileReader.java", "정답 src/freight/TransportFileReader.java");
        OutputTranslationDto ok = new OutputTranslationDto(List.of(new FileDraft("src/freight/freight_settlement.h", "class FreightSettlement {};")),
                List.of(new FileDraft("src/freight/transport_file_reader.cpp", "int x;")));
        assertThat(TranslationService.missingCore(core, solution, ok)).isEmpty(); // 클래스를 합치거나 나눈 정상 번역은 막지 않는다
        assertThat(TranslationService.missingCore(List.of(), List.of(), stub)).isEmpty();
    }

    @Test
    @DisplayName("library C++: 내용이 빈 껍데기 파일(unused)은 언어판에 저장하지 않는다. 빈 __init__.py 는 남긴다")
    void blankContentFilesAreNotSaved() {
        CommandListDto list = new CommandListDto("RentalLedger", "library.RentalLedger", null, "library/rental_ledger.h", null, null, null, List.of(),
                List.of(new Command("FEE", Kind.QUERY, List.of(ArgType.STRING), "lateFee", Output.INT)));
        DevDraftDto java = new DevDraftDto("t", "s", "c", "기능 구현", List.of("설명"), List.of("요구사항"), "a", List.of(), List.of(), List.of(), "보통",
                List.of(), List.of(), List.of(), "", List.of(), List.of(), List.of());
        OutputTranslationDto t = new OutputTranslationDto(List.of(new FileDraft("src/library/rental_ledger.h", "#pragma once\nclass RentalLedger {};\n"),
                new FileDraft("unused", ""), new FileDraft("src/library/__init__.py", "")), List.of());
        DevDraftDto out = TranslationService.assembleOutput(java, t, SourceLanguage.CPP, list, new OutputMainService());
        assertThat(out.files()).extracting(FileDraft::path).doesNotContain("unused").contains("src/library/rental_ledger.h", "src/library/__init__.py");
    }
}
