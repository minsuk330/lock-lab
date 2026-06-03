package com.lock.lab;

import com.lock.lab.service.OptimisticStockService;
import com.lock.lab.support.ConcurrencyRunner;
import com.lock.lab.support.RunResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class OptimisticStockTest extends ConcurrencyTestSupport {

    @Autowired
    OptimisticStockService service;

    @Test
    void drainAcrossPoolSizes() {
        for (int pool : POOL_SIZES) {
            Long id = seedStock(INITIAL_STOCK);
            RunResult r = ConcurrencyRunner.drain("optimistic", pool, (int) INITIAL_STOCK,
                    () -> service.decrement(id));
            System.out.println(r.pretty());
            // 낙관락은 고경쟁에서 포기(exhausted) 가능 → 완전 소진 보장 X. oversell만 HARD 검증.
            assertNoOversell(id, INITIAL_STOCK, r);
        }
    }

    @Test
    void burstAcrossRequestCounts() {
        for (int req : BURST_REQUEST_COUNTS) {
            Long id = seedStock(BURST_STOCK);
            RunResult r = ConcurrencyRunner.burst("optimistic", req, (int) BURST_STOCK,
                    () -> service.decrement(id));
            System.out.println(r.pretty());
            // 낙관락 burst는 경쟁 실패(요청 실패율) 발생이 정상 — oversell만 HARD 검증.
            assertNoOversell(id, BURST_STOCK, r);
        }
    }
}
