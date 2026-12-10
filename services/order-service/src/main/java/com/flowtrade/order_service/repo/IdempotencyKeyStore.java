package com.flowtrade.order_service.repo;

import java.util.HashMap;
import java.util.Map;

import org.springframework.stereotype.Repository;

import com.flowtrade.order_service.domain.order.IdempotencyKey;

@Repository
public class IdempotencyKeyStore<T> implements KeyStoreDB<IdempotencyKey, T>{
  private  final KeyStoreDB<IdempotencyKey, T> store;
  
  public IdempotencyKeyStore(KeyStoreDB<IdempotencyKey, T> keyStoreDB){
    this.store = keyStoreDB;
  }
}
