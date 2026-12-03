package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 번역본이 그 언어다운지 보는 경고 검사(오탐이 적은 규칙만) */
class LanguageStyleServiceTest {

    private static DevDraftDto draft(FileDraft... files) {
        return new DevDraftDto("t", "s", "c", "k", List.of("d"), List.of("r"), "a", List.of(files), List.of(), List.of(), "MEDIUM", List.of(), List.of(),
                List.of(), "", List.of(), List.of(), List.of());
    }

    private static final DevDraftDto JAVA = draft(new FileDraft("src/shop/Order.java", "package shop;\npublic record Order(long amount) {}\n"));

    @Test
    void goodPythonPasses() {
        var py = draft(new FileDraft("src/shop/order.py", "from dataclasses import dataclass\n\n@dataclass(frozen=True)\nclass Order:\n    amount: int\n\ndef total_price(items: list[int]) -> int:\n    item_sum = sum(items)  # getTotal 같은 말은 주석이라 무시\n    return item_sum\n"));
        var r = LanguageStyleService.check(JAVA, py);
        assertThat(r.ok()).as(r.detail()).isTrue();
    }

    @Test
    void javaStylePythonIsWarned() {
        var py = draft(new FileDraft("src/shop/order.py", "class Order:\n    def getAmount(self):\n        return 1\n    def get_total(self):\n        return 2\n\ndef totalPrice(items: List<int>):\n    itemSum = 0\n    return itemSum\n"));
        var r = LanguageStyleService.check(JAVA, py);
        assertThat(r.ok()).isFalse();
        assertThat(r.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.needsRegeneration()).isFalse();
        assertThat(r.detail()).contains("getAmount").contains("get_total").contains("itemSum").contains("List<").contains("dataclass");
    }

    @Test
    void stdQualifiedCallOfNameSharedWithMemberIsAllowed() {
        var h = new FileDraft("src/shop/index.h", "#pragma once\n#include <string>\nclass Index { public: void remove(const std::string& k); };\n");
        var allowed = draft(h, new FileDraft("src/shop/index.cpp", "#include \"shop/index.h\"\n#include <algorithm>\nusing namespace std;\nvoid Index::remove(const string& k) { auto it = std::remove(v.begin(), v.end(), k); }\n"));
        assertThat(LanguageStyleService.check(JAVA, allowed).ok()).isTrue();
        var other = draft(h, new FileDraft("src/shop/index.cpp", "#include \"shop/index.h\"\nusing namespace std;\nvoid Index::remove(const string& k) { std::vector<int> x; }\n"));
        var r = LanguageStyleService.check(JAVA, other);
        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("std::");
    }

    @Test
    void goodCppPasses() {
        var cpp = draft(new FileDraft("src/shop/order.h", "#pragma once\n#include <map>\n#include <string>\nstruct Order { long long amount; };\nlong long total(const std::map<std::string, long long>& prices, const std::string& name, long long n);\n"),
                new FileDraft("src/shop/order.cpp", "#include \"shop/order.h\"\nusing namespace std;\nlong long total(const map<string, long long>& prices, const string& name, long long n) { return prices.at(name) * n; }\nstatic void f() { for (const auto& p : prices) {} }  // new delete in comment\nstruct S { S(const S&) = delete; };\n"));
        var r = LanguageStyleService.check(JAVA, cpp);
        assertThat(r.ok()).as(r.detail()).isTrue();
    }

    @Test
    void stdQualifiedCppBodyAndUsingInHeaderAreWarned() {
        var cpp = draft(new FileDraft("src/shop/order.h", "#pragma once\n#include <string>\nusing namespace std;\nstd::string label();\n"),
                new FileDraft("src/shop/order.cpp", "#include \"shop/order.h\"\nstd::string label() { return std::string(\"a\"); }\n"));
        var r = LanguageStyleService.check(JAVA, cpp);
        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("order.h: 헤더에는 using namespace").contains("order.cpp: .cpp 는 include 아래에 using namespace std;");
    }

    @Test
    void cppWithoutUsingNamespaceStdIsWarned() {
        var cpp = draft(new FileDraft("src/shop/order.cpp", "#include \"shop/order.h\"\nstring label() { return \"a\"; }\n"));
        var r = LanguageStyleService.check(JAVA, cpp);
        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("using namespace std; 한 줄을 둡니다");
    }

    @Test
    void javaStyleCppIsWarned() {
        var cpp = draft(new FileDraft("src/shop/order.cpp", "long long total(std::map<std::string, long long> prices, std::vector<int> v) {\n  int* p = new int(3);\n  delete p;\n  return order.getAmount();\n}\n"));
        var r = LanguageStyleService.check(JAVA, cpp);
        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("const&").contains("new").contains("delete").contains("getAmount");
    }
}
