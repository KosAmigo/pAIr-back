package com.pair.domain.taskgen.service;

import com.pair.global.config.TaskGenProperties;
import com.pair.global.error.BadRequestException;
import java.util.function.DoubleSupplier;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 과제 생성 작업을 동시에 몇 개까지 집을지 정한다.
 * 새 작업을 집으려면 (a) 돌고 있는 수가 최대치(pair.taskgen.max-concurrent, 관리자가 API 로 재시작 없이 바꿀 수 있음) 미만이고
 * (b) JVM 힙 여유가 pair.taskgen.min-free-heap-ratio 이상이어야 한다. 한 tick 에 집는 수는 pair.taskgen.max-pick-per-tick 까지.
 * 최대치를 API 로 바꾼 값은 메모리에만 있어 재시작하면 설정값으로 돌아간다.
 */
@Component
@Slf4j
public class TaskGenCapacityService {

    static final int MAX_LIMIT = 200;

    private volatile int max;
    private final double minFreeHeapRatio;
    private final int maxPickPerTick;
    private final DoubleSupplier freeHeapRatio;
    private volatile boolean heapLow;

    @Autowired
    public TaskGenCapacityService(TaskGenProperties props, @Value("${pair.taskgen.min-free-heap-ratio:0.25}") double minFreeHeapRatio,
            @Value("${pair.taskgen.max-pick-per-tick:2}") int maxPickPerTick) {
        this(props.maxConcurrent(), minFreeHeapRatio, maxPickPerTick, TaskGenCapacityService::jvmFreeHeapRatio);
    }

    /** 힙 측정을 직접 끼운다(테스트용: 실제 메모리에 기대지 않는다) */
    public TaskGenCapacityService(int max, double minFreeHeapRatio, int maxPickPerTick, DoubleSupplier freeHeapRatio) {
        this.max = max;
        this.minFreeHeapRatio = Math.clamp(minFreeHeapRatio, 0.0, 1.0);
        this.maxPickPerTick = Math.max(1, maxPickPerTick);
        this.freeHeapRatio = freeHeapRatio;
    }

    /** JVM 이 쓸 수 있는 최대 힙 중 비어 있는 비율(0~1). 아직 확보하지 않은 힙도 여유로 센다 */
    static double jvmFreeHeapRatio() {
        Runtime rt = Runtime.getRuntime();
        long limit = rt.maxMemory();
        long used = rt.totalMemory() - rt.freeMemory();
        return Math.clamp((double) (limit - used) / limit, 0.0, 1.0);
    }

    public int max() {
        return max;
    }

    /** 최대치를 바꾼다(1~200). 범위 밖이면 IllegalArgumentException(400) */
    public void setMax(int value) {
        if (value < 1 || value > MAX_LIMIT) throw new BadRequestException("max 는 1 이상 " + MAX_LIMIT + " 이하여야 합니다.");
        this.max = value;
        log.info("과제 생성 동시 상한을 {}개로 바꿨습니다", value);
    }

    public double minFreeHeapRatio() {
        return minFreeHeapRatio;
    }

    public int maxPickPerTick() {
        return maxPickPerTick;
    }

    /** 지금 힙 여유 비율(0~1) */
    public double freeHeapRatio() {
        return freeHeapRatio.getAsDouble();
    }

    /** 지금 running 개가 돌고 있을 때 하나 더 집어도 되는가: 최대치 미만이고 힙 여유가 기준 이상. 힙 부족 상태가 바뀔 때만 warn */
    public boolean mayPickOne(long running) {
        if (running >= max) return false;
        double free = freeHeapRatio.getAsDouble();
        boolean low = free < minFreeHeapRatio;
        if (low != heapLow) {
            heapLow = low;
            if (low) log.warn("힙 여유 {}%가 기준 {}% 미만이라 새 생성 작업을 집지 않습니다", Math.round(free * 100), Math.round(minFreeHeapRatio * 100));
            else log.info("힙 여유가 회복되어 새 생성 작업을 다시 집습니다({}%)", Math.round(free * 100));
        }
        return !low;
    }
}
