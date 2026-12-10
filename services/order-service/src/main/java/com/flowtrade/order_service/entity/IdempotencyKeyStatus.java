package com.flowtrade.order_service.entity;

public enum IdempotencyKeyStatus {
  PENDING,
  PROCESSING,
  COMPLETED,
  FAILED
}
