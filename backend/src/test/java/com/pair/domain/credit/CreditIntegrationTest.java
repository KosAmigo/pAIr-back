package com.pair.domain.credit;

import com.pair.global.config.BearerIntegrationTest;

import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.credit.entity.CreditLedger;
import com.pair.domain.credit.repository.CreditLedgerRepository;
import com.pair.domain.credit.service.CreditChatHoldCleanupService;
import com.pair.domain.credit.service.CreditService;
import com.pair.domain.credit.exception.InsufficientCreditException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.pair.infra.ai.AiUnavailableException;
import com.pair.infra.ai.AssistantClient;
import com.pair.domain.attempt.service.AttemptService;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.attempt.service.CheckpointService;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.TestTasks;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.auth.AuthTestSupport;

class CreditIntegrationTest extends BearerIntegrationTest {
    @Autowired AuthService auth;
    @Autowired AuthAccountRepository accounts;
    @Autowired CreditService credits;
    @Autowired CreditLedgerRepository ledger;
    @Autowired AttemptService attempts;
    @Autowired AttemptRegistryService registry;
    @Autowired AttemptStateRepository store;
    @Autowired CheckpointService checkpoints;
    @Autowired TaskRepository tasks;
    @Autowired MockMvc mvc;
    @Autowired org.springframework.transaction.PlatformTransactionManager txManager;

    @BeforeEach
    void seed() {
        TestTasks.seed(tasks);
    }

    private AuthResponse signup() {
        return AuthTestSupport.signup(auth, mail, "Test", UUID.randomUUID() + "@example.com");
    }

    @Test
    void signupStartAndSuccessfulChatHaveLedgerEntries() throws Exception {
        var user = signup();
        long userId = user.user().id();
        assertThat(credits.balance(userId)).isEqualTo(300);
        mvc.perform(get("/api/credits").header("Authorization", "Bearer " + user.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(300)).andExpect(jsonPath("$.unlimited").value(false));
        String id = attempts.startSelf(TestTasks.SELF_DEV, userId).id();
        assertThat(credits.balance(userId)).isEqualTo(200);
        CreditLedger start = ledger.findFirstByUserIdOrderByIdDesc(userId).orElseThrow();
        assertThat(start.getReason()).isEqualTo("ATTEMPT_START");
        assertThat(start.getAttemptId()).isEqualTo(Long.valueOf(id));
        when(assistant.send(any())).thenReturn(new AssistantClient.Reply("answer", "test", 10, 20, 0, "stop", 1));
        mvc.perform(post("/api/attempts/{id}/chat", id)
                        .header("Authorization", "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
                .andExpect(status().isOk());
        assertThat(credits.balance(userId)).isEqualTo(195);
        CreditLedger chat = ledger.findFirstByUserIdOrderByIdDesc(userId).orElseThrow();
        assertThat(chat.getReason()).isEqualTo("CHAT_TURN");
        assertThat(chat.getAmount()).isEqualTo(-5);
        assertThat(chat.getTurnId()).isNotNull();
        assertThat(store.turns(id)).hasSize(2);
        assertThat(checkpoints.list(id)).extracting(CheckpointService.View::turnNo).containsExactly(1);
    }

    @Test
    void purchaseAndLedgerEndpointsRequireOwnerAndExposeHistory() throws Exception {
        var user = signup();
        var other = signup();
        mvc.perform(get("/api/credits/products")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/credits/products").header("Authorization", "Bearer " + user.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].credits").value(1000))
                .andExpect(jsonPath("$[0].amountKrw").value(4990));
        var response = mvc.perform(post("/api/credits/purchases")
                        .header("Authorization", "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"credits\":1000}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("READY"))
                .andReturn().getResponse().getContentAsString();
        String orderId = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response).path("orderId").asText();
        mvc.perform(post("/api/credits/purchases/{id}/cancel", orderId)
                        .header("Authorization", "Bearer " + other.token()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/credits/purchases/{id}/cancel", orderId)
                        .header("Authorization", "Bearer " + user.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));
        mvc.perform(get("/api/credits/purchases").header("Authorization", "Bearer " + user.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].orderId").value(orderId));
        mvc.perform(get("/api/credits/ledger").header("Authorization", "Bearer " + user.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].reason").value("SIGNUP"));
    }

    @Test
    void failedOrUnauthorizedChatDoesNotCharge() throws Exception {
        var user = signup();
        var other = signup();
        String id = attempts.startSelf(TestTasks.SELF_DEV, user.user().id()).id();
        mvc.perform(post("/api/attempts/{id}/chat", id)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/attempts/{id}/chat/stream", id)
                        .header("Authorization", "Bearer " + other.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
                .andExpect(status().isForbidden());
        verify(assistant, never()).send(any());
        when(assistant.send(any())).thenThrow(new AiUnavailableException("failure"));
        assertThatThrownBy(() -> attempts.chat(id, "hello")).isInstanceOf(AiUnavailableException.class);
        assertThat(credits.balance(user.user().id())).isEqualTo(200);
        assertThat(store.turns(id)).isEmpty();
        assertThat(checkpoints.list(id)).isEmpty();
    }

    @Test
    void emptyReplyKeepsFailureEventWithoutCharge() {
        var user = signup();
        String id = attempts.startSelf(TestTasks.SELF_DEV, user.user().id()).id();
        when(assistant.send(any())).thenReturn(new AssistantClient.Reply("", "test", 10, 20, 0, "length", 1));
        assertThatThrownBy(() -> attempts.chat(id, "hello")).isInstanceOf(AiUnavailableException.class);
        assertThat(credits.balance(user.user().id())).isEqualTo(200);
        assertThat(store.turns(id)).isEmpty();
        assertThat(store.events(id)).anyMatch(e -> e.path("type").asText().equals("chatEmpty"));
    }

    @Test
    void streamingResponseIsChargedOnce() {
        var user = signup();
        String id = attempts.startSelf(TestTasks.SELF_DEV, user.user().id()).id();
        doAnswer(call -> {
            java.util.function.Consumer<String> onDelta = call.getArgument(1);
            onDelta.accept("answer");
            return new AssistantClient.Reply("answer", "test", 10, 20, 0, "stop", 1);
        }).when(assistant).stream(any(), any());
        var chunks = new ArrayList<String>();
        attempts.chat(id, "hello", chunks::add);
        assertThat(chunks).containsExactly("answer");
        assertThat(credits.balance(user.user().id())).isEqualTo(195);
        assertThat(store.turns(id)).hasSize(2);
    }

    @Test
    void streamingEndpointChargesOwner() throws Exception {
        var user = signup();
        String id = attempts.startSelf(TestTasks.SELF_DEV, user.user().id()).id();
        doAnswer(call -> {
            java.util.function.Consumer<String> onDelta = call.getArgument(1);
            onDelta.accept("answer");
            return new AssistantClient.Reply("answer", "test", 10, 20, 0, "stop", 1);
        }).when(assistant).stream(any(), any());
        var result = mvc.perform(post("/api/attempts/{id}/chat/stream", id)
                        .header("Authorization", "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
                .andExpect(request().asyncStarted()).andReturn();
        String body = mvc.perform(asyncDispatch(result)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("event:delta", "event:done");
        assertThat(credits.balance(user.user().id())).isEqualTo(195);
    }

    @Test
    void liveAttemptChatRemainsUncharged() {
        Instant now = Instant.now();
        Attempt record = registry.save(Attempt.live(1L, 3L, "test", now));
        String id = record.getId().toString();
        store.create(new AttemptStateDto(id, TestTasks.SELF_DEV, "openai", "test", now, null, null, null,
                AttemptStateDto.Status.SOLVING, List.of(), null, null), Map.of());
        when(assistant.send(any())).thenReturn(new AssistantClient.Reply("answer", "test", 10, 20, 0, "stop", 1));
        long before = ledger.count();
        attempts.chat(id, "hello");
        assertThat(store.turns(id)).hasSize(2);
        assertThat(ledger.count()).isEqualTo(before);
    }

    @Test
    void adminUsesSelfDiagnosisWithoutCredits() {
        // 잔액 0 인 관리자: 응시 시작·AI 채팅을 몇 번이든 하고, 원장에는 아무것도 남지 않는다
        AuthAccount admin = new AuthAccount(UUID.randomUUID() + "@example.com", "Admin", "unused");
        admin.changeRole(com.pair.global.security.CurrentUser.Role.ADMIN);
        long adminId = accounts.saveAndFlush(admin).getId();
        assertThat(credits.isUnlimited(adminId)).isTrue();
        when(assistant.send(any())).thenReturn(new AssistantClient.Reply("answer", "test", 10, 20, 0, "stop", 1));

        String id = null;
        for (int i = 0; i < 25; i++) id = attempts.startSelf(TestTasks.SELF_DEV, adminId).id();
        attempts.chat(id, "hello");
        attempts.chat(id, "again");

        assertThat(credits.balance(adminId)).isZero();
        assertThat(ledger.findFirstByUserIdOrderByIdDesc(adminId)).isEmpty();
        assertThat(store.turns(id)).hasSize(4);
    }

    @Test
    void existingAccountHasNoGrantAndCannotStart() {
        AuthAccount old = accounts.saveAndFlush(new AuthAccount(UUID.randomUUID() + "@example.com", "Old", "unused"));
        assertThat(credits.balance(old.getId())).isZero();
        assertThatThrownBy(() -> attempts.startSelf(TestTasks.SELF_DEV, old.getId()))
                .isInstanceOf(InsufficientCreditException.class);
        assertThat(ledger.findFirstByUserIdOrderByIdDesc(old.getId())).isEmpty();
    }

    @Test
    void insufficientBalancePreventsCallingAiAndCreatingAttempt() throws Exception {
        var user = signup();
        long userId = user.user().id();
        String id = null;
        for (int i = 0; i < 3; i++) id = attempts.startSelf(TestTasks.SELF_DEV, userId).id();
        String attemptId = id;
        assertThat(credits.balance(userId)).isZero();
        assertThatThrownBy(() -> attempts.chat(attemptId, "hello")).isInstanceOf(InsufficientCreditException.class);
        assertThatThrownBy(() -> attempts.startSelf(TestTasks.SELF_DEV, userId)).isInstanceOf(InsufficientCreditException.class);
        mvc.perform(post("/api/attempts").header("Authorization", "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"taskId\":\"order-deadlock\"}"))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("크레딧이 부족")));
        verify(assistant, never()).send(any());
        assertThat(store.turns(attemptId)).isEmpty();
    }

    @Test
    void simultaneousStartsCannotOverspend() throws Exception {
        var user = signup();
        long userId = user.user().id();
        for (int i = 0; i < 2; i++) attempts.startSelf(TestTasks.SELF_DEV, userId);
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var results = java.util.stream.IntStream.range(0, 2).mapToObj(i -> executor.submit(() -> {
                ready.countDown();
                if (!go.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("timed out");
                try {
                    attempts.startSelf(TestTasks.SELF_DEV, userId);
                    return true;
                } catch (InsufficientCreditException e) {
                    return false;
                }
            })).toList();
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            assertThat(results.get(0).get(30, TimeUnit.SECONDS) ^ results.get(1).get(30, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(credits.balance(userId)).isZero();
    }

    @Test
    void simultaneousChatsCannotOverspend() throws Exception {
        var user = signup();
        long userId = user.user().id();
        // 같은 응시의 채팅은 한 줄로 처리되므로 응시 두 개로 겹친다. 2번 시작한 뒤 잔액을 채팅 1번 값(5)만 남긴다
        var ids = new ArrayList<String>();
        for (int i = 0; i < 2; i++) ids.add(attempts.startSelf(TestTasks.SELF_DEV, userId).id());
        ledger.save(new CreditLedger(userId, -95, 5, "ADJUST", null, null));
        List<String> chatting = ids.subList(0, 2);
        // 크레딧을 AI 호출 전에 먼저 차감하므로, 잔액이 1번 값뿐이면 한쪽은 AI 를 부르기 전에 402 로 막힌다
        when(assistant.send(any())).thenReturn(new AssistantClient.Reply("answer", "test", 10, 20, 0, "stop", 1));
        var charged = new ArrayList<String>();
        var rejected = new ArrayList<String>();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var results = chatting.stream().map(id -> executor.submit(() -> attempts.chat(id, "hello"))).toList();
            for (int i = 0; i < 2; i++) {
                try {
                    results.get(i).get(30, TimeUnit.SECONDS);
                    charged.add(chatting.get(i));
                } catch (ExecutionException e) {
                    assertThat(e.getCause()).isInstanceOf(InsufficientCreditException.class);
                    rejected.add(chatting.get(i));
                }
            }
        }
        assertThat(charged).hasSize(1);
        assertThat(rejected).hasSize(1);
        assertThat(credits.balance(userId)).isZero();
        assertThat(store.turns(charged.getFirst())).hasSize(2);
        // 차감에 실패한 쪽은 질문·답·체크포인트도 남지 않고 AI 도 부르지 않는다(답이 화면에 나간 뒤 막히지 않는다)
        assertThat(store.turns(rejected.getFirst())).isEmpty();
        assertThat(checkpoints.list(rejected.getFirst())).isEmpty();
        verify(assistant, times(1)).send(any());
    }

    @Test
    void 답을_못_만든_질문은_미리_차감한_크레딧을_한_번만_돌려준다() {
        var user = signup();
        long userId = user.user().id();
        String id = attempts.startSelf(TestTasks.SELF_DEV, userId).id();
        when(assistant.send(any())).thenThrow(new AiUnavailableException("failure"));

        assertThatThrownBy(() -> attempts.chat(id, "hello")).isInstanceOf(AiUnavailableException.class);

        assertThat(credits.balance(userId)).isEqualTo(200);
        var rows = ledger.findByUserIdOrderByIdDesc(userId, org.springframework.data.domain.PageRequest.of(0, 2)).getContent();
        assertThat(rows).extracting(CreditLedger::getReason).containsExactly("CHAT_REFUND", "CHAT_HOLD");
        assertThat(rows.getFirst().getRefundOfLedgerId()).isEqualTo(rows.get(1).getId());
        // 같은 차감을 다시 돌려주려 해도 잔액이 늘지 않는다
        new org.springframework.transaction.support.TransactionTemplate(txManager)
                .executeWithoutResult(s -> credits.refundChat(userId, rows.get(1).getId()));
        assertThat(credits.balance(userId)).isEqualTo(200);
    }

    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired CreditChatHoldCleanupService holdCleanup;

    @Test
    void 오래_남은_미확정_차감만_돌려주고_정상_차감과_확정된_행은_건드리지_않는다() {
        long userId = signup().user().id();
        var tx = new org.springframework.transaction.support.TransactionTemplate(txManager);
        Long stale = tx.execute(s -> credits.holdChat(userId, 0));
        Long confirmed = tx.execute(s -> credits.holdChat(userId, 0));
        tx.executeWithoutResult(s -> credits.confirmChat(confirmed, 9001L));
        Long fresh = tx.execute(s -> credits.holdChat(userId, 0));
        int cost = credits.chatTotal(0);
        int before = credits.balance(userId);
        java.time.Instant old = java.time.Instant.now().minus(java.time.Duration.ofHours(2));
        jdbc.update("update credit_ledger set created_at = ? where ledger_id in (?, ?)", java.sql.Timestamp.from(old), stale, confirmed);

        int n = holdCleanup.refundStaleHolds(java.time.Instant.now().minus(java.time.Duration.ofMinutes(30)), 50);

        assertThat(n).isEqualTo(1);
        assertThat(credits.balance(userId)).isEqualTo(before + cost);
        assertThat(ledger.existsByRefundOfLedgerId(stale)).isTrue();
        assertThat(ledger.existsByRefundOfLedgerId(fresh)).isFalse();
        assertThat(ledger.existsByRefundOfLedgerId(confirmed)).isFalse();
        // 다시 돌려도 같은 차감을 두 번 돌려주지 않는다
        assertThat(holdCleanup.refundStaleHolds(java.time.Instant.now().minus(java.time.Duration.ofMinutes(30)), 50)).isZero();
        assertThat(credits.balance(userId)).isEqualTo(before + cost);
    }

    @Test
    void 잔액이_모자라면_답이_나가기_전에_402와_INSUFFICIENT_CREDIT_이다() throws Exception {
        var user = signup();
        long userId = user.user().id();
        String id = null;
        for (int i = 0; i < 3; i++) id = attempts.startSelf(TestTasks.SELF_DEV, userId).id();
        String attemptId = id;

        mvc.perform(post("/api/attempts/{id}/chat", attemptId).header("Authorization", "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_CREDIT"));
        verify(assistant, never()).send(any());
        verify(assistant, never()).stream(any(), any());
    }

    @Test
    void aiCallInFlightDoesNotHoldUserLockOrTransaction() throws Exception {
        var user = signup();
        long userId = user.user().id();
        String id = attempts.startSelf(TestTasks.SELF_DEV, userId).id();
        var inAiCall = new CountDownLatch(1);
        var releaseAi = new CountDownLatch(1);
        when(assistant.send(any())).thenAnswer(invocation -> {
            inAiCall.countDown();
            if (!releaseAi.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("timed out");
            return new AssistantClient.Reply("answer", "test", 10, 20, 0, "stop", 1);
        });
        try (var executor = Executors.newFixedThreadPool(1)) {
            var chat = executor.submit(() -> attempts.chat(id, "hello"));
            assertThat(inAiCall.await(10, TimeUnit.SECONDS)).isTrue();

            // AI 가 답하는 동안에도 같은 회원의 다른 크레딧 작업(응시 시작)이 막히지 않는다
            attempts.startSelf(TestTasks.SELF_DEV, userId);

            releaseAi.countDown();
            assertThat(chat.get(30, TimeUnit.SECONDS)).hasSize(2);
        }
        // 응시 시작 2번(200) + 채팅 1번(5)
        assertThat(credits.balance(userId)).isEqualTo(300 - 100 - 100 - 5);
    }
}
