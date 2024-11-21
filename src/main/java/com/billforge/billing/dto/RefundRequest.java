package com.billforge.billing.dto;

import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RefundRequest {

    /**
     * Amount to refund in USD (whole USD, not cents).
     * null or 0 → refund the full remaining amount.
     * Positive value → partial refund; rejected if it exceeds the amount
     * still refundable after previous partial refunds.
     */
    @Min(value = 0, message = "Refund amount must be zero (full refund) or a positive value")
    private Long amount;

    private String reason;
}
