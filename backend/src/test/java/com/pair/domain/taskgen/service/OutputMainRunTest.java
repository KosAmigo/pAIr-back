package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import com.pair.global.config.PairProperties;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.OutputCases;
import com.pair.infra.sandbox.SandboxRunner;

/** 같은 명령 목록으로 만든 세 언어 Main 이 같은 입력에서 같은 출력을 내는지, Docker 샌드박스(pair-sandbox 이미지)에서 실제로 돌린다. */
@Tag("slow")
@EnabledIf("com.pair.infra.sandbox.SandboxRunnerTest#dockerReady")
class OutputMainRunTest {

    private static final String INPUT = """
            # 주석 줄은 무시한다

            ADD apple 1200
            ADD "green tea" 3000
              ADD   bad    -1
            ADD "unclosed 5
            TOTAL
            NAMES
            HAS "green tea"
            HAS kiwi
            LABEL "a  b"
            MONTH 2026-03-15
            MONTH 2026-02-30
            MONTH 2026-3-15
            HOUR 2026-03-15T17:45
            HOUR 2026-03-15T24:00
            LAST
            FLAG true
            FLAG yes
            TOTAL 1
            ADD apple
            ADD apple 12x
            ADD apple 99999999999999999999
            FOO
            """;

    private static final String EXPECTED = """
            ERROR
            ERROR
            4300
            apple,green tea
            true
            false
            a  b
            3
            ERROR
            ERROR
            17
            ERROR
            -
            true
            ERROR
            ERROR
            ERROR
            ERROR
            ERROR
            ERROR
            """;

    private static final String JAVA_SHOP = """
            package shop;

            import java.time.LocalDate;
            import java.time.LocalDateTime;
            import java.util.ArrayList;
            import java.util.List;

            public class Shop {
                private final long fee;
                private final List<String> names = new ArrayList<>();
                private long sum;

                public Shop(long fee) { this.fee = fee; }
                public void add(String name, long price) {
                    if (price < 0 || names.contains(name)) throw new IllegalArgumentException("bad");
                    names.add(name);
                    sum += price;
                }
                public long total() { return fee + sum; }
                public List<String> names() { return names; }
                public boolean has(String name) { return names.contains(name); }
                public String label(String name) { return name; }
                public int monthOf(LocalDate d) { return d.getMonthValue(); }
                public int hourOf(LocalDateTime d) { return d.getHour(); }
                public String lastName() { return names.getLast(); }
                public boolean flag(boolean b) { return b; }
            }
            """;

    private static final String PY_SHOP = """
            class Shop:
                def __init__(self, fee):
                    self.fee = fee
                    self._names = []
                    self.sum = 0

                def add(self, name, price):
                    if price < 0 or name in self._names:
                        raise ValueError('bad')
                    self._names.append(name)
                    self.sum += price

                def total(self):
                    return self.fee + self.sum

                def names(self):
                    return self._names

                def has(self, name):
                    return name in self._names

                def label(self, name):
                    return name

                def month_of(self, d):
                    return d.month

                def hour_of(self, d):
                    return d.hour

                def last_name(self):
                    return self._names[-1]

                def flag(self, b):
                    return b
            """;

    private static final String CPP_DATE = """
            #pragma once
            struct Date { int y; int m; int d; };
            struct DateTime { int y; int m; int d; int h; int min; };
            """;

    private static final String CPP_SHOP = """
            #pragma once
            #include <algorithm>
            #include <stdexcept>
            #include <string>
            #include <vector>
            #include "shop/date.h"

            class Shop {
            public:
                explicit Shop(long long fee) : fee_(fee) {}
                void add(const std::string& name, long long price) {
                    if (price < 0 || has(name)) throw std::invalid_argument("bad");
                    names_.push_back(name);
                    sum_ += price;
                }
                long long total() const { return fee_ + sum_; }
                std::vector<std::string> names() const { return names_; }
                bool has(const std::string& name) const { return std::find(names_.begin(), names_.end(), name) != names_.end(); }
                std::string label(const std::string& name) const { return name; }
                int monthOf(const Date& d) const { return d.m; }
                int hourOf(const DateTime& d) const { return d.h; }
                std::string lastName() const { return names_.back(); }
                bool flag(bool b) const { return b; }
            private:
                long long fee_;
                long long sum_ = 0;
                std::vector<std::string> names_;
            };
            """;

    private final CodeRunner runner = new SandboxRunner(new PairProperties(null, null, null, null, new PairProperties.Run(120), null, null));
    private final OutputMainService service = new OutputMainService();

    private void expectSameOutput(Map<String, String> files) {
        Map<String, String> sent = new HashMap<>(files);
        sent.put("cases/sample_1.in", INPUT);
        Map<String, String> graded = Map.of("cases/sample_1.in", INPUT, "cases/sample_1.out", EXPECTED);
        var result = OutputCases.judge(runner.run(sent), graded, sent, true);
        result.lines().forEach(System.out::println);
        assertThat(result.compiled()).isTrue();
        assertThat(result.passed()).isEqualTo(1);
        assertThat(result.failed()).isZero();
    }

    @Test
    void Java_Main_이_기대_출력과_같다() {
        expectSameOutput(Map.of("src/Main.java", service.javaMain(OutputMainServiceTest.shop()), "src/shop/Shop.java", JAVA_SHOP));
    }

    @Test
    void Python_Main_이_기대_출력과_같다() {
        expectSameOutput(Map.of("src/main.py", service.pythonMain(OutputMainServiceTest.shop()), "src/shop/shop.py", PY_SHOP));
    }

    @Test
    void Cpp_Main_이_기대_출력과_같다() {
        expectSameOutput(Map.of("src/main.cpp", service.cppMain(OutputMainServiceTest.shop()),
                "src/shop/shop.h", CPP_SHOP, "src/shop/date.h", CPP_DATE));
    }
}
