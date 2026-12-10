package com.flowtrade.order_service.entity;

import java.time.Instant;
import java.util.UUID;

import com.flowtrade.order_service.domain.order.IdempotencyKey;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "order_idempotency_keys")
public class OrderIdempotencyEntity {

  @Id
  private IdempotencyKey id;

  @Column(name = "idempotency_key", nullable = false, unique = true, length = 255)
  private String idempotencyKey;

  @Column(name = "request_hash", nullable = false, length = 64)
  private String requestHash;

  @Column(name = "owner_token", nullable = false)
  private UUID ownerToken;

  @Column(name = "owner_instance", nullable = false)
  private String ownerInstance;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false)
  private IdempotencyKeyStatus status;

  @Column(name = "response", columnDefinition = "jsonb")
  private String response;

  @Column(name = "http_status")
  private Short httpStatus;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "lease_until")
  private Instant leaseUntil;

  @Column(name = "retry_count")
  private Integer retryCount;

  @Column(name = "expires_at", nullable = false)
  private Instant expiresAt;

}
