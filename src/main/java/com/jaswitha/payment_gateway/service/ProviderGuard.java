package com.jaswitha.payment_gateway.service;

import com.jaswitha.payment_gateway.service.ExternalBankService.Order;
import com.jaswitha.payment_gateway.service.ExternalBankService.Outcome;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.*;

/** One permission and deadline cover the entire lookup/submit attempt. */
@Service
public class ProviderGuard {
    private final ExternalBankService bank;
    private final ThreadPoolExecutor pool;
    private final CircuitBreaker breaker;
    private final long timeoutMs;

    enum Reason { CONFIRMED, TIMEOUT, TRANSIENT, INTERRUPTED, CIRCUIT_OPEN, BUSY, UNRESOLVED, INVALID }

    record Result(Outcome outcome, Reason reason) {
        boolean deferred() {
            return reason == Reason.CIRCUIT_OPEN || reason == Reason.BUSY;
        }
    }

    public ProviderGuard(ExternalBankService bank,
                         @Value("${payments.provider.workers:4}") int workers,
                         @Value("${payments.provider.timeout-ms:2000}") long timeoutMs,
                         @Value("${payments.provider.open-ms:15000}") long openMs) {
        if (timeoutMs < 1 || timeoutMs >= 25000 || workers < 1 || openMs < 1) {
            throw new IllegalArgumentException("Invalid provider limits");
        }
        this.bank = bank;
        this.timeoutMs = timeoutMs;
        // No waiting queue or caller-runs fallback. A stuck task keeps its slot.
        pool = new ThreadPoolExecutor(workers, workers, 0, TimeUnit.SECONDS,
                new SynchronousQueue<>(), Thread.ofPlatform().daemon().name("bank-", 0).factory());
        breaker = CircuitBreaker.of("bank", CircuitBreakerConfig.custom()
                .slidingWindowSize(10).minimumNumberOfCalls(4)
                .failureRateThreshold(50).slowCallDurationThreshold(Duration.ofMillis(timeoutMs))
                .waitDurationInOpenState(Duration.ofMillis(openMs))
                .permittedNumberOfCallsInHalfOpenState(2)
                .maxWaitDurationInHalfOpenState(Duration.ofMillis(timeoutMs * 3))
                .build());
    }

    Result execute(Order order, boolean lookupFirst, boolean maySubmit) {
        if (!breaker.tryAcquirePermission()) return uncertain(Reason.CIRCUIT_OPEN);
        long start = System.nanoTime();
        Future<Outcome> future;
        try {
            future = pool.submit(() -> {
                Outcome previous = lookupFirst ? bank.lookup(order) : Outcome.ABSENT;
                if (previous != Outcome.ABSENT || !maySubmit) return previous;
                // A provider may ignore cancellation during lookup. Don't start a late submission.
                if (Thread.currentThread().isInterrupted()
                        || System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(timeoutMs)) {
                    throw new TimeoutException();
                }
                return bank.submit(order);
            });
        } catch (RejectedExecutionException busy) {
            breaker.releasePermission();
            return uncertain(Reason.BUSY);
        }
        try {
            Outcome outcome = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (outcome == null || outcome == Outcome.UNKNOWN) {
                return failure(start, new IllegalStateException("Unverified provider decision"), Reason.UNRESOLVED);
            }
            // A business decline is a valid reply from a healthy provider.
            breaker.onSuccess(System.nanoTime() - start, TimeUnit.NANOSECONDS);
            return new Result(outcome, outcome == Outcome.ABSENT ? Reason.UNRESOLVED : Reason.CONFIRMED);
        } catch (TimeoutException timeout) {
            future.cancel(true);
            return failure(start, timeout, Reason.TIMEOUT);
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            breaker.releasePermission();
            return uncertain(Reason.INTERRUPTED);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            Reason reason = cause instanceof IllegalArgumentException || cause instanceof DataIntegrityViolationException
                    ? Reason.INVALID : cause instanceof TimeoutException ? Reason.TIMEOUT : Reason.TRANSIENT;
            return failure(start, cause, reason);
        }
    }

    private Result failure(long start, Throwable cause, Reason reason) {
        breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, cause);
        return uncertain(reason);
    }

    private Result uncertain(Reason reason) {
        return new Result(Outcome.UNKNOWN, reason);
    }

    @PreDestroy
    public void close() {
        pool.shutdownNow();
    }
}
