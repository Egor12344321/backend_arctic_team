package com.arctic.backend_for_arctic_team.metrics.service.analytics.gigachat_implementation.service;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

final class GigaChatResilience {
    private static final int MAX_ATTEMPTS = 3;
    private static final Duration INITIAL_DELAY = Duration.ofMillis(250);
    private static final Duration OPEN_PERIOD = Duration.ofSeconds(30);
    private static final int WINDOW_SIZE = 10;
    private static final int MINIMUM_CALLS = 5;

    private final Predicate<RuntimeException> isTransient;
    private final LongSupplier nanoTime;
    private final Sleeper sleeper;
    private final Deque<Boolean> failures = new ArrayDeque<>(WINDOW_SIZE);

    private State state = State.CLOSED;
    private long openedAt;
    private long generation;

    GigaChatResilience(Predicate<RuntimeException> isTransient) {
        this(isTransient, System::nanoTime, Thread::sleep);
    }

    GigaChatResilience(Predicate<RuntimeException> isTransient, LongSupplier nanoTime, Sleeper sleeper) {
        this.isTransient = isTransient;
        this.nanoTime = nanoTime;
        this.sleeper = sleeper;
    }

    <T> T execute(Supplier<T> operation) {
        long permit = acquire();
        T response;
        try {
            response = runWithRetry(operation);
        } catch (RuntimeException failure) {
            if (isTransient.test(failure)) {
                record(permit, true);
            } else {
                releaseProbe(permit);
            }
            throw failure;
        } catch (Error failure) {
            releaseProbe(permit);
            throw failure;
        }
        record(permit, false);
        return response;
    }

    private <T> T runWithRetry(Supplier<T> operation) {
        Duration delay = INITIAL_DELAY;
        for (int attempt = 1; ; attempt++) {
            try {
                return operation.get();
            } catch (RuntimeException failure) {
                if (attempt == MAX_ATTEMPTS || !isTransient.test(failure)) {
                    throw failure;
                }
                try {
                    sleeper.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new RetryInterruptedException(interrupted);
                }
                delay = delay.multipliedBy(2);
            }
        }
    }

    private synchronized long acquire() {
        if (state == State.PROBING
                || (state == State.OPEN && nanoTime.getAsLong() - openedAt < OPEN_PERIOD.toNanos())) {
            throw new CircuitOpenException();
        }
        if (state == State.OPEN) {
            state = State.PROBING;
        }
        return generation;
    }

    private synchronized void record(long permit, boolean failed) {
        // A late completion from before the circuit opened cannot decide its new state.
        if (permit != generation) {
            return;
        }
        if (state == State.PROBING) {
            if (failed) {
                open();
            } else {
                failures.clear();
                state = State.CLOSED;
                generation++;
            }
            return;
        }
        if (failures.size() == WINDOW_SIZE) {
            failures.removeFirst();
        }
        failures.addLast(failed);
        long failureCount = failures.stream().filter(Boolean::booleanValue).count();
        if (failures.size() >= MINIMUM_CALLS && failureCount * 2 >= failures.size()) {
            open();
        }
    }

    private synchronized void releaseProbe(long permit) {
        if (permit == generation && state == State.PROBING) {
            state = State.OPEN;
        }
    }

    private void open() {
        state = State.OPEN;
        openedAt = nanoTime.getAsLong();
        generation++;
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration delay) throws InterruptedException;
    }

    private enum State {
        CLOSED, OPEN, PROBING
    }

    static final class CircuitOpenException extends RuntimeException {
    }

    static final class RetryInterruptedException extends RuntimeException {
        RetryInterruptedException(InterruptedException cause) {
            super(cause);
        }
    }
}
