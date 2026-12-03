package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 채점 맡기기가 트랜잭션 커밋 뒤에 일어나는지 (회차 종료처럼 긴 트랜잭션 안에서 부를 때) */
class ScoringAfterCommitTest {

    private final List<String> calls = new ArrayList<>();

    @AfterEach
    void clear() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    @DisplayName("트랜잭션이 없으면 바로 맡긴다")
    void runsNowWithoutTransaction() {
        ScoringService.runAfterCommit(() -> calls.add("after"), () -> calls.add("now"));
        assertThat(calls).containsExactly("now");
    }

    @Test
    @DisplayName("트랜잭션 안에서는 커밋 전에 맡기지 않고, 커밋 뒤에 맡긴다")
    void waitsForCommit() {
        TransactionSynchronizationManager.initSynchronization();
        ScoringService.runAfterCommit(() -> calls.add("after"), () -> calls.add("now"));
        assertThat(calls).isEmpty();

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(calls).containsExactly("after");
    }

    @Test
    @DisplayName("롤백되면 맡기지 않는다")
    void skipsOnRollback() {
        TransactionSynchronizationManager.initSynchronization();
        ScoringService.runAfterCommit(() -> calls.add("after"), () -> calls.add("now"));

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        assertThat(calls).isEmpty();
    }
}
