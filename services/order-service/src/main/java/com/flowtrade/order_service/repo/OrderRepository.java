package com.flowtrade.order_service.repo;

import org.springframework.data.jpa.repository.JpaRepository;

import com.flowtrade.order_service.domain.order.Order;
import com.flowtrade.order_service.domain.order.OrderId;

public interface OrderRepository extends JpaRepository<Order, OrderId>{
}
