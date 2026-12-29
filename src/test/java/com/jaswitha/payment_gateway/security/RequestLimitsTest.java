package com.jaswitha.payment_gateway.security;

import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class RequestLimitsTest {
    @Test
    void concurrentCallsShareOneBudgetAndWindowResets() {
        var window = new RequestLimits.Window();
        long allowed = IntStream.range(0,100).parallel().filter(i -> window.acquire(5,0)==0).count();
        assertThat(allowed).isEqualTo(5);
        assertThat(window.acquire(5,TimeUnit.MILLISECONDS.toNanos(59001))).isOne();
        assertThat(window.acquire(5,TimeUnit.SECONDS.toNanos(60))).isZero();
    }
}
