package com.pair.infra.ai;

import java.util.Map;

import org.springframework.stereotype.Component;

import com.pair.global.config.PairProperties;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

/**
 * 설정의 모델 단가표(pair.pricing, $/1M 토큰)를 지표 pair_ai_price_usd_per_million_tokens{model,direction} 로 낸다.
 * Grafana 가 pair_ai_tokens_total 에 이 값을 곱해 달러로 센다: 단가를 대시보드에 따로 적지 않고 application.yml 한 곳에서 관리한다.
 * model 은 pair_ai_tokens_total 의 model 라벨과 같은 이름이어야 하고, direction 은 in(입력)·out(출력)이다.
 * 가격을 바꾸면 서버를 다시 띄울 때 반영된다. 블루그린 두 색이 같은 값을 내므로 Grafana 쪽에서는 max 로 묶는다.
 */
@Component
public class AiPriceMetrics implements MeterBinder {
    static final String NAME = "pair_ai_price_usd_per_million_tokens";

    private final Map<String, PairProperties.Price> pricing;

    public AiPriceMetrics(PairProperties props) {
        this.pricing = props.pricing() == null ? Map.of() : props.pricing();
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        pricing.forEach((model, price) -> {
            gauge(registry, model, "in", price.input());
            gauge(registry, model, "out", price.output());
        });
    }

    private static void gauge(MeterRegistry registry, String model, String direction, double usdPerMillion) {
        Gauge.builder(NAME, () -> usdPerMillion)
                .description("모델 단가($/1M 토큰). pair_ai_tokens_total 에 곱해 달러로 센다")
                .tag("model", model)
                .tag("direction", direction)
                .register(registry);
    }
}
