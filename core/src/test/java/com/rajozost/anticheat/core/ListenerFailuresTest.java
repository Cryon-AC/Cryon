package com.rajozost.anticheat.core;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ListenerFailuresTest {

    @AfterEach
    void uninstall() {
        ListenerFailures.install(null);
    }

    @Test
    void handlerGetsExceptionsAndStackOverflows() {
        AtomicReference<Throwable> seen = new AtomicReference<>();
        ListenerFailures.install((listener, failure) -> seen.set(failure));
        RuntimeException exception = new IllegalStateException("listener bug");
        ListenerFailures.failed(this, exception);
        assertSame(exception, seen.get());
        StackOverflowError overflow = new StackOverflowError();
        ListenerFailures.failed(this, overflow);
        assertSame(overflow, seen.get());
    }

    @Test
    void virtualMachineErrorsAreThrownOnEvenWithAHandler() {
        AtomicReference<Throwable> seen = new AtomicReference<>();
        ListenerFailures.install((listener, failure) -> seen.set(failure));
        OutOfMemoryError oom = new OutOfMemoryError("test");
        assertSame(oom, assertThrows(OutOfMemoryError.class, () -> ListenerFailures.failed(this, oom)));
        InternalError internal = new InternalError("test");
        assertSame(internal, assertThrows(InternalError.class, () -> ListenerFailures.failed(this, internal)));
        assertSame(null, seen.get());
    }
}
