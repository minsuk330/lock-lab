package com.lock.lab.service;

import com.lock.lab.repository.StockRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 원자적 업데이트 차감. 앱 레벨 락 없이 DB 조건부 단일 UPDATE로 원자성을 확보한다.
 * 엔티티 로딩이 없어 가장 가볍다. {@code @Modifying} 쿼리는 트랜잭션을 요구하므로
 * {@code @Transactional}을 둔다.
 */
@Service
@RequiredArgsConstructor
public class AtomicStockService implements StockService {

    private final StockRepository stockRepository;

    @Override
    @Transactional
    public DecrementResult decrement(Long stockId) {
        int updated = stockRepository.decrementIfAvailable(stockId);
        return updated == 1 ? DecrementResult.success(0) : DecrementResult.soldOut();
    }
}
