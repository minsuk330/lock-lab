package com.lock.lab;

import com.lock.lab.domain.Stock;
import com.lock.lab.repository.StockRepository;
import com.lock.lab.support.RunResult;
import org.junit.jupiter.api.Assertions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * 동시성 테스트 공통 베이스. Testcontainers MySQL(버전 고정)을 띄우고,
 * test 프로파일로 SQL 로깅을 끈다. 재고 seed/조회와 정합성 공통 검증을 제공한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
abstract class ConcurrencyTestSupport {

    static final long INITIAL_STOCK = 10000;

    /** drain: 실험할 스레드 풀(동시성) 크기. */
    static final int[] POOL_SIZES = {100, 500, 1000, 3000};

    /** burst: 스레드당 1회 차감 시 동시 요청 수(=스레드 수). */
    static final int[] BURST_REQUEST_COUNTS = {50, 100, 200, 500, 1000};

    /** burst 재고 — 최대 요청 수보다 충분히 커서 품절 없이 경쟁 실패만 측정. */
    static final long BURST_STOCK = 20000;

    @Autowired
    StockRepository stockRepository;

    /** 재고를 주어진 수량으로 초기화하고 id 반환. 테스트 간 데이터 격리. */
    protected Long seedStock(long quantity) {
        stockRepository.deleteAll();
        Stock saved = stockRepository.saveAndFlush(new Stock(1L, quantity));
        return saved.getId();
    }

    protected long remaining(Long stockId) {
        return stockRepository.findById(stockId).orElseThrow().getQuantity();
    }

    /**
     * 모든 락 방식이 만족해야 하는 HARD 정합성 불변식 (포기 허용).
     * <ul>
     *   <li>oversell 없음: 최종재고 == 초기 - 성공</li>
     *   <li>최종재고 &gt;= 0, 성공 &lt;= 초기재고</li>
     *   <li>예상치 못한 예외 없음</li>
     * </ul>
     * 고경쟁에서 일부 스레드가 포기하면 미소진 가능(성공 &lt; 초기재고) — 정합성 위반 아님.
     */
    protected void assertNoOversell(Long stockId, long initialStock, RunResult r) {
        long finalStock = remaining(stockId);
        Assertions.assertEquals(initialStock - r.successCount(), finalStock,
                "oversell/lost-update: 최종재고가 초기-성공과 불일치");
        Assertions.assertTrue(finalStock >= 0, "최종재고 음수(oversell)");
        Assertions.assertTrue(r.successCount() <= initialStock, "성공이 초기재고 초과");
        Assertions.assertEquals(0, r.exceptionCount(), "예상치 못한 예외 발생");
    }

    /**
     * 완전 소진까지 검증(낙관락 외 결정적 방식용). oversell 불변식 + 성공==초기재고 +
     * 포기/타임아웃 0.
     */
    protected void assertFullyDrained(Long stockId, long initialStock, RunResult r) {
        assertNoOversell(stockId, initialStock, r);
        Assertions.assertEquals((int) initialStock, r.successCount(),
                "완전 소진 실패: 성공 건수가 초기재고와 불일치");
        Assertions.assertEquals(0, r.lockConflictExhausted(), "재시도 소진(포기) 발생");
        Assertions.assertEquals(0, r.timeoutCount(), "락 타임아웃 발생");
    }

    /**
     * burst 결정적 방식(원자적/비관적)용 — 재고 충분하면 모든 요청 성공해야 한다.
     * oversell 불변식 + 성공==요청수 + 실패율 0 + 품절 0.
     */
    protected void assertAllRequestsSucceed(Long stockId, long stock, int requestCount, RunResult r) {
        assertNoOversell(stockId, stock, r);
        Assertions.assertEquals(requestCount, r.successCount(), "일부 요청 실패(결정적 방식인데)");
        Assertions.assertEquals(0, r.failCount(), "경쟁 실패 발생");
        Assertions.assertEquals(0, r.soldOutObserved(), "재고 부족(burst 재고 더 키워야)");
    }
}
