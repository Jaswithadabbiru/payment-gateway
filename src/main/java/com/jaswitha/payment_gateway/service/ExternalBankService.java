package com.jaswitha.payment_gateway.service;

import org.springframework.stereotype.Service;

@Service
public class ExternalBankService {

    public void processPayment() {

        // Simulate external system instability
        if (Math.random() < 0.3) {
            throw new RuntimeException(
                    "External ledger system unavailable");
        }
    }
}