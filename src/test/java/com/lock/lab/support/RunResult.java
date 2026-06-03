package com.lock.lab.support;

/**
 * 실행 1회 결과/지표. 두 모드 공통.
 * <ul>
 *   <li><b>drain</b>: {@code concurrency}개 스레드가 재고 소진까지 반복 차감. 지속 처리량 측정.</li>
 *   <li><b>burst</b>: {@code concurrency}개 스레드가 <b>1회씩만</b> 차감(요청=스레드). 재고를 충분히 둬
 *       경쟁 실패율만 측정(Tomcat 1요청=1스레드 모델, 블로그식).</li>
 * </ul>
 * 실패 유형 분리: soldOut(품절, 정상 비즈니스 실패)은 경쟁 실패와 구분한다.
 * 요청 실패율 = (retry소진 + 타임아웃 + 예외) / 총시도.
 */
public record RunResult(
        String mode,
        String label,
        int concurrency,
        int initialStock,
        long totalAttempts,
        int successCount,
        long soldOutObserved,
        long lockConflictExhausted,
        long timeoutCount,
        long exceptionCount,
        long elapsedMillis,
        double avgRetry,
        int maxRetry) {

    /** 경쟁 실패 건수(품절 제외): retry소진 + 타임아웃 + 예외. */
    public long failCount() {
        return lockConflictExhausted + timeoutCount + exceptionCount;
    }

    /** 요청 실패율(%) = 경쟁 실패 / 총시도. */
    public double failureRatePct() {
        return totalAttempts == 0 ? 0 : failCount() * 100.0 / totalAttempts;
    }

    /** 초당 성공 처리량(TPS). */
    public double throughputPerSec() {
        return elapsedMillis == 0 ? 0 : successCount * 1000.0 / elapsedMillis;
    }

    public String pretty() {
        return String.format(
                "[%s/%s] conc=%d stock=%d | attempts=%d ok=%d soldOut=%d exhausted=%d timeout=%d exc=%d "
                        + "| fail=%.1f%% | %dms %.1f TPS | retry avg=%.2f max=%d",
                mode, label, concurrency, initialStock,
                totalAttempts, successCount, soldOutObserved, lockConflictExhausted, timeoutCount, exceptionCount,
                failureRatePct(), elapsedMillis, throughputPerSec(), avgRetry, maxRetry);
    }
}
