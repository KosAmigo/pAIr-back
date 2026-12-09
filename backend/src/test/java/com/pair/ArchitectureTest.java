package com.pair;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.context.BootstrapWith;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import com.pair.global.config.PackageRulesConfig;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/** 패키지 구조·클래스 이름 규칙 검사. 규칙은 PackageRulesConfig 한 곳에 있다. ./gradlew archTest 로 이것만 돌릴 수 있다 */
class ArchitectureTest {

    @Test
    @DisplayName("main 코드가 패키지 구조·이름 규칙을 지킨다")
    void packageRules() {
        assertThat(PackageRulesConfig.violations()).as("규칙을 어긴 클래스").isEmpty();
    }

    @Test
    @DisplayName("스프링 컨텍스트를 띄우는 테스트는 @Tag(\"slow\")가 있다 (로컬 build 는 slow 를 뺀다)")
    void springContextTestsAreSlow() throws Exception {
        Path root = Paths.get(ArchitectureTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> bad = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : (Iterable<Path>) files.filter(x -> x.toString().endsWith("Test.class"))::iterator) {
                String name = root.relativize(f).toString().replace('\\', '.').replace('/', '.').replaceAll("\\.class$", "");
                Class<?> c = Class.forName(name, false, ArchitectureTest.class.getClassLoader());
                if (startsSpringContext(c) && !hasSlowTag(c)) bad.add(name);
            }
        }
        assertThat(bad).as("스프링 컨텍스트를 띄우는데 @Tag(\"slow\")가 없는 테스트. 공통 베이스(ExamIntegrationTest, BearerIntegrationTest)를 상속하거나 클래스에 @Tag(\"slow\")를 붙이세요")
                .isEmpty();
    }

    /** 서버마다 따로 돌아야 하거나, 여러 대가 같이 돌아도 안전한 주기 작업. 여기 없는 @Scheduled 는 @SchedulerLock 이 있어야 한다 */
    private static final Set<String> PER_SERVER_JOBS = Set.of(
            "com.pair.domain.exam.service.ProctorRelayService#checkStale",       // 이 서버 메모리의 감독 연결 정리
            "com.pair.domain.exam.service.StreamRecorderService#flushIdle",      // 이 서버가 받은 사진 구간
            "com.pair.domain.exam.service.VisionHealthService#probe",            // 이 서버가 들고 있는 추론 서버 상태
            "com.pair.domain.exam.service.VisionRelayService#sweep",             // 이 서버 메모리의 추론 연결 정리
            "com.pair.domain.monitoring.service.MonitoringService#sampleOnScheduler", // 이 서버 프로세스의 지표 기록(메모리)
            "com.pair.domain.scoring.service.ScoringBatchService#tick",          // 작업마다 행 잠금(advanceLocked)
            "com.pair.domain.taskgen.service.BatchCallService#scheduled",        // 이 서버의 배치 창구
            "com.pair.domain.taskgen.service.TaskGenJobService#tick",            // 서버마다 도는 과제 생성 워커
            "com.pair.domain.taskgen.service.TaskGenJobService#heartbeat",       // 이 서버가 돌리는 작업의 생존 신호
            "com.pair.infra.ai.StubInferenceClient#pushStates");                 // 이 서버 메모리의 가짜 추론 세션

    @Test
    @DisplayName("@Scheduled 작업은 @SchedulerLock 이 있다 (블루그린 배포 중 두 서버가 같이 돌지 않게)")
    void scheduledJobsAreLocked() throws Exception {
        Path root = Paths.get(PackageRulesConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> bad = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : (Iterable<Path>) files.filter(x -> x.toString().endsWith(".class") && !x.toString().contains("$"))::iterator) {
                String name = root.relativize(f).toString().replace('\\', '.').replace('/', '.').replaceAll("\\.class$", "");
                Class<?> c = Class.forName(name, false, ArchitectureTest.class.getClassLoader());
                for (Method m : c.getDeclaredMethods()) {
                    if (!m.isAnnotationPresent(Scheduled.class)) continue;
                    String job = name + "#" + m.getName();
                    seen.add(job);
                    if (!m.isAnnotationPresent(SchedulerLock.class) && !PER_SERVER_JOBS.contains(job)) bad.add(job);
                }
            }
        }
        assertThat(bad).as("잠금 없는 주기 작업. @SchedulerLock(name = ..., lockAtLeastFor = 주기보다 조금 짧게)을 붙이거나, "
                + "서버마다 돌아야 하면 ArchitectureTest.PER_SERVER_JOBS 에 이유와 함께 넣으세요").isEmpty();
        assertThat(seen).as("PER_SERVER_JOBS 에 없어진 작업이 남아 있다").containsAll(PER_SERVER_JOBS);
    }

    @Test
    @DisplayName("@SchedulerLock 이름은 겹치지 않는다 (겹치면 서로 다른 작업이 같은 잠금을 두고 다툰다)")
    void schedulerLockNamesAreUnique() throws Exception {
        Path root = Paths.get(PackageRulesConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> names = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : (Iterable<Path>) files.filter(x -> x.toString().endsWith(".class") && !x.toString().contains("$"))::iterator) {
                String name = root.relativize(f).toString().replace('\\', '.').replace('/', '.').replaceAll("\\.class$", "");
                for (Method m : Class.forName(name, false, ArchitectureTest.class.getClassLoader()).getDeclaredMethods()) {
                    SchedulerLock lock = m.getAnnotation(SchedulerLock.class);
                    if (lock != null) names.add(lock.name());
                }
            }
        }
        assertThat(names).as("@SchedulerLock 이름").isNotEmpty().doesNotHaveDuplicates();
    }

    private static boolean startsSpringContext(Class<?> c) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            if (AnnotatedElementUtils.hasAnnotation(k, BootstrapWith.class)) return true;
            ExtendWith ew = AnnotatedElementUtils.findMergedAnnotation(k, ExtendWith.class);
            if (ew != null && List.of(ew.value()).contains(SpringExtension.class)) return true;
        }
        return false;
    }

    private static boolean hasSlowTag(Class<?> c) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            if (AnnotatedElementUtils.getMergedRepeatableAnnotations(k, Tag.class).stream().anyMatch(t -> "slow".equals(t.value()))) return true;
        }
        @SuppressWarnings("DataFlowIssue")
        Class<?> outer = c.getEnclosingClass();
        return outer != null && hasSlowTag(outer);
    }
}
