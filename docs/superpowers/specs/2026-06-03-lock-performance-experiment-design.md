# Lock 성능 실험 — 설계 문서

작성일: 2026-06-03

## 1. 목적

재고 차감(stock decrement) 도메인에서 3가지 동시성 제어 방식을 **정합성**과 **성능** 두 축으로 비교한다.

- 낙관적 락 (Optimistic Lock)
- 비관적 락 (Pessimistic Lock)
- 원자적 업데이트 (Atomic Conditional Update)

동시 다발 요청 상황에서 각 방식이 race condition을 막는지(정합성), 그리고 처리시간/처리량이 어떻게 다른지(성능)를 측정한다.

## 2. 도메인

가장 단순한 동시성 테스트 대상으로 **단일 카운터(재고)** 를 선택한다. 단일 row, 단일 정수 컬럼이라 정합성 검증이 명확하다: `최종재고 == 초기재고 - 성공건수`.

### 엔티티

```
Stock {
  Long    id        (PK)
  Long    productId
  Long    quantity   // 남은 재고
  Long    version    // @Version, 낙관적 락 전용
}
```

세 방식이 동일한 `Stock` 엔티티를 공유한다. `@Version` 컬럼은 낙관적 락에서만 사용하고, 비관적 락·원자적 업데이트는 무시한다(존재해도 무방).

### 차감 규칙

- 요청 1건당 재고 1 차감.
- `quantity <= 0` 이면 차감 실패(품절).
- oversell(재고 음수) 절대 발생 금지 — 정합성 핵심 조건.

## 3. 락 3종 구현

각 방식은 별도 Service 클래스로 분리한다. 동일한 `Stock` 엔티티/테이블 사용.

| 방식 | 메커니즘 | 구현 |
|------|----------|------|
| 낙관적 락 | `@Version` 컬럼 검사. 커밋 시 버전 불일치 → `ObjectOptimisticLockingFailureException` → bounded retry | JPA dirty checking, `UPDATE ... WHERE id=? AND version=?` |
| 비관적 락 | row 배타 잠금을 트랜잭션 종료까지 유지 | `@Lock(PESSIMISTIC_WRITE)` 조회 = `SELECT ... FOR UPDATE` |
| 원자적 업데이트 | 앱 레벨 락 없음. DB 조건부 단일 UPDATE로 원자성 확보 | `@Modifying` 쿼리: `UPDATE stock SET quantity = quantity - 1 WHERE id = ? AND quantity >= 1` |

### 3.1 낙관적 락 — retry 정책

- 충돌 시 최대 **50회** 재시도.
- 재시도 간 짧은 backoff (예: 0~5ms 랜덤 jitter). 고정 sleep 대신 jitter로 thundering herd 완화.
- 50회 초과 시 예외 전파(실패로 집계).
- 재시도 횟수를 요청별로 기록 → 평균/최대 retry 지표로 집계.
- 주의: retry는 **트랜잭션 경계 밖**에서 수행한다. 트랜잭션 안에서 재시도하면 이미 rollback-only 마킹된 트랜잭션을 재사용하게 되어 동작하지 않는다. Service는 트랜잭션 단위 차감 메서드(`@Transactional`)를 별도로 두고, retry 래퍼가 그 메서드를 새 트랜잭션으로 반복 호출한다.

### 3.2 비관적 락

- `StockRepository`에 `@Lock(LockModeType.PESSIMISTIC_WRITE)` 가 붙은 `findByIdForUpdate(Long id)` 추가.
- 조회 → 검사 → 차감 전체가 하나의 `@Transactional` 안에서 수행. 락은 트랜잭션 커밋 시 해제.

### 3.3 원자적 업데이트

- `@Modifying @Query` 로 조건부 UPDATE 단일 실행.
- 반환값(affected rows)으로 성공/실패 판정: `1` 이면 성공, `0` 이면 품절.
- 엔티티 로딩 없음 → 가장 가벼움.

## 4. 측정 지표

### 정합성 (테스트 assertion)

- `최종 재고 == 초기재고 - 성공건수` (oversell 0 검증).
- `성공건수 + 실패건수 == 총 요청수`.
- 최종 재고 `>= 0`.

### 성능 (테스트 로그/리포트 출력)

- 총 처리시간: 전체 N개 요청 완료까지 경과 시간(ms).
- 처리량: req/s.
- 성공/실패 건수.
- 낙관적 락 전용: 요청당 평균 retry 횟수, 최대 retry 횟수.

## 5. 부하 발생 방식

JUnit 동시성 테스트로 Service 계층을 직접 동시 호출한다(HTTP 계층 제외).

### ConcurrencyRunner (공통 부하 유틸)

테스트 support 유틸. 3개 테스트가 재사용해 **동일 조건 비교**를 보장한다.

- `ExecutorService` (고정 스레드 풀)로 N개 작업 제출.
- `CountDownLatch` 2개:
  - `startLatch`: 모든 스레드가 준비될 때까지 대기 → 동시 발사 보장.
  - `doneLatch`: 전체 완료 대기.
- 각 작업은 주어진 차감 호출을 실행, 성공/실패/예외를 집계.
- 측정 결과를 담는 결과 객체 반환:
  ```
  RunResult {
    int  totalRequests
    int  successCount
    int  failCount
    long elapsedMillis
    double throughputPerSec
    // optional (낙관락):
    double avgRetry
    int    maxRetry
  }
  ```
- 시간 측정은 startLatch 해제 직전 ~ doneLatch 도달 사이로 한정.

### 테스트 파라미터

- 초기 재고: 100.
- 동시 요청 수: 100 / 300 / 1000 (여러 케이스).
- 스레드 풀 크기: 32 (고정, 전 방식 동일).

## 6. 프로젝트 구조

```
src/main/java/com/lock/lab/
  domain/Stock.java                  엔티티 (@Version 포함)
  repository/StockRepository.java    기본 + @Lock 조회 + 원자적 @Modifying 쿼리
  service/
    OptimisticStockService.java      retry 래퍼 + 트랜잭션 차감 메서드
    PessimisticStockService.java
    AtomicStockService.java

src/test/java/com/lock/lab/
  support/
    ConcurrencyRunner.java           ExecutorService + CountDownLatch, 지표 수집
    RunResult.java                   결과/지표 DTO
  OptimisticStockTest.java
  PessimisticStockTest.java
  AtomicStockTest.java
```

## 7. 인프라

- Spring Boot 4.0.6, Java 17, Spring Data JPA, MySQL.
- 테스트는 Testcontainers MySQL 사용(이미 `TestcontainersConfiguration` 설정됨).
- 각 테스트는 `@BeforeEach` 에서 재고를 초기값으로 리셋(데이터 격리).

## 8. 오류 처리

- 품절(재고 0): 정상적인 비즈니스 실패. 예외 대신 실패 카운트로 집계(낙관락/비관락은 검사 후 분기, 원자적은 affected rows 0).
- 낙관적 락 충돌: retry로 흡수. 50회 초과 시에만 실패 집계.
- 비관적 락 타임아웃: 발생 시 실패 집계(기본 락 타임아웃 사용, 별도 튜닝 없음).

## 9. 범위 밖 (YAGNI)

- REST 컨트롤러 / 외부 부하 도구(k6, JMeter).
- 분산 락(Redis 등).
- 다중 재고 상품, 주문/결제 도메인 확장.
- 데드락 시뮬레이션.

## 10. 성공 기준

- 3개 방식 모두 정합성 테스트 통과(oversell 0).
- 각 방식의 처리시간/처리량/실패율이 동일 조건에서 수집·비교 가능.
- 낙관적 락의 retry 지표가 고경쟁 케이스(요청 1000)에서 의미 있게 관측됨.
