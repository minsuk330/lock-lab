package com.lock.lab.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 재고 카운터. 동시성 실험 대상 단일 row.
 *
 * <p>{@code version} 컬럼은 낙관적 락에서만 사용한다. 비관적 락은 무시하고,
 * 원자적 업데이트는 bulk UPDATE에서 명시적으로 version을 증가시켜 일관성을 유지한다.
 */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Stock {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long productId;

    private Long quantity;

    @Version
    private Long version;

    public Stock(Long productId, Long quantity) {
        this.productId = productId;
        this.quantity = quantity;
    }

    /**
     * 재고 1 차감. 차감 가능하면 true, 품절(재고 0)이면 false.
     * dirty checking 기반(낙관적/비관적 락 공용).
     */
    public boolean decrease() {
        if (quantity <= 0) {
            return false;
        }
        quantity -= 1;
        return true;
    }
}
