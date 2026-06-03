package com.lock.lab.support;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.lock.lab.service.DecrementResult;
import com.lock.lab.service.OptimisticLockConflictExhaustedException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;

/**
 * 공통 부하 유틸. 3개 락 테스트가 재사용해 동일 조건 비교를 보장한다. 두 모드 제공.
 *
 * <p><b>drain</b>: {@code concurrency}개 스레드가 재고 소진까지 반복 차감. 한정된 워커 풀이
 * 총 작업량을 처리하는 지속 부하 모델. 지속 처리량(TPS)·소진 시간 측정. 종료 조건(스레드 break):
 * 품절 / 낙관락 max 재시도 소진(포기) / 비관락 타임아웃(포기) / 예외.
 *
 * <p><b>burst</b>: {@code concurrency}개 스레드가 <b>1회씩만</b> 차감(요청=스레드, Tomcat 모델).
 * 재고를 충분히 둬 품절 없이 경쟁 실패율만 측정. 블로그식 동시 요청 실패율 비교용.
 *
 * <p>모든 스레드는 {@code start} 래치로 동시 발사. 3000 스레드 대비 256KB 작은 스택 데몬 스레드 사용.
 */
public final class ConcurrencyRunner {

    private static final long STACK_SIZE = 256L * 1024;

    private ConcurrencyRunner() {
    }

    /** 재고 소진까지 각 스레드가 반복 차감. */
    public static RunResult drain(String label, int concurrency, int initialStock,
            Supplier<DecrementResult> task) {
        return run("drain", label, concurrency, initialStock, c -> {
            while (c.runOnce(task)) {
                // 성공이면 계속, 종료 조건이면 runOnce가 false 반환
            }
        });
    }

    /** 각 스레드가 1회만 차감(요청=스레드). 재고 충분 전제로 경쟁 실패율 측정. */
    public static RunResult burst(String label, int concurrency, int initialStock,
            Supplier<DecrementResult> task) {
        return run("burst", label, concurrency, initialStock, c -> c.runOnce(task));
    }

    private static RunResult run(String mode, String label, int concurrency, int initialStock,
            Consumer<Counters> body) {

        ExecutorService pool = Executors.newFixedThreadPool(concurrency, smallStackFactory(mode, label));
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(concurrency);
        Counters c = new Counters();

        for (int i = 0; i < concurrency; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    body.accept(c);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (Throwable t) {
                    c.exception.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        long startNanos = System.nanoTime();
        start.countDown();
        try {
            done.await();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while awaiting completion", ie);
        } finally {
            pool.shutdownNow();
        }
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000;

        int succ = c.success.get();
        double avgRetry = succ == 0 ? 0 : (double) c.retrySum.sum() / succ;

        RunResult result = new RunResult(mode, label, concurrency, initialStock,
                c.attempts.get(), succ, c.soldOut.get(), c.exhausted.get(), c.timeout.get(), c.exception.get(),
                elapsedMillis, avgRetry, c.maxRetry.get());
        BenchmarkReport.add(result);
        return result;
    }

    /** 스레드 공유 집계기. {@link #runOnce}로 1회 차감하고 유형별 집계. */
    private static final class Counters {
        final AtomicLong attempts = new AtomicLong();
        final AtomicInteger success = new AtomicInteger();
        final AtomicLong soldOut = new AtomicLong();
        final AtomicLong exhausted = new AtomicLong();
        final AtomicLong timeout = new AtomicLong();
        final AtomicLong exception = new AtomicLong();
        final LongAdder retrySum = new LongAdder();
        final AtomicInteger maxRetry = new AtomicInteger();

        /**
         * 차감 1회 실행 + 집계. 성공이면 true(루프 계속), 종료 조건(품절/소진/타임아웃)이면 false.
         * 예상치 못한 예외는 호출 측으로 전파해 exception으로 집계한다.
         */
        boolean runOnce(Supplier<DecrementResult> task) {
            attempts.incrementAndGet();
            try {
                DecrementResult result = task.get();
                if (result.isSuccess()) {
                    success.incrementAndGet();
                    retrySum.add(result.retries());
                    maxRetry.accumulateAndGet(result.retries(), Math::max);
                    return true;
                }
                soldOut.incrementAndGet();
                return false;
            } catch (OptimisticLockConflictExhaustedException e) {
                exhausted.incrementAndGet();
                return false;
            } catch (PessimisticLockingFailureException | QueryTimeoutException e) {
                timeout.incrementAndGet();
                return false;
            }
        }
    }

    private static ThreadFactory smallStackFactory(String mode, String label) {
        AtomicInteger seq = new AtomicInteger();
        return r -> {
            Thread t = new Thread(null, r, mode + "-" + label + "-" + seq.incrementAndGet(), STACK_SIZE);
            t.setDaemon(true);
            return t;
        };
    }
}
