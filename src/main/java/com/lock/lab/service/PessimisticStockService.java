package com.lock.lab.service;

import com.lock.lab.domain.Stock;
import com.lock.lab.repository.StockRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 비관적 락 차감. {@code SELECT ... FOR UPDATE}로 row를 잠근 뒤 조회→검사→차감을
 * 한 트랜잭션 안에서 수행. 락은 커밋 시 해제된다. 락 타임아웃은 Spring 데이터 접근
 * 예외로 전파된다.
 */
@Service
@RequiredArgsConstructor
public class PessimisticStockService implements StockService {

    private final StockRepository stockRepository;

    @Override
    @Transactional
    public DecrementResult decrement(Long stockId) {
        Stock stock = stockRepository.findByIdForUpdate(stockId)
                .orElseThrow(() -> new IllegalArgumentException("Stock not found: " + stockId));
        return stock.decrease() ? DecrementResult.success(0) : DecrementResult.soldOut();
    }
}
