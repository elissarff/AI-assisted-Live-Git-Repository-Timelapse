package com.timelapse.backend.service.ai.analysis;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PreDestroy;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Admission only: no queue, no automatic retries, and no transaction around
 * external work.
 */
@Service
public class AiRequestAdmission {

    static final String BUSY = "AI is busy. Try again later.";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper;
    private final LlmProvider provider;
    private final AiRequestIdentity identity;
    private final AiConsentService consent;
    private final AiRequestLimits limits;
    private final int dailyLimit;
    private final AiModelPool modelPool;
    private final Semaphore waiters;
    private final Map<String, CompletableFuture<Map<String, Object>>> localRequests = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> personalWaiters = new ConcurrentHashMap<>();
    private final ScheduledExecutorService renewals = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "ai-request-leases");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, UUID> owned = new ConcurrentHashMap<>();

    public AiRequestAdmission(JdbcTemplate jdbc, PlatformTransactionManager manager, ObjectMapper mapper,
            LlmProvider provider, AiRequestIdentity identity, AiRequestLimits limits, AiModelPool modelPool, AiConsentService consent,
            @Value("${app.ai.max-daily-requests:480}") int dailyLimit) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.transactions.setTimeout(5);
        this.mapper = mapper;
        this.provider = provider;
        this.identity = identity;
        this.consent = consent;
        this.limits = limits;
        this.dailyLimit = dailyLimit;
        this.modelPool = modelPool;
        this.waiters = new Semaphore(Math.max(0, limits.getMaxWaiters()));
        renewals.scheduleWithFixedDelay(() -> {
            try {
                maintainLeases();
            } catch (Exception ex) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("AI lease maintenance failed", ex);
            }
        }, 30, 30, TimeUnit.SECONDS);
    }

    public Map<String, Object> execute(long repo, String target, String kind,
            Callable<Map<String, Object>> work) throws Exception {
        consent.requireAllowed(repo);
        String key = AiRequestIdentity.digest(repo + ":" + provider.provider() + ":" + provider.model() + ":" + target);
        var future = new CompletableFuture<Map<String, Object>>();
        var existing = localRequests.putIfAbsent(key, future);
        if (existing != null) {
            return waitFor(() -> existing.get(100, TimeUnit.SECONDS));
        }
        try {
            UUID owner = UUID.randomUUID();
            Map<String, Object> result;
            if (!claim(key, owner, identity.current(), kind)) {
                // Only one request per target/instance polls PostgreSQL for remote work.
                result = waitFor(() -> awaitRemote(key));
            } else {
                owned.put(key, owner);
                try {
                    result = work.call();
                    finish(key, owner, "COMPLETED", result);
                } catch (Exception ex) {
                    finish(key, owner, "FAILED", publicFailure(ex));
                    throw ex;
                } finally {
                    owned.remove(key, owner);
                }
            }
            future.complete(result);
            return result;
        } catch (Exception ex) {
            future.completeExceptionally(ex);
            throw ex;
        } finally {
            localRequests.remove(key, future);
        }
    }

    private boolean claim(String key, UUID owner, String actor, String kind) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            lock();
            var existing = jdbc.queryForList("SELECT status FROM ai_request_leases WHERE request_key=? AND expires_at>now()", key);
            if (!existing.isEmpty()) {
                return false;
            }
            var active = jdbc.queryForMap("SELECT count(*) AS total, count(*) FILTER (WHERE actor_key=?) AS personal, count(*) FILTER (WHERE kind='CLASSIFY') AS classification FROM ai_request_leases WHERE provider=? AND model=? AND status='RUNNING' AND expires_at>now()",
                    actor, provider.provider(), provider.model());
            if (number(active, "total") >= limits.getConcurrent()) {
                throw new IllegalStateException(BUSY);
            }
            if (number(active, "personal") >= limits.getPerUserConcurrent()) {
                throw new IllegalStateException("You already have an AI request running. Try again when it finishes.");
            }
            // Reserve one slot for explanations when more than one slot is configured.
            int classificationSlots = Math.min(limits.getClassificationConcurrent(), Math.max(1, limits.getConcurrent() - 1));
            if ("CLASSIFY".equals(kind) && number(active, "classification") >= classificationSlots) {
                throw new IllegalStateException(BUSY);
            }
            jdbc.update("INSERT INTO ai_request_leases(request_key,provider,model,actor_key,kind,owner,expires_at,status) VALUES (?,?,?,?,?,?,now()+interval '3 minutes','RUNNING') ON CONFLICT(request_key) DO UPDATE SET actor_key=excluded.actor_key,kind=excluded.kind,owner=excluded.owner,expires_at=excluded.expires_at,status='RUNNING',result=NULL",
                    key, provider.provider(), provider.model(), actor, kind, owner);
            return true;
        }));
    }

    private record Reservation(String model, long usageId) {}

    /**
     * Select and reserve capacity atomically; perform external work only after
     * commit.
     */
    public AiGenerationResult generate(long repo, String instructions, String evidence, int maxOutputTokens,
            Map<String, Object> responseSchema) throws Exception {
        var candidates = modelPool.candidates(provider.model(), limits, dailyLimit);
        Set<String> tried = new HashSet<>();
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        for (int attempt = 0; attempt < candidates.size(); attempt++) {
            if (System.nanoTime() >= deadline) {
                throw new java.net.http.HttpTimeoutException("AI generation deadline reached");
            }
            Reservation reservation = reserveFrom(repo, instructions, evidence, candidates, tried);
            tried.add(reservation.model());
            long started = System.nanoTime();
            try {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new java.net.http.HttpTimeoutException("AI generation deadline reached");
                }
                consent.requireAllowed(repo);
                var result = provider.analyzeModelWithin(reservation.model(), instructions, evidence, maxOutputTokens,
                        responseSchema, Duration.ofNanos(remaining));
                return new AiGenerationResult(result, reservation.model());
            } catch (GeminiUnavailableException unavailable) {
                providerFailed(reservation.model(), unavailable);
                // One attempt per model, with a shared deadline and the same consent/quota checks.
                if (attempt + 1 == candidates.size()) throw new IllegalStateException(BUSY);
            } catch (GeminiQuotaException quota) {
                providerFailed(reservation.model(), quota);
                // Try each route at most once. Local checks skip all known exhausted models.
                if (attempt + 1 == candidates.size()) {
                    if (quota.daily()) {
                        throw new IllegalStateException("Daily AI limits reached for the available models. Try again after the daily reset.");
                    }
                    throw new AiRateLimitException(BUSY);
                }
            } catch (Exception ex) {
                providerFailed(reservation.model(), ex);
                throw ex;
            } finally {
                jdbc.update("UPDATE ai_usage SET elapsed_ms=? WHERE id=?", Duration.ofNanos(System.nanoTime() - started).toMillis(), reservation.usageId());
            }
        }
        throw new IllegalStateException(BUSY);
    }

    // Retained for callers/tests that explicitly reserve only the preferred model.
    public void reserve(long repo, String instructions, String evidence) {
        reserveFrom(repo, instructions, evidence, List.of(new AiModelPool.Budget(provider.model(),
                limits.getRequestsPerMinute(), limits.getInputTokensPerMinute(), dailyLimit)), Set.of());
    }

    private Reservation reserveFrom(long repo, String instructions, String evidence,
            List<AiModelPool.Budget> candidates, Set<String> tried) {
        String actor = identity.current();
        long estimatedTokens = (long) instructions.getBytes(StandardCharsets.UTF_8).length
                + evidence.getBytes(StandardCharsets.UTF_8).length + 2048;
        return transactions.execute(status -> {
            lock();
            if (dailyLimit <= 0) {
                throw new IllegalStateException("AI generation is disabled.");
            }
            var personal = jdbc.queryForMap("SELECT count(*) FILTER (WHERE created_at>now()-interval '1 minute') AS minute, count(*) FILTER (WHERE created_at>=date_trunc('day',now() AT TIME ZONE 'America/Los_Angeles') AT TIME ZONE 'America/Los_Angeles') AS daily FROM ai_usage WHERE provider=? AND actor_key=? AND created_at>=least(now()-interval '1 minute',date_trunc('day',now() AT TIME ZONE 'America/Los_Angeles') AT TIME ZONE 'America/Los_Angeles')", provider.provider(), actor);
            if (limits.getPerUserRequestsPerDay() <= 0 || number(personal, "daily") >= limits.getPerUserRequestsPerDay()) {
                throw new IllegalStateException("Your daily AI allowance is used up. Try again after the daily reset.");
            }
            if (limits.getPerUserRequestsPerMinute() <= 0 || limits.getRequestsPerMinute() <= 0) {
                throw new IllegalStateException("AI requests are temporarily disabled. Try again later.");
            }
            if (number(personal, "minute") >= limits.getPerUserRequestsPerMinute()) {
                throw new AiRateLimitException("You're requesting AI too quickly. Try again later.");
            }
            boolean minuteBlocked = false, dailyBlocked = false, sizeFits = false;
            for (var budget : candidates) {
                if (estimatedTokens > budget.inputTokensPerMinute()) {
                    continue;
                }
                sizeFits = true;
                var cooldown = jdbc.queryForList("SELECT reason FROM ai_provider_cooldowns WHERE provider=? AND model=? AND until_at>now()", provider.provider(), budget.model());
                if (!cooldown.isEmpty()) {
                    if ("DAILY".equals(cooldown.get(0).get("reason"))) {
                        dailyBlocked = true;
                    } else {
                        minuteBlocked = true;
                    }
                    continue;
                }
                if (tried.contains(budget.model())) {
                    minuteBlocked = true;
                    continue;
                }
                var usage = jdbc.queryForMap("SELECT count(*) FILTER (WHERE created_at>=date_trunc('day',now() AT TIME ZONE 'America/Los_Angeles') AT TIME ZONE 'America/Los_Angeles') AS daily, count(*) FILTER (WHERE created_at>now()-interval '1 minute') AS minute, coalesce(sum(input_tokens) FILTER (WHERE created_at>now()-interval '1 minute'),0) AS tokens FROM ai_usage WHERE provider=? AND model=? AND created_at>=least(now()-interval '1 minute',date_trunc('day',now() AT TIME ZONE 'America/Los_Angeles') AT TIME ZONE 'America/Los_Angeles')", provider.provider(), budget.model());
                if (budget.requestsPerDay() <= 0 || number(usage, "daily") >= budget.requestsPerDay()) {
                    dailyBlocked = true;
                    continue;
                }
                if (number(usage, "minute") >= budget.requestsPerMinute()
                        || estimatedTokens + number(usage, "tokens") > budget.inputTokensPerMinute()) {
                    minuteBlocked = true;
                    continue;
                }
                Long id = jdbc.queryForObject("INSERT INTO ai_usage(repository_id,provider,model,actor_key,input_tokens) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                        repo, provider.provider(), budget.model(), actor, Math.toIntExact(estimatedTokens));
                return new Reservation(budget.model(), id);
            }
            if (!sizeFits) {
                throw new IllegalStateException("AI evidence exceeds the configured input budget.");
            }
            if (minuteBlocked) {
                throw new AiRateLimitException(BUSY);
            }
            if (dailyBlocked) {
                throw new IllegalStateException("Daily AI limits reached for the available models. Try again after the daily reset.");
            }
            throw new IllegalStateException(BUSY);
        });
    }

    public void providerFailed(Exception ex) {
        providerFailed(provider.model(), ex);
    }

    private void providerFailed(String selectedModel, Exception ex) {
        String message = ex.getMessage() == null ? "" : ex.getMessage();
        if (ex instanceof GeminiQuotaException quota && quota.daily()) {
            jdbc.update("INSERT INTO ai_provider_cooldowns(provider,model,until_at,reason) VALUES (?,?,(date_trunc('day',now() AT TIME ZONE 'America/Los_Angeles')+interval '1 day') AT TIME ZONE 'America/Los_Angeles','DAILY') ON CONFLICT(provider,model) DO UPDATE SET until_at=greatest(ai_provider_cooldowns.until_at,excluded.until_at),reason='DAILY'", provider.provider(), selectedModel);
        } else if (ex instanceof GeminiQuotaException || ex instanceof GeminiUnavailableException || message.contains("429") || message.contains("503")) {
            long delay = ex instanceof GeminiQuotaException quota ? quota.retryAfterMillis() : 60000;
            jdbc.update("INSERT INTO ai_provider_cooldowns(provider,model,until_at,reason) VALUES (?,?,now()+(? * interval '1 millisecond'),'TEMPORARY') ON CONFLICT(provider,model) DO UPDATE SET reason=CASE WHEN ai_provider_cooldowns.reason='DAILY' AND ai_provider_cooldowns.until_at>excluded.until_at THEN 'DAILY' ELSE 'TEMPORARY' END,until_at=greatest(ai_provider_cooldowns.until_at,excluded.until_at)",
                    provider.provider(), selectedModel, delay);
        }
    }

    private void lock() {
        jdbc.execute("SET LOCAL lock_timeout='2s'");
        jdbc.execute("SELECT pg_advisory_xact_lock(734921)");
    }

    private static long number(Map<String, Object> values, String key) {
        return ((Number) values.get(key)).longValue();
    }

    private void finish(String key, UUID owner, String status, Map<String, Object> result) throws Exception {
        jdbc.update("UPDATE ai_request_leases SET status=?,result=?::jsonb,expires_at=now()+interval '5 seconds' WHERE request_key=? AND owner=? AND status='RUNNING'",
                status, mapper.writeValueAsString(result), key, owner);
    }

    private Map<String, Object> waitFor(Callable<Map<String, Object>> waiting) throws Exception {
        if (!waiters.tryAcquire()) {
            throw new IllegalStateException(BUSY);
        }
        String actor = identity.current();
        AtomicInteger personal = personalWaiters.compute(actor, (k, count) -> {
            if (count == null) {
                count = new AtomicInteger();
            }
            count.incrementAndGet();
            return count;
        });
        try {
            if (personal.get() > 2) {
                throw new IllegalStateException("You already have AI requests waiting. Try again later.");
            }
            return waiting.call();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(BUSY, ex);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw new IllegalStateException(BUSY, ex);
        } catch (TimeoutException ex) {
            throw new IllegalStateException("AI took too long. Try again later.", ex);
        } finally {
            personalWaiters.computeIfPresent(actor, (k, count) -> count.decrementAndGet() == 0 ? null : count);
            waiters.release();
        }
    }

    private Map<String, Object> awaitRemote(String key) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(100).toNanos();
        while (System.nanoTime() < deadline) {
            var rows = jdbc.queryForList("SELECT status,result::text AS result FROM ai_request_leases WHERE request_key=? AND expires_at>now()", key);
            if (rows.isEmpty()) {
                throw new IllegalStateException(BUSY);
            }
            var row = rows.get(0);
            if (!"RUNNING".equals(row.get("status"))) {
                return mapper.readValue((String) row.get("result"), new TypeReference<Map<String, Object>>() {
                });
            }
            Thread.sleep(250);
        }
        throw new IllegalStateException("AI took too long. Try again later.");
    }

    public void maintainLeases() {
        owned.forEach((key, owner) -> jdbc.update("UPDATE ai_request_leases SET expires_at=now()+interval '3 minutes' WHERE request_key=? AND owner=? AND status='RUNNING'", key, owner));
        jdbc.update("DELETE FROM ai_request_leases WHERE expires_at<now()-interval '5 minutes'");
    }

    @PreDestroy
    public void close() {
        renewals.shutdownNow();
    }

    static Map<String, Object> publicFailure(Exception ex) {
        if (ex instanceof AiRateLimitException) {
            return Map.of("status", "FAILED", "error", publicMessage(ex),
                    "code", "AI_RATE_LIMITED", "retryAfterMs", AiRateLimitException.RETRY_AFTER_MS);
        }
        return Map.of("status", "FAILED", "error", publicMessage(ex));
    }

    static String publicMessage(Exception ex) {
        if (ex instanceof com.fasterxml.jackson.core.JsonProcessingException) {
            return GeminiLlmProvider.INVALID_RESPONSE;
        }
        String message = ex.getMessage() == null ? "AI unavailable. Try again later." : ex.getMessage();
        if (ex instanceof GeminiUnavailableException || message.contains("503")) {
            return BUSY;
        }
        if (message.contains("429")) {
            return "AI quota reached. Try again later.";
        }
        if (ex instanceof java.net.http.HttpTimeoutException) {
            return "AI took too long. Try again later.";
        }
        if (ex instanceof java.time.format.DateTimeParseException) {
            return "Choose a valid date range";
        }
        if (ex instanceof org.springframework.dao.DataAccessException) {
            return BUSY;
        }
        return ExplicitAiService.bounded(message, 600);
    }
}
