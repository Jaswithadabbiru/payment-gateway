package com.jaswitha.payment_gateway.service;

import com.jaswitha.payment_gateway.service.ExternalBankService.Order;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import static com.jaswitha.payment_gateway.service.ExternalBankService.Outcome.*;
import static com.jaswitha.payment_gateway.service.ProviderGuard.Reason.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ProviderGuardTest {
    private final ExternalBankService bank = mock(ExternalBankService.class);
    private final Order order = new Order(UUID.randomUUID(),1,2,BigDecimal.ONE,"INR");
    private ProviderGuard guard;

    @AfterEach void close() { if (guard != null) guard.close(); }

    @Test
    void openCircuitBlocksCallsAndTwoSuccessfulProbesRestoreTraffic() {
        guard = new ProviderGuard(bank,4,2000,500);
        when(bank.submit(order)).thenThrow(new RuntimeException("offline"));
        for (int i=0;i<4;i++) assertThat(guard.execute(order,false,true).reason()).isEqualTo(TRANSIENT);
        assertThat(guard.execute(order,false,true).reason()).isEqualTo(CIRCUIT_OPEN);
        verify(bank,times(4)).submit(order);
        doReturn(ACCEPTED).when(bank).submit(order);
        org.awaitility.Awaitility.await().atMost(4,TimeUnit.SECONDS).until(() ->
                guard.execute(order,false,true).outcome() == ACCEPTED);
        assertThat(guard.execute(order,false,true).outcome()).isEqualTo(ACCEPTED);
        assertThat(guard.execute(order,false,true).outcome()).isEqualTo(ACCEPTED);
        verify(bank,times(7)).submit(order);
    }

    @Test
    void businessDeclinesNeverTripCircuit() {
        guard = new ProviderGuard(bank,4,2000,10000);
        when(bank.submit(order)).thenReturn(DECLINED);
        for (int i=0;i<12;i++) assertThat(guard.execute(order,false,true).outcome()).isEqualTo(DECLINED);
    }

    @Test
    void timeoutDoesNotFreeAThreadThatIsStillRunningOrSubmitAfterLateLookup() throws Exception {
        guard = new ProviderGuard(bank,1,250,10000);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        when(bank.lookup(order)).thenAnswer(call -> {
            while (release.getCount() != 0) {
                try { release.await(); } catch (InterruptedException ignored) { /* simulated stuck I/O */ }
            }
            finished.countDown();
            return ABSENT;
        });
        try {
            assertThat(guard.execute(order,true,true).reason()).isEqualTo(TIMEOUT);
            assertThat(guard.execute(order,false,true).reason()).isEqualTo(BUSY);
        } finally {
            release.countDown();
        }
        assertThat(finished.await(2,TimeUnit.SECONDS)).isTrue();
        verify(bank,after(100).never()).submit(any());
    }

    @Test
    void backoffIsBoundedEvenForLargeAttemptCounts() {
        for (int i=1;i<=4;i++) {
            for (int sample=0;sample<50;sample++) {
                assertThat(PaymentWorker.retryDelayMs(i)).isBetween(500 << i,1000 << i);
            }
        }
        assertThat(PaymentWorker.retryDelayMs(Integer.MAX_VALUE)).isBetween(16000,32000);
    }
}
