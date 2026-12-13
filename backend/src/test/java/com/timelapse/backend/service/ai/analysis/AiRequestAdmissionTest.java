package com.timelapse.backend.service.ai.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Run against a disposable PostgreSQL database; each test owns a separate schema. */
@EnabledIfEnvironmentVariable(named = "AI_TEST_DATABASE_URL", matches = ".+")
class AiRequestAdmissionTest {
    HikariDataSource pool;
    JdbcTemplate jdbc;
    String schema;
    AiRequestLimits limits;
    LlmProvider provider;
    AiConsentService consent;
    ThreadLocal<String> actor = ThreadLocal.withInitial(() -> "alice");
    AiRequestIdentity identity;
    List<AiRequestAdmission> instances = new ArrayList<>();

    @BeforeEach
    void setup() throws Exception {
        schema = "ai_test_" + UUID.randomUUID().toString().replace("-", "");
        var config = new HikariConfig();
        config.setJdbcUrl(System.getenv("AI_TEST_DATABASE_URL"));
        config.setUsername(System.getenv().getOrDefault("AI_TEST_DATABASE_USER", System.getProperty("user.name")));
        config.setMaximumPoolSize(8);
        pool = new HikariDataSource(config);
        jdbc = new JdbcTemplate(pool);
        jdbc.execute("CREATE SCHEMA " + schema);
        pool.close();
        config.setConnectionInitSql("SET search_path TO " + schema);
        pool = new HikariDataSource(config);
        jdbc = new JdbcTemplate(pool);
        try (var connection = pool.getConnection()) {
            for (String file : List.of("V1__create_repositories.sql", "V6__ai_analysis_foundation.sql", "V10__explicit_ai_results.sql", "V12__ai_request_admission.sql", "V13__ai_model_routing.sql"))
                ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/" + file));
        }
        jdbc.update("INSERT INTO repositories(repo_key,name,remote_url,local_git_directory,created_at,updated_at) VALUES (?,'test','test','/tmp/test',now(),now())", UUID.randomUUID());
        limits = new AiRequestLimits();
        provider = mock(LlmProvider.class);
        when(provider.provider()).thenReturn("gemini");
        when(provider.model()).thenReturn("test");
        when(provider.analyzeModelWithin(anyString(), anyString(), anyString(), anyInt(), any(), any()))
                .thenAnswer(i -> provider.analyzeModel(i.getArgument(0), i.getArgument(1), i.getArgument(2), i.getArgument(3), i.getArgument(4)));
        consent = mock(AiConsentService.class);
        identity = mock(AiRequestIdentity.class);
        when(identity.current()).thenAnswer(i -> actor.get());
    }

    AiRequestAdmission instance(int daily) { return instance(daily, ""); }

    AiRequestAdmission instance(int daily, String fallbackSpec) {
        var admission = new AiRequestAdmission(jdbc, new DataSourceTransactionManager(pool), new ObjectMapper(), provider, identity, limits, new AiModelPool(fallbackSpec), consent, daily);
        instances.add(admission);
        return admission;
    }

    @AfterEach
    void cleanup() {
        instances.forEach(AiRequestAdmission::close);
        if (pool != null) {
            jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
            pool.close();
        }
        actor.remove();
    }

    @Test
    void hundredIdenticalRequestsAcrossInstancesShareOneAttemptWithoutHoldingConnections() throws Exception {
        var first = instance(20);
        var second = instance(20);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var expected = Map.<String, Object>of("status", "COMPLETED", "analysis", Map.of("summary", "Shared"));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var leader = executor.submit(() -> first.execute(1, "target", "EXPLAIN", () -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                first.reserve(1, "instructions", "evidence");
                calls.incrementAndGet();
                started.countDown();
                assertTrue(release.await(15, TimeUnit.SECONDS));
                return expected;
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var followers = new ArrayList<java.util.concurrent.Future<Map<String, Object>>>();
            var entered = new CountDownLatch(99);
            for (int i = 0; i < 99; i++) {
                final int user = i;
                followers.add(executor.submit(() -> {
                    actor.set("user-" + user);
                    entered.countDown();
                    return second.execute(1, "target", "EXPLAIN", () -> {
                        fail("Duplicate generation");
                        return expected;
                    });
                }));
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            // There are only eight DB connections for 100 waiting HTTP-like requests.
            assertEquals(1, calls.get());
            release.countDown();
            assertEquals(expected, leader.get(15, TimeUnit.SECONDS));
            for (var follower : followers) assertEquals(expected, follower.get(15, TimeUnit.SECONDS));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
        } finally {
            release.countDown();
        }
    }

    @Test
    void distinctRequestsAreRejectedWhileSameUserOrGlobalSlotsAreOccupied() throws Exception {
        limits.setConcurrent(2);
        limits.setPerUserConcurrent(1);
        var first = instance(20);
        var second = instance(20);
        first.execute(1, "one", "EXPLAIN", () -> {
            assertTrue(assertThrows(IllegalStateException.class,
                    () -> second.execute(1, "two", "EXPLAIN", Map::of)).getMessage().contains("already"));
            actor.set("bob");
            second.execute(1, "two", "EXPLAIN", () -> {
                actor.set("carol");
                assertEquals(AiRequestAdmission.BUSY, assertThrows(IllegalStateException.class,
                        () -> first.execute(1, "three", "EXPLAIN", Map::of)).getMessage());
                return Map.of();
            });
            return Map.of();
        });
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM ai_request_leases WHERE status='RUNNING'", Integer.class));
    }

    @Test
    void categorizationLeavesOneSlotForAnExplanation() throws Exception {
        var first = instance(20);
        var second = instance(20);
        first.execute(1, "category-one", "CLASSIFY", () -> {
            actor.set("bob");
            assertEquals(AiRequestAdmission.BUSY, assertThrows(IllegalStateException.class,
                    () -> second.execute(1, "category-two", "CLASSIFY", Map::of)).getMessage());
            second.execute(1, "explanation", "EXPLAIN", Map::of);
            return Map.of();
        });
    }

    @Test
    void personalDailyBudgetCannotBeBypassedByAnotherInstanceOrRepository() {
        limits.setPerUserRequestsPerDay(1);
        var first = instance(20);
        var second = instance(20);
        first.reserve(1, "a", "b");
        assertTrue(assertThrows(IllegalStateException.class,
                () -> second.reserve(999, "a", "b")).getMessage().contains("Your daily"));
        actor.set("bob");
        second.reserve(1, "a", "b");
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
    }

    @Test
    void globalDailyBudgetAndRollingMinuteBudgetAreAtomic() throws Exception {
        limits.setPerUserRequestsPerMinute(10);
        limits.setPerUserRequestsPerDay(10);
        var first = instance(1);
        var second = instance(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CountDownLatch(1);
            var accepted = new AtomicInteger();
            var tasks = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 20; i++) {
                final int user = i;
                tasks.add(executor.submit(() -> {
                    actor.set("user-" + user);
                    start.await();
                    try {
                        (user % 2 == 0 ? first : second).reserve(1, "a", "b");
                        accepted.incrementAndGet();
                    } catch (IllegalStateException expected) {
                        assertTrue(expected.getMessage().contains("Daily AI limit"));
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var task : tasks) task.get(10, TimeUnit.SECONDS);
            assertEquals(1, accepted.get());
        }
        jdbc.update("DELETE FROM ai_usage");
        limits.setRequestsPerMinute(1);
        var minute = instance(20);
        minute.reserve(1, "a", "b");
        actor.set("bob");
        assertEquals(AiRequestAdmission.BUSY, assertThrows(IllegalStateException.class,
                () -> minute.reserve(1, "a", "b")).getMessage());
    }

    @Test
    void personalMinuteAndTokenBudgetsAreEnforcedBeforeSpending() {
        limits.setPerUserRequestsPerMinute(1);
        var admission = instance(20);
        admission.reserve(1, "a", "b");
        assertTrue(assertThrows(IllegalStateException.class,
                () -> admission.reserve(1, "a", "b")).getMessage().contains("too quickly"));
        actor.set("bob");
        limits.setInputTokensPerMinute(2050);
        assertEquals(AiRequestAdmission.BUSY, assertThrows(IllegalStateException.class,
                () -> admission.reserve(1, "a", "b")).getMessage());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
    }

    @Test
    void minuteThrottlingHasResumeMetadataAcrossInstancesWithoutSpendingAnotherAttempt() throws Exception {
        limits.setPerUserRequestsPerMinute(1);
        var first = instance(20);
        var second = instance(20);
        first.reserve(1, "a", "b");
        var error = assertThrows(AiRateLimitException.class, () -> first.execute(1, "batch", "CLASSIFY", () -> {
            first.reserve(1, "a", "b");
            return Map.of();
        }));
        var immediate = AiRequestAdmission.publicFailure(error);
        assertEquals("AI_RATE_LIMITED", immediate.get("code"));
        assertEquals(61000L, immediate.get("retryAfterMs"));
        var shared = second.execute(1, "batch", "CLASSIFY", () -> {
            fail("A duplicate rate-limited batch must not run");
            return Map.of();
        });
        assertEquals("AI_RATE_LIMITED", shared.get("code"));
        assertEquals(61000L, ((Number) shared.get("retryAfterMs")).longValue());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
        // Advance the rolling window without waiting for a real minute in the test.
        jdbc.update("UPDATE ai_usage SET created_at=now()-interval '61 seconds'");
        jdbc.update("UPDATE ai_request_leases SET expires_at=now()-interval '1 second'");
        second.execute(1, "batch", "CLASSIFY", () -> {
            second.reserve(1, "a", "b");
            return Map.of();
        });
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
    }

    @Test
    void dailyLimitsAndImpossibleInputBudgetsAreNotAutomaticallyRetried() {
        var admission = instance(1);
        admission.reserve(1, "a", "b");
        var daily = assertThrows(IllegalStateException.class, () -> admission.reserve(1, "a", "b"));
        assertFalse(AiRequestAdmission.publicFailure(daily).containsKey("retryAfterMs"));
        jdbc.update("DELETE FROM ai_usage");
        limits.setInputTokensPerMinute(10);
        var oversized = assertThrows(IllegalStateException.class, () -> admission.reserve(1, "a", "b"));
        assertTrue(oversized.getMessage().contains("input budget"));
        assertFalse(AiRequestAdmission.publicFailure(oversized).containsKey("retryAfterMs"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
    }

    @Test
    void failuresCountAttemptsReleaseCapacityAndApplyProviderCooldown() throws Exception {
        var first = instance(20);
        var second = instance(20);
        assertThrows(IllegalStateException.class, () -> first.execute(1, "failure", "EXPLAIN", () -> {
            first.reserve(1, "a", "b");
            var error = new IllegalStateException("Gemini HTTP 503");
            first.providerFailed(error);
            throw error;
        }));
        actor.set("bob");
        assertEquals(AiRequestAdmission.BUSY, second.execute(1, "failure", "EXPLAIN", Map::of).get("error"));
        assertEquals(AiRequestAdmission.BUSY, assertThrows(IllegalStateException.class,
                () -> second.reserve(1, "a", "b")).getMessage());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM ai_request_leases WHERE status='RUNNING'", Integer.class));
        jdbc.update("UPDATE ai_request_leases SET expires_at=now()-interval '1 second'");
        assertEquals(Map.of(), second.execute(1, "failure", "EXPLAIN", Map::of));
    }

    @Test
    void routingSkipsKnownMinuteExhaustionThenReturnsToPreferredAfterReset() throws Exception {
        limits.setRequestsPerMinute(1);
        limits.setPerUserRequestsPerMinute(20);
        limits.setPerUserRequestsPerDay(30);
        var first = instance(20, "backup:2:60000:10");
        var second = instance(20, "backup:2:60000:10");
        var json = new ObjectMapper().readTree("{\"summary\":\"Generated\"}");
        when(provider.analyzeModel(anyString(), anyString(), anyString(), anyInt(), any())).thenReturn(json);
        first.reserve(1, "a", "b");
        assertEquals("backup", second.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
        verify(provider, never()).analyzeModel(eq("test"), anyString(), anyString(), anyInt(), any());
        assertEquals("backup", first.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
        assertThrows(AiRateLimitException.class, () -> first.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION));
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
        jdbc.update("UPDATE ai_usage SET created_at=now()-interval '61 seconds' WHERE model='test'");
        assertEquals("test", second.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
    }

    @Test
    void eachModelHasItsOwnDailyBudgetAndUserAllowanceStillSpansThePool() throws Exception {
        limits.setPerUserRequestsPerMinute(20);
        limits.setPerUserRequestsPerDay(30);
        var admission = instance(1, "backup:10:60000:2");
        when(provider.analyzeModel(anyString(), anyString(), anyString(), anyInt(), any())).thenReturn(new ObjectMapper().readTree("{}"));
        admission.reserve(1, "a", "b");
        assertEquals("backup", admission.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
        assertEquals("backup", admission.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
        var exhausted = assertThrows(IllegalStateException.class, () -> admission.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION));
        assertTrue(exhausted.getMessage().contains("Daily AI limits"));
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
        limits.setPerUserRequestsPerMinute(1);
        var personal = assertThrows(AiRateLimitException.class, () -> admission.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION));
        assertTrue(personal.getMessage().contains("too quickly"));
        verify(provider, times(2)).analyzeModel(eq("backup"), anyString(), anyString(), anyInt(), any());
    }

    @Test
    void quotaFeedbackIsSharedAndBlocksOnlyTheAffectedModelUntilItsReset() throws Exception {
        limits.setPerUserRequestsPerMinute(20);
        limits.setPerUserRequestsPerDay(30);
        var first = instance(20, "backup:10:60000:10");
        var second = instance(20, "backup:10:60000:10");
        var json = new ObjectMapper().readTree("{}");
        when(provider.analyzeModel(eq("test"), anyString(), anyString(), anyInt(), any()))
                .thenThrow(new GeminiQuotaException(false, 120000)).thenReturn(json);
        when(provider.analyzeModel(eq("backup"), anyString(), anyString(), anyInt(), any())).thenReturn(json);
        assertEquals("backup", first.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
        assertEquals("backup", second.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
        verify(provider, times(1)).analyzeModel(eq("test"), anyString(), anyString(), anyInt(), any());
        assertTrue(jdbc.queryForObject("SELECT until_at>now()+interval '110 seconds' FROM ai_provider_cooldowns WHERE model='test'", Boolean.class));
        jdbc.update("UPDATE ai_provider_cooldowns SET until_at=now()-interval '1 second'");
        assertEquals("test", second.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
    }

    @Test
    void providerDailyExhaustionIsRememberedUntilPacificMidnight() throws Exception {
        limits.setPerUserRequestsPerMinute(20);
        var first = instance(20, "backup:10:60000:10");
        when(provider.analyzeModel(eq("test"), anyString(), anyString(), anyInt(), any())).thenThrow(new GeminiQuotaException(true, 60000));
        when(provider.analyzeModel(eq("backup"), anyString(), anyString(), anyInt(), any())).thenReturn(new ObjectMapper().readTree("{}"));
        assertEquals("backup", first.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
        assertEquals("backup", first.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
        verify(provider, times(1)).analyzeModel(eq("test"), anyString(), anyString(), anyInt(), any());
        assertEquals("DAILY", jdbc.queryForObject("SELECT reason FROM ai_provider_cooldowns WHERE model='test'", String.class));
        assertTrue(jdbc.queryForObject("SELECT until_at=(date_trunc('day',now() AT TIME ZONE 'America/Los_Angeles')+interval '1 day') AT TIME ZONE 'America/Los_Angeles' FROM ai_provider_cooldowns WHERE model='test'", Boolean.class));
    }

    @Test
    void tokenReservationsCanSelectAnotherModelButMalformedAnswersAreNotRetried() throws Exception {
        limits.setInputTokensPerMinute(2050);
        limits.setPerUserRequestsPerMinute(20);
        var admission = instance(20, "backup:10:60000:10");
        admission.reserve(1, "a", "b");
        when(provider.analyzeModel(eq("backup"), anyString(), anyString(), anyInt(), any())).thenThrow(new IllegalStateException(GeminiLlmProvider.INVALID_RESPONSE));
        assertEquals(GeminiLlmProvider.INVALID_RESPONSE, assertThrows(IllegalStateException.class,
                () -> admission.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION)).getMessage());
        verify(provider, never()).analyzeModel(eq("test"), anyString(), anyString(), anyInt(), any());
        verify(provider, times(1)).analyzeModel(eq("backup"), anyString(), anyString(), anyInt(), any());
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
    }

    @Test
    void simultaneousRoutedReservationsCannotOversubscribeEitherModel() throws Exception {
        limits.setRequestsPerMinute(1);
        limits.setPerUserRequestsPerMinute(20);
        limits.setPerUserRequestsPerDay(30);
        var first = instance(20, "backup:1:60000:10");
        var second = instance(20, "backup:1:60000:10");
        when(provider.analyzeModel(anyString(), anyString(), anyString(), anyInt(), any())).thenAnswer(i -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new ObjectMapper().readTree("{}");
        });
        var accepted = new AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CountDownLatch(1);
            var tasks = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 20; i++) {
                final int user = i;
                tasks.add(executor.submit(() -> {
                    actor.set("user-" + user);
                    start.await();
                    try {
                        (user % 2 == 0 ? first : second).generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION);
                        accepted.incrementAndGet();
                    } catch (AiRateLimitException expected) { /* Both model budgets were consumed. */ }
                    return null;
                }));
            }
            start.countDown();
            for (var task : tasks) task.get(10, TimeUnit.SECONDS);
        }
        assertEquals(2, accepted.get());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ai_usage WHERE model='test'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ai_usage WHERE model='backup'", Integer.class));
    }

    @Test
    void migrationWorksForExistingDataAndFreshInstallations() {
        jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
        jdbc.execute("CREATE SCHEMA " + schema);
        var old = org.flywaydb.core.Flyway.configure().dataSource(pool).schemas(schema).target("10").load();
        old.migrate();
        UUID repo = UUID.randomUUID();
        jdbc.update("INSERT INTO repositories(repo_key,name,remote_url,local_git_directory,created_at,updated_at) VALUES (?,'test','test','/tmp/test',now(),now())", repo);
        jdbc.update("INSERT INTO ai_context_results(repository_id,target_type,target_key,profile,evidence_hash,result) VALUES (1,'COMMIT','sha','profile','hash','{}'::jsonb)");
        var upgraded = org.flywaydb.core.Flyway.configure().dataSource(pool).schemas(schema).load();
        upgraded.migrate();
        upgraded.validate();
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM ai_context_results", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM ai_request_leases", Integer.class));
        jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
        jdbc.execute("CREATE SCHEMA " + schema);
        var fresh = org.flywaydb.core.Flyway.configure().dataSource(pool).schemas(schema).load();
        fresh.migrate();
        fresh.validate();
        assertEquals("17", fresh.info().current().getVersion().toString());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM ai_repository_consent", Integer.class));
    }

    @Test
    void duplicateWaiterCapacityIsBoundedWithoutStartingNewWork() throws Exception {
        limits.setMaxWaiters(0);
        var first = instance(20);
        var second = instance(20);
        first.execute(1, "shared", "EXPLAIN", () -> {
            actor.set("bob");
            assertEquals(AiRequestAdmission.BUSY, assertThrows(IllegalStateException.class,
                    () -> second.execute(1, "shared", "EXPLAIN", () -> {
                        fail("Duplicate must never start work");
                        return Map.of();
                    })).getMessage());
            return Map.of();
        });
    }

    @Test
    void expiredLeaseIsRecoveredAndRenewalRetainsActiveOwnership() throws Exception {
        var first = instance(20);
        String key = AiRequestIdentity.digest("1:gemini:test:crashed");
        jdbc.update("INSERT INTO ai_request_leases VALUES (?,'gemini','test','alice','EXPLAIN',?,now()-interval '1 minute','RUNNING',NULL)", key, UUID.randomUUID());
        first.execute(1, "crashed", "EXPLAIN", () -> {
            jdbc.update("UPDATE ai_request_leases SET expires_at=now()+interval '1 second'");
            first.maintainLeases();
            assertTrue(jdbc.queryForObject("SELECT expires_at>now()+interval '2 minutes' FROM ai_request_leases WHERE request_key=?", Boolean.class, key));
            return Map.of();
        });
    }
    @Test
    void busyPreferredModelFallsBackAndOtherInstancesRespectItsCooldown() throws Exception {
        var first = instance(20, "backup:10:60000:10");
        var second = instance(20, "backup:10:60000:10");
        var json = new ObjectMapper().readTree("{}");
        when(provider.analyzeModel(eq("test"), anyString(), anyString(), anyInt(), any()))
                .thenThrow(new GeminiUnavailableException(503));
        when(provider.analyzeModel(eq("backup"), anyString(), anyString(), anyInt(), any())).thenReturn(json);
        assertEquals("backup", first.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
        assertEquals("backup", second.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION).model());
        verify(provider, times(1)).analyzeModel(eq("test"), anyString(), anyString(), anyInt(), any());
        verify(provider, times(2)).analyzeModel(eq("backup"), anyString(), anyString(), anyInt(), any());
        assertEquals("TEMPORARY", jdbc.queryForObject("SELECT reason FROM ai_provider_cooldowns WHERE model='test'", String.class));
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM ai_usage", Integer.class));
    }

    @Test
    void allBusyModelsStopAfterOneAttemptEach() throws Exception {
        var admission = instance(20, "backup:10:60000:10");
        when(provider.analyzeModel(anyString(), anyString(), anyString(), anyInt(), any()))
                .thenThrow(new GeminiUnavailableException(503));
        assertEquals(AiRequestAdmission.BUSY, assertThrows(IllegalStateException.class,
                () -> admission.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION)).getMessage());
        verify(provider, times(1)).analyzeModel(eq("test"), anyString(), anyString(), anyInt(), any());
        verify(provider, times(1)).analyzeModel(eq("backup"), anyString(), anyString(), anyInt(), any());
    }

    @Test
    void authenticationFailuresDoNotTryAnotherModel() throws Exception {
        var admission = instance(20, "backup:10:60000:10");
        when(provider.analyzeModel(eq("test"), anyString(), anyString(), anyInt(), any()))
                .thenThrow(new IllegalStateException("Gemini HTTP 403"));
        assertThrows(IllegalStateException.class, () -> admission.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION));
        verify(provider, never()).analyzeModel(eq("backup"), anyString(), anyString(), anyInt(), any());
    }

    @Test
    void revocationBetweenModelsPreventsTheFallbackFromSendingPrivateCode() throws Exception {
        var admission = instance(20, "backup:10:60000:10");
        when(provider.analyzeModel(eq("test"), anyString(), anyString(), anyInt(), any())).thenAnswer(i -> {
            doThrow(new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN, "AI disabled"))
                    .when(consent).requireAllowed(1L);
            throw new GeminiUnavailableException(503);
        });
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> admission.generate(1, "a", "b", 2400, AiResponseSchemas.EXPLANATION));
        verify(provider, never()).analyzeModel(eq("backup"), anyString(), anyString(), anyInt(), any());
    }
}
