package com.lock.lab.repository;

import java.util.Optional;

import com.lock.lab.domain.Stock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StockRepository extends JpaRepository<Stock, Long> {

    /**
     * 비관적 락 조회. {@code SELECT ... FOR UPDATE} 로 row 배타 잠금을
     * 트랜잭션 종료까지 유지한다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Stock s where s.id = :id")
    Optional<Stock> findByIdForUpdate(@Param("id") Long id);

    /**
     * 원자적 조건부 차감. 앱 레벨 락 없이 DB 단일 UPDATE로 원자성 확보.
     * bulk UPDATE는 @Version을 자동 증가시키지 않으므로 version도 명시적으로 올린다.
     *
     * @return 영향받은 row 수. 1이면 차감 성공, 0이면 품절.
     */
    @Modifying
    @Query("update Stock s set s.quantity = s.quantity - 1, s.version = s.version + 1 "
            + "where s.id = :id and s.quantity >= 1")
    int decrementIfAvailable(@Param("id") Long id);
}
