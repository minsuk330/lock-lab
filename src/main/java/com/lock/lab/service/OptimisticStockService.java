package com.lock.lab.service;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;

import lombok.RequiredArgsConstructor;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;

/**
 * 낙관적 락 차감. retry 래퍼이며 <b>자신은 트랜잭션을 갖지 않는다</b>
 * (rollback-only 트랜잭션 재사용 방지). 차감 단위는 {@link StockDecrementTx}에 위임하고,
 * 충돌 시 bounded retry + 마이크로초 지수 backoff로 흡수한다.
 *
 * <p>backoff는 {@code Thread.sleep(ms)}가 아니라 {@link LockSupport#parkNanos} µs 단위를 쓴다.
 * hot row 고경쟁에서 수백 스레드가 동시에 ms 단위로 자면 throughput이 붕괴하기 때문
 * (ms sleep 시 측정 ~25건/초 → µs backoff로 수십~수백 배 개선).
 */
@Service
@RequiredArgsConstructor
public class OptimisticStockService implements StockService {

    static final int MAX_RETRIES = 100;
    private static final long BASE_BACKOFF_NANOS = 1_000L;   // 1µs
    private static final long MAX_BACKOFF_NANOS = 100_000L;  // 100µs 상한

    private final StockDecrementTx tx;

    @Override
    public DecrementResult decrement(Long stockId) {
        int retries = 0;
        while (true) {
            try {
                boolean decreased = tx.decrementOnce(stockId);
                return decreased ? DecrementResult.success(retries) : DecrementResult.soldOut();
            } catch (ObjectOptimisticLockingFailureException e) {
                retries++;
                if (retries > MAX_RETRIES) {
                    throw new OptimisticLockConflictExhaustedException(retries);
                }
                backoff(retries);
            }
        }
    }

    /**
     * 마이크로초 단위 지수 backoff + jitter. 상한 {@value #MAX_BACKOFF_NANOS}ns.
     * thundering herd는 완화하되 ms sleep으로 인한 직렬화는 피한다.
     */
    private void backoff(int attempt) {
        int shift = Math.min(attempt - 1, 7);                       // 2^0 .. 2^7
        long ceiling = Math.min(MAX_BACKOFF_NANOS, BASE_BACKOFF_NANOS << shift);
        long nanos = ThreadLocalRandom.current().nextLong(ceiling + 1);
        if (nanos > 0) {
            LockSupport.parkNanos(nanos);
        }
    }
}
