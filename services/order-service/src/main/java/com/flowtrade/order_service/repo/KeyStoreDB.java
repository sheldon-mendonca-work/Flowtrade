package com.flowtrade.order_service.repo;

import org.springframework.data.jpa.repository.JpaRepository;

public interface KeyStoreDB<T, U>  extends JpaRepository<T, U>{
}
