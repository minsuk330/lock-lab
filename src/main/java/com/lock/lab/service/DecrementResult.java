package com.lock.lab.service;

/**
 * 단일 차감 결과. {@code retries}는 낙관적 락에서 성공까지 발생한 충돌 재시도 횟수
 * (그 외 방식은 0).
 */
public record DecrementResult(Status status, int retries) {

    public enum Status {
        SUCCESS,
        SOLD_OUT
    }

    public static DecrementResult success(int retries) {
        return new DecrementResult(Status.SUCCESS, retries);
    }

    public static DecrementResult soldOut() {
        return new DecrementResult(Status.SOLD_OUT, 0);
    }

    public boolean isSuccess() {
        return status == Status.SUCCESS;
    }
}
