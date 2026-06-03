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
| 원자적 업데이트 | 앱 레벨 락 없음. DB 조건부 단일 UPDATE로 원자성 확보 | `@Modifying` 쿼리: `UPDATE stock SET quantity = quantity - 1, version = version + 1 WHERE id = ? AND quantity >= 1` |

### 3.1 낙관적 락 — retry 정책

- 충돌 시 최대 **50회** 재시도.
- 재시도 간 짧은 backoff (예: 0~5ms 랜덤 jitter). 고정 sleep 대신 jitter로 thundering herd 완화.
- 50회 초과 시 `LockConflictExhausted` 로 실패 집계(soldOut과 구분).
- 재시도 횟수를 요청별로 기록 → 평균/최대 retry 지표로 집계.
- 주의: retry는 **트랜잭션 경계 밖**에서 수행한다. 트랜잭션 안에서 재시도하면 이미 rollback-only 마킹된 트랜잭션을 재사용하게 되어 동작하지 않는다.
- **프록시 우회 방지**: retry 래퍼가 같은 클래스의 `@Transactional` 메서드를 self-invocation 하면 Spring AOP 프록시를 거치지 않아 트랜잭션이 적용되지 않는다. 구현 방식을 다음으로 **고정**한다:
  - `OptimisticStockService` = retry 래퍼(트랜잭션 없음). 차감 단위 트랜잭션은 **별도 빈** `StockDecrementTx`(`@Transactional(propagation = REQUIRES_NEW)` 차감 메서드)에 두고, retry 래퍼가 주입받아 반복 호출한다.
  - 대안(TransactionTemplate 직접 사용)도 허용하나, 본 실험은 위 별도 빈 방식으로 통일한다.

### 3.2 비관적 락

- `StockRepository`에 `@Lock(LockModeType.PESSIMISTIC_WRITE)` 가 붙은 `findByIdForUpdate(Long id)` 추가.
- 조회 → 검사 → 차감 전체가 하나의 `@Transactional` 안에서 수행. 락은 트랜잭션 커밋 시 해제.

### 3.3 원자적 업데이트

- `@Modifying @Query` 로 조건부 UPDATE 단일 실행. **반드시 `@Transactional` 안에서 실행**(Service 차감 메서드에 `@Transactional` 부여, 누락 시 `TransactionRequiredException`).
- 반환값(affected rows)으로 성공/실패 판정: `1` 이면 성공, `0` 이면 품절.
- 엔티티 로딩 없음 → 가장 가벼움.
- bulk UPDATE는 JPA가 `@Version` 을 자동 증가시키지 않으므로 쿼리에 `version = version + 1` 을 명시해 버전 일관성을 유지한다(낙관락 방식과 데이터 호환). 단, **실험은 방식별로 격리 실행**하며 한 테스트 안에서 서로 다른 락 방식을 혼용하지 않는다.

## 4. 측정 지표

### 정합성 (테스트 assertion)

- `최종 재고 == 초기재고 - 성공건수` (oversell 0 검증).
- `성공건수 == min(초기재고, 총요청수)` — retry 소진/락 타임아웃으로 성공이 적게 나오는 "조용한 실패"를 잡는다. 재고보다 요청이 많으면 재고만큼은 반드시 성공해야 한다.
- `성공건수 + 실패건수 == 총 요청수`.
- 실패는 유형별로 분리 집계: `soldOut`(품절), `lockConflictExhausted`(낙관락 retry 초과), `timeout`(비관락 락 타임아웃), `exception`(기타). 재고 충분(`초기재고 >= 총요청수`) 케이스에서는 `soldOut == 0` 이어야 한다.
- 최종 재고 `>= 0`.

### 성능 (테스트 로그/리포트 출력)

- 총 처리시간: 전체 N개 요청 완료까지 경과 시간(ms).
- 처리량: req/s.
- 성공 건수 + 실패 유형별 건수(soldOut / lockConflictExhausted / timeout / exception).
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
    int  concurrency         // 스레드 풀 크기 = 실제 동시 실행 수
    int  successCount
    // 실패 유형별 분리:
    int  soldOutCount
    int  lockConflictExhaustedCount
    int  timeoutCount
    int  exceptionCount
    int  failCount            // = 위 4개 합
    long elapsedMillis
    double throughputPerSec
    // optional (낙관락):
    double avgRetry
    int    maxRetry
  }
  ```
- 시간 측정은 startLatch 해제 직전 ~ doneLatch 도달 사이로 한정.

### 테스트 파라미터

`totalRequests`(총 작업 수)와 `concurrency`(실제 동시 실행 수 = 스레드 풀 크기)를 **명확히 분리**한다. 둘을 혼동하면 비교 결과를 오해한다.

- 초기 재고(`initialStock`): 100.
- `totalRequests`: 100 / 300 / 1000 (케이스별).
- `concurrency`(스레드 풀 크기): 두 가지 모드로 측정한다.
  - **max-contention 모드**: `concurrency == totalRequests`. 모든 요청이 동시 발사 → 경쟁 최대. 락 방식 차이가 가장 크게 드러남(주 비교 대상).
  - **bounded 모드**: `concurrency = 32` 고정. 현실적 커넥션 풀 제약 하에서의 처리량 비교.
- `RunResult`에 `totalRequests`와 `concurrency`를 모두 기록해 리포트에서 구분한다.
- 주의: max-contention 모드에서 `concurrency`가 커지면 DB 커넥션 풀 크기(HikariCP)가 병목이 될 수 있으므로, 풀 크기를 명시(예: `concurrency`에 맞춰 충분히 확보 또는 고정값 기록)하고 결과에 함께 남긴다.

## 6. 프로젝트 구조

```
src/main/java/com/lock/lab/
  domain/Stock.java                  엔티티 (@Version 포함)
  repository/StockRepository.java    기본 + @Lock 조회 + 원자적 @Modifying 쿼리
  service/
    OptimisticStockService.java      retry 래퍼(트랜잭션 없음)
    StockDecrementTx.java            @Transactional(REQUIRES_NEW) 차감 단위 (별도 빈, proxy 우회 방지)
    PessimisticStockService.java     @Transactional
    AtomicStockService.java          @Transactional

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
- 테스트는 Testcontainers MySQL 사용(`TestcontainersConfiguration`). **재현성을 위해 이미지 버전을 고정**한다: `mysql:latest` → `mysql:8.0.40`(고정 태그). 측정 비교 문서이므로 부동 태그 금지.
- 각 테스트는 `@BeforeEach` 에서 재고를 초기값으로 리셋(데이터 격리).
- **SQL 로그가 성능 측정을 왜곡**하므로, 벤치마크 실행 시 SQL 로깅을 끈다. `application.yaml`의 `show-sql: true` / `format_sql: true` 는 개발용이며, 측정 시에는 별도 test/benchmark 프로파일(또는 테스트 properties)에서 `spring.jpa.show-sql=false`, `format_sql=false`, Hibernate SQL 로거 레벨을 `WARN` 이상으로 설정한다.
- DB 커넥션 풀(HikariCP) 크기를 측정 조건에 맞게 명시하고 리포트에 기록한다(§5 주의 참고).

## 8. 오류 처리

- 품절(재고 0): 정상적인 비즈니스 실패. `soldOut`으로 집계(낙관락/비관락은 검사 후 분기, 원자적은 affected rows 0).
- 낙관적 락 충돌: retry로 흡수. 50회 초과 시 `lockConflictExhausted`로 집계.
- 비관적 락 타임아웃: 발생 시 `timeout`으로 집계(기본 락 타임아웃 사용, 별도 튜닝 없음).
- 그 외 예외: `exception`으로 집계.

## 9. 범위 밖 (YAGNI)

- REST 컨트롤러 / 외부 부하 도구(k6, JMeter).
- 분산 락(Redis 등).
- 다중 재고 상품, 주문/결제 도메인 확장.
- 데드락 시뮬레이션.

## 10. 성공 기준

- 3개 방식 모두 정합성 테스트 통과(oversell 0).
- 각 방식의 처리시간/처리량/실패율이 동일 조건에서 수집·비교 가능.
- 낙관적 락의 retry 지표가 고경쟁 케이스(요청 1000)에서 의미 있게 관측됨.
