package com.arctic.backend_for_arctic_team.metrics.service.analytics.gigachat_implementation.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GigaChatResilienceTest {
    private final List<Duration> delays = new ArrayList<>();
    private long time;
    private final GigaChatResilience resilience = new GigaChatResilience(
            TransientFailure.class::isInstance, () -> time, delays::add);

    @Test
    void retriesTransientFailureWithExponentialDelay() {
        AtomicInteger attempts = new AtomicInteger();
        String result = resilience.execute(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw new TransientFailure();
            }
            return "summary";
        });

        assertEquals("summary", result);
        assertEquals(3, attempts.get());
        assertEquals(List.of(Duration.ofMillis(250), Duration.ofMillis(500)), delays);
    }

    @Test
    void ignoresPermanentFailuresAndDoesNotRetryThem() {
        for (int request = 0; request < 6; request++) {
            assertThrows(IllegalArgumentException.class, () -> resilience.execute(() -> {
                throw new IllegalArgumentException();
            }));
        }

        assertTrue(delays.isEmpty());
        assertEquals("available", resilience.execute(() -> "available"));
    }

    @Test
    void opensAfterFiveCompletedOperationsAtFailureThresholdAndClosesAfterProbe() {
        exhaustRetry();
        exhaustRetry();
        assertEquals("success", resilience.execute(() -> "success"));
        exhaustRetry();
        assertEquals("success", resilience.execute(() -> "success"));
        assertThrows(GigaChatResilience.CircuitOpenException.class, () -> resilience.execute(() -> "blocked"));
        assertEquals(6, delays.size());

        time = Duration.ofSeconds(30).toNanos();
        assertEquals("probe", resilience.execute(() -> "probe"));
        assertEquals("available", resilience.execute(() -> "available"));
    }

    @Test
    void admitsOneProbeAfterCooldownAndReopensIfItFails() throws Exception {
        for (int request = 0; request < 5; request++) {
            exhaustRetry();
        }
        time = Duration.ofSeconds(30).toNanos();

        try (var executor = Executors.newSingleThreadExecutor()) {
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            var probe = executor.submit(() -> resilience.execute(() -> {
                started.countDown();
                await(release);
                throw new TransientFailure();
            }));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertThrows(GigaChatResilience.CircuitOpenException.class, () -> resilience.execute(() -> "blocked"));
            } finally {
                release.countDown();
            }
            assertTrue(assertThrows(ExecutionException.class, () -> probe.get(5, TimeUnit.SECONDS))
                    .getCause() instanceof TransientFailure);
        }

        assertThrows(GigaChatResilience.CircuitOpenException.class, () -> resilience.execute(() -> "blocked"));
        time = Duration.ofSeconds(60).toNanos();
        assertEquals("recovered", resilience.execute(() -> "recovered"));
    }

    @Test
    void preservesInterruptionAndStopsRetrying() {
        GigaChatResilience interruptible = new GigaChatResilience(
                TransientFailure.class::isInstance, () -> time, delay -> { throw new InterruptedException(); });
        AtomicInteger attempts = new AtomicInteger();

        try {
            assertThrows(GigaChatResilience.RetryInterruptedException.class, () -> interruptible.execute(() -> {
                attempts.incrementAndGet();
                throw new TransientFailure();
            }));
            assertEquals(1, attempts.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private void exhaustRetry() {
        assertThrows(TransientFailure.class, () -> resilience.execute(() -> {
            throw new TransientFailure();
        }));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static final class TransientFailure extends RuntimeException {
    }
}
