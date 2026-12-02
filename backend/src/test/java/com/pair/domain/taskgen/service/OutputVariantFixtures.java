package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.DevDraftDto.AltSolution;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.DevDraftDto.WrongFix;
import com.pair.domain.taskgen.dto.OutputTranslationDto;
import java.util.List;

/**
 * 출력 비교형 과제(OutputTaskFixtures, 주문 적립금)의 Python·C++ 번역 답. 실제 샌드박스에서 돌릴 수 있는 코드이고,
 * 가짜 실행기가 알아보는 표지(상품별 버림 "/ 10 * 10", 합계 버림 "/ 1000 * 10", 결제액 "total() - used")를 Java 와 같은 곳에 둔다
 */
final class OutputVariantFixtures {

    private OutputVariantFixtures() {}

    static final String PY_CHECKOUT = """
            from order.reward_policy import RewardPolicy


            class OrderCheckout:
                def __init__(self):
                    self._items = []
                    self._policy = RewardPolicy()

                def add_item(self, name, price, quantity):
                    if price < 0 or quantity <= 0:
                        raise ValueError(name)
                    self._items.append((price, quantity))

                def points(self):
                    return self._policy.points_for(self._items)

                def payable(self, used_points):
                    raise NotImplementedError("TODO")

                def total(self):
                    return sum(price * quantity for price, quantity in self._items)
            """;

    static final String PY_CHECKOUT_FIXED = PY_CHECKOUT.replace("raise NotImplementedError(\"TODO\")", "return self.total() - used_points");

    static final String PY_POLICY = """
            class RewardPolicy:
                def points_for(self, items):
                    total = sum(price * quantity for price, quantity in items)
                    return (total + 50) // 100
            """;

    static final String PY_POLICY_FIXED = """
            class RewardPolicy:
                def points_for(self, items):
                    return sum(price * quantity // 100 // 10 * 10 for price, quantity in items)
            """;

    static final String PY_POLICY_TOTAL_FLOOR = PY_POLICY.replace("return (total + 50) // 100", "return total // 1000 * 10");

    static OutputTranslationDto python() {
        return python(PY_POLICY_FIXED);
    }

    /** 정답의 RewardPolicy 만 바꾼 번역(정답이 Java 와 다른 출력을 내는 번역을 만들 때) */
    static OutputTranslationDto python(String solvedPolicy) {
        List<FileDraft> solution = List.of(new FileDraft("src/order/order_checkout.py", PY_CHECKOUT_FIXED), new FileDraft("src/order/reward_policy.py", solvedPolicy));
        return new OutputTranslationDto(
                List.of(new FileDraft("src/order/order_checkout.py", PY_CHECKOUT), new FileDraft("src/order/reward_policy.py", PY_POLICY)),
                solution,
                List.of(new AltSolution("x", solution)),
                List.of(new WrongFix("x", List.of(new FileDraft("src/order/order_checkout.py", PY_CHECKOUT_FIXED))),
                        new WrongFix("x", List.of(new FileDraft("src/order/order_checkout.py", PY_CHECKOUT_FIXED), new FileDraft("src/order/reward_policy.py", PY_POLICY_TOTAL_FLOOR)))));
    }

    static final String CPP_POLICY_H = """
            #pragma once
            #include <utility>
            #include <vector>

            class RewardPolicy {
            public:
                long long pointsFor(const std::vector<std::pair<long long, long long>>& items) const;
            };
            """;

    static final String CPP_POLICY = """
            #include "order/reward_policy.h"

            long long RewardPolicy::pointsFor(const std::vector<std::pair<long long, long long>>& items) const {
                long long total = 0;
                for (const auto& item : items) total += item.first * item.second;
                return (total + 50) / 100;
            }
            """;

    static final String CPP_POLICY_FIXED = """
            #include "order/reward_policy.h"

            long long RewardPolicy::pointsFor(const std::vector<std::pair<long long, long long>>& items) const {
                long long points = 0;
                for (const auto& item : items) points += item.first * item.second / 100 / 10 * 10;
                return points;
            }
            """;

    static final String CPP_POLICY_TOTAL_FLOOR = CPP_POLICY.replace("return (total + 50) / 100;", "return total / 1000 * 10;");

    static final String CPP_CHECKOUT_H = """
            #pragma once
            #include <string>
            #include <utility>
            #include <vector>
            #include "order/reward_policy.h"

            class OrderCheckout {
            public:
                void addItem(const std::string& name, long long price, long long quantity);
                long long points() const;
                long long payable(long long usedPoints) const;
                long long total() const;

            private:
                std::vector<std::pair<long long, long long>> items;
                RewardPolicy policy;
            };
            """;

    static final String CPP_CHECKOUT = """
            #include "order/order_checkout.h"
            #include <stdexcept>

            void OrderCheckout::addItem(const std::string& name, long long price, long long quantity) {
                if (price < 0 || quantity <= 0) throw std::invalid_argument(name);
                items.emplace_back(price, quantity);
            }

            long long OrderCheckout::points() const {
                return policy.pointsFor(items);
            }

            long long OrderCheckout::payable(long long usedPoints) const {
                (void) usedPoints;
                throw std::logic_error("TODO");
            }

            long long OrderCheckout::total() const {
                long long sum = 0;
                for (const auto& item : items) sum += item.first * item.second;
                return sum;
            }
            """;

    static final String CPP_CHECKOUT_FIXED = CPP_CHECKOUT.replace("    (void) usedPoints;\n    throw std::logic_error(\"TODO\");", "    return total() - usedPoints;");

    static OutputTranslationDto cpp() {
        List<FileDraft> solution = List.of(new FileDraft("src/order/order_checkout.cpp", CPP_CHECKOUT_FIXED), new FileDraft("src/order/reward_policy.cpp", CPP_POLICY_FIXED));
        return new OutputTranslationDto(
                List.of(new FileDraft("src/order/order_checkout.h", CPP_CHECKOUT_H), new FileDraft("src/order/order_checkout.cpp", CPP_CHECKOUT),
                        new FileDraft("src/order/reward_policy.h", CPP_POLICY_H), new FileDraft("src/order/reward_policy.cpp", CPP_POLICY)),
                solution,
                List.of(new AltSolution("x", solution)),
                List.of(new WrongFix("x", List.of(new FileDraft("src/order/order_checkout.cpp", CPP_CHECKOUT_FIXED))),
                        new WrongFix("x", List.of(new FileDraft("src/order/order_checkout.cpp", CPP_CHECKOUT_FIXED), new FileDraft("src/order/reward_policy.cpp", CPP_POLICY_TOTAL_FLOOR)))));
    }
}
