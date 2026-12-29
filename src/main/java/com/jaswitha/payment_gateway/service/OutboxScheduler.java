package com.jaswitha.payment_gateway.service;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "payments.scheduler", matchIfMissing = true)
@RequiredArgsConstructor
public class OutboxScheduler {
    private final PaymentWorker worker;

    @Scheduled(fixedDelay = 1000)
    public void poll() {
        worker.sweep();
    }
}
