package com.lock.lab.service;

/**
 * 낙관적 락 재시도 한도를 초과했을 때 던진다. 호출 측에서 {@code lockConflictExhausted}
 * 실패 유형으로 집계한다.
 */
public class OptimisticLockConflictExhaustedException extends RuntimeException {

    public OptimisticLockConflictExhaustedException(int attempts) {
        super("Optimistic lock retry exhausted after " + attempts + " attempts");
    }
}
