package com.jaswitha.payment_gateway.service;

import java.util.UUID;

public record PaymentStatus(UUID paymentId, String status) {
    public int httpStatus() {
        return switch (status) {
            case "SUCCEEDED" -> 200;
            case "DECLINED" -> 422;
            default -> 202;
        };
    }
}
