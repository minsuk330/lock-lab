package com.lock.lab.service;

/**
 * 재고 차감 전략 공통 인터페이스. 낙관적/비관적/원자적 구현이 동일 시그니처를 가져
 * 동시성 실험에서 같은 조건으로 비교할 수 있다.
 */
public interface StockService {

    /**
     * 재고 1 차감 시도.
     *
     * <p>품절은 정상 비즈니스 실패로 {@link DecrementResult.Status#SOLD_OUT} 반환.
     * 낙관락 retry 초과는 {@link OptimisticLockConflictExhaustedException},
     * 비관락 타임아웃 등은 Spring 데이터 접근 예외로 전파된다(호출 측에서 분류).
     */
    DecrementResult decrement(Long stockId);
}
