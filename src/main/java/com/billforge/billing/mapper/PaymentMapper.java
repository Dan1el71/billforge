package com.billforge.billing.mapper;

import com.billforge.billing.dto.PaymentResponse;
import com.billforge.billing.entity.Payment;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface PaymentMapper {

    @Mapping(target = "id", source = "id")
    @Mapping(target = "invoiceId", source = "invoiceId")
    @Mapping(target = "amount", source = "amount")
    @Mapping(target = "currency", source = "currency")
    @Mapping(target = "status", source = "status")
    @Mapping(target = "paymentMethod", source = "paymentMethod")
    @Mapping(target = "stripePaymentIntentId", source = "stripePaymentIntentId")
    @Mapping(target = "failureCode", source = "failureCode")
    @Mapping(target = "failureMessage", source = "failureMessage")
    @Mapping(target = "retryCount", source = "retryCount")
    @Mapping(target = "nextRetryAt", source = "nextRetryAt")
    @Mapping(target = "paidAt", source = "paidAt")
    @Mapping(target = "refundedAmount", source = "refundedAmount")
    @Mapping(target = "createdAt", source = "createdAt")
    PaymentResponse toResponse(Payment entity);
}
