package com.pair.domain.attempt.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

class EditProposalServiceTest {

    static final String REPLY = """
            잠금 순서를 정렬하세요.

            ```edit path=src/shop/OrderService.java
            <<<<<<< SEARCH
                for (Item i : items) {
                    lock(i);
                }
            =======
                for (Item i : sorted(items)) {
                    lock(i);
                }
            >>>>>>> REPLACE
            ```

            테스트도 추가합니다.

            ```edit path=test/shop/NewTest.java
            <<<<<<< SEARCH
            =======
            class NewTest {}
            >>>>>>> REPLACE
            ```
            """;

    @Test
    void parse_findsBlocksInOrder() {
        List<EditProposalService.Proposal> ps = EditProposalService.parse(REPLY);
        assertEquals(2, ps.size());
        assertEquals("src/shop/OrderService.java", ps.get(0).path());
        assertEquals(1, ps.get(0).hunks().size());
        assertTrue(ps.get(1).newFile());
        assertEquals("class NewTest {}", ps.get(1).hunks().getFirst().replace());
    }

    @Test
    void parse_acceptsNestedCodeFenceInReplace() {
        String reply = "```edit path=기획안.md\n<<<<<<< SEARCH\n## 리스크\n=======\n## 리스크\n\n```\n코드\n```\n>>>>>>> REPLACE\n```\n끝";
        var ps = EditProposalService.parse(reply);
        assertEquals(1, ps.size());
        assertTrue(ps.getFirst().hunks().getFirst().replace().contains("```\n코드\n```"));
    }

    @Test
    void parse_acceptsMissingClosingFence_butNotUnclosedBrokenBlock() {
        var ps = EditProposalService.parse("```edit path=a.md\n<<<<<<< SEARCH\nx\n=======\ny\n>>>>>>> REPLACE\n");
        assertEquals(1, ps.size());
        assertEquals("a.md", ps.getFirst().path());
        assertTrue(EditProposalService.parse("```edit path=a.md\n<<<<<<< SEARCH\nx\n=====").isEmpty());
    }

    @Test
    void parse_acceptsSpaceInPath() {
        var ps = EditProposalService.parse("```edit path=의사결정 메모.md\n<<<<<<< SEARCH\n| a |\n=======\n| b |\n>>>>>>> REPLACE\n```");
        assertEquals(1, ps.size());
        assertEquals("의사결정 메모.md", ps.getFirst().path());
    }

    @Test
    void apply_replacesExactAndKeepsCrlf() {
        var p = EditProposalService.parse(REPLY).getFirst();
        String file = "class A {\r\n    for (Item i : items) {\r\n        lock(i);\r\n    }\r\n}\r\n";
        String out = EditProposalService.apply(p, file).orElseThrow();
        assertTrue(out.contains("sorted(items)"));
        assertTrue(out.contains("\r\n"));
    }

    @Test
    void apply_ignoresTrailingSpaces_andFailsWhenMissing() {
        var p = EditProposalService.parse(REPLY).getFirst();
        String file = "    for (Item i : items) {   \n        lock(i);\n    }\n";
        assertTrue(EditProposalService.apply(p, file).orElseThrow().contains("sorted"));
        assertTrue(EditProposalService.apply(p, "nothing here").isEmpty());
    }

    @Test
    void newFile_onlyWhenAbsent() {
        var p = EditProposalService.parse(REPLY).get(1);
        assertEquals("class NewTest {}", EditProposalService.apply(p, null).orElseThrow());
        assertTrue(EditProposalService.apply(p, "class Old {}").isEmpty());
    }

    @Test
    void decisions_applyWinsOverEarlierReject() throws Exception {
        JsonMapper m = JsonMapper.builder().findAndAddModules().disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
        List<JsonNode> ev = List.of(
                m.readTree("{\"type\":\"aiEdit\",\"turn\":2,\"index\":0,\"action\":\"reject\"}"),
                m.readTree("{\"type\":\"aiEdit\",\"turn\":2,\"index\":0,\"action\":\"apply\"}"),
                m.readTree("{\"type\":\"aiEdit\",\"turn\":4,\"index\":1,\"action\":\"reject\"}"));
        var d = AttemptService.decisions(ev);
        assertEquals("APPLIED", d.get("2:0"));
        assertEquals("REJECTED", d.get("4:1"));
    }
}
