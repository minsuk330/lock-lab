package com.lock.lab;

import com.lock.lab.service.AtomicStockService;
import com.lock.lab.support.ConcurrencyRunner;
import com.lock.lab.support.RunResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class AtomicStockTest extends ConcurrencyTestSupport {

    @Autowired
    AtomicStockService service;

    @Test
    void drainAcrossPoolSizes() {
        for (int pool : POOL_SIZES) {
            Long id = seedStock(INITIAL_STOCK);
            RunResult r = ConcurrencyRunner.drain("atomic", pool, (int) INITIAL_STOCK,
                    () -> service.decrement(id));
            System.out.println(r.pretty());
            assertFullyDrained(id, INITIAL_STOCK, r);
        }
    }

    @Test
    void burstAcrossRequestCounts() {
        for (int req : BURST_REQUEST_COUNTS) {
            Long id = seedStock(BURST_STOCK);
            RunResult r = ConcurrencyRunner.burst("atomic", req, (int) BURST_STOCK,
                    () -> service.decrement(id));
            System.out.println(r.pretty());
            assertAllRequestsSucceed(id, BURST_STOCK, req, r);
        }
    }
}
