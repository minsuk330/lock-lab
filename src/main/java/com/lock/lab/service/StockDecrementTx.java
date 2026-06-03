package com.lock.lab.service;

import com.lock.lab.domain.Stock;
import com.lock.lab.repository.StockRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 낙관적 락 차감의 트랜잭션 단위. {@link OptimisticStockService}의 retry 래퍼와
 * <b>별도 빈</b>으로 분리한다 — 같은 클래스 내 self-invocation은 Spring AOP 프록시를
 * 거치지 않아 {@code @Transactional}이 적용되지 않기 때문.
 *
 * <p>{@code REQUIRES_NEW}로 매 시도마다 새 트랜잭션을 연다. 커밋 시점에 @Version
 * 불일치가 감지되면 {@code ObjectOptimisticLockingFailureException}이 발생한다.
 */
@Service
@RequiredArgsConstructor
public class StockDecrementTx {

    private final StockRepository stockRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean decrementOnce(Long stockId) {
        Stock stock = stockRepository.findById(stockId)
                .orElseThrow(() -> new IllegalArgumentException("Stock not found: " + stockId));
        // dirty checking → 커밋 시 UPDATE ... WHERE id = ? AND version = ?
        return stock.decrease();
    }
}
