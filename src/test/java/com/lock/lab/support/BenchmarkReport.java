package com.lock.lab.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

/**
 * 벤치마크 결과를 모아 HTML(그래프 + 표)로 출력한다. {@link ConcurrencyRunner}가 실행마다
 * {@link #add(RunResult)}로 등록하고, JVM 종료 시 shutdown hook이 한 번
 * {@code build/reports/benchmark/index.html}를 생성한다. drain/burst 모드를 각각 섹션으로 나눠
 * 처리량·요청 실패율·낙관락 retry 그래프와 상세표를 그린다. Chart.js(CDN).
 */
public final class BenchmarkReport {

    private static final Path OUTPUT = Path.of("build", "reports", "benchmark", "index.html");
    private static final List<RunResult> RESULTS = new ArrayList<>();

    private static final List<String> TECHNIQUES = List.of("atomic", "pessimistic", "optimistic");
    private static final Map<String, String> COLORS = Map.of(
            "atomic", "#047857", "pessimistic", "#1d4ed8", "optimistic", "#b45309");

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(BenchmarkReport::writeHtml, "benchmark-report"));
    }

    private BenchmarkReport() {
    }

    public static synchronized void add(RunResult result) {
        RESULTS.add(result);
    }

    private static synchronized void writeHtml() {
        if (RESULTS.isEmpty()) {
            return;
        }
        RESULTS.sort(Comparator.comparing(RunResult::mode)
                .thenComparing(RunResult::label)
                .thenComparingInt(RunResult::concurrency));
        try {
            Files.createDirectories(OUTPUT.getParent());
            Files.writeString(OUTPUT, render());
            System.out.println("Benchmark HTML report: " + OUTPUT.toAbsolutePath());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String render() {
        String generatedAt = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));

        StringBuilder sections = new StringBuilder();
        StringBuilder scripts = new StringBuilder();
        if (hasMode("drain")) {
            buildSection("drain", "Drain — 한정 워커 풀이 재고 소진까지 반복 (x축 = 스레드 풀 크기)",
                    sections, scripts);
        }
        if (hasMode("burst")) {
            buildSection("burst", "Burst — 스레드당 1회 차감, 요청=스레드 (x축 = 동시 요청 수, 블로그식)",
                    sections, scripts);
        }

        return """
                <!doctype html>
                <html lang="ko">
                <head>
                <meta charset="utf-8">
                <title>Lock 성능 실험 결과</title>
                <script src="https://cdn.jsdelivr.net/npm/chart.js@4"></script>
                <style>
                  body { font-family: -apple-system, system-ui, sans-serif; margin: 32px; color: #1a1a1a; }
                  h1 { font-size: 20px; }
                  h2 { font-size: 16px; margin: 32px 0 4px; }
                  h3 { font-size: 13px; margin: 20px 0 8px; color: #444; }
                  .meta { color: #666; font-size: 13px; margin-bottom: 8px; }
                  .sub { color: #666; font-size: 12px; margin-bottom: 12px; }
                  .charts { display: grid; grid-template-columns: 1fr 1fr 1fr; gap: 20px; }
                  .card { border: 1px solid #e5e7eb; border-radius: 8px; padding: 12px 16px; }
                  table { border-collapse: collapse; width: 100%%; font-size: 13px; margin-top: 8px; }
                  th, td { border: 1px solid #ddd; padding: 6px 10px; text-align: right; }
                  th { background: #f3f4f6; }
                  td.label { text-align: left; font-weight: 600; }
                  tr.optimistic td.label { color: #b45309; }
                  tr.pessimistic td.label { color: #1d4ed8; }
                  tr.atomic td.label { color: #047857; }
                  tbody tr:hover { background: #fafafa; }
                  .bad { color: #b91c1c; font-weight: 600; }
                  .legend { margin-top: 12px; font-size: 12px; color: #666; }
                </style>
                </head>
                <body>
                <h1>Lock 성능 실험 결과 — 재고 차감</h1>
                <div class="meta">생성: %s · MySQL 8.0.40 (Testcontainers) · Hikari pool 100</div>
                <div class="legend">
                  요청 실패율 = (낙관락 retry소진 + 타임아웃 + 예외) / 총시도. 품절(soldOut)은 정상 비즈니스
                  실패라 제외. retry소진/타임아웃/예외 &gt; 0 이면 표에서 빨강.
                </div>
                %s
                <script>
                  function barChart(id, labels, datasets, yTitle, xTitle) {
                    new Chart(document.getElementById(id), {
                      type: 'bar',
                      data: { labels: labels, datasets: datasets },
                      options: { responsive: true,
                        scales: { x: { title: { display: true, text: xTitle } },
                                  y: { beginAtZero: true, title: { display: true, text: yTitle } } },
                        plugins: { legend: { position: 'bottom' } } }
                    });
                  }
                %s
                </script>
                </body>
                </html>
                """.formatted(generatedAt, sections.toString(), scripts.toString());
    }

    // ---- 섹션(모드) 단위 렌더 ----

    private static void buildSection(String mode, String title, StringBuilder sections, StringBuilder scripts) {
        List<RunResult> rs = RESULTS.stream().filter(r -> r.mode().equals(mode)).toList();
        List<Integer> xs = rs.stream().map(RunResult::concurrency).distinct().sorted().toList();
        String xTitle = mode.equals("burst") ? "동시 요청 수" : "스레드 풀 크기";
        String labels = "[" + xs.stream().map(String::valueOf).collect(Collectors.joining(",")) + "]";

        StringBuilder rows = new StringBuilder();
        for (RunResult r : rs) {
            rows.append(row(r));
        }

        sections.append("""
                <h2>%s</h2>
                <div class="sub">%s</div>
                <div class="charts">
                  <div class="card"><h3>요청 실패율 (%%)</h3><canvas id="fail_%s"></canvas></div>
                  <div class="card"><h3>처리량 (TPS)</h3><canvas id="tps_%s"></canvas></div>
                  <div class="card"><h3>낙관락 retry</h3><canvas id="retry_%s"></canvas></div>
                </div>
                <table>
                  <thead>
                    <tr>
                      <th>기법</th><th>%s</th><th>총시도</th><th>성공</th><th>품절</th>
                      <th>retry소진</th><th>타임아웃</th><th>예외</th>
                      <th>실패율(%%)</th><th>시간(ms)</th><th>TPS</th><th>retry평균</th><th>retry최대</th>
                    </tr>
                  </thead>
                  <tbody>
                %s
                  </tbody>
                </table>
                """.formatted(title, modeNote(mode), mode, mode, mode, xTitle, rows.toString()));

        Map<Integer, RunResult> opt = byConcurrency(rs, "optimistic");
        scripts.append("""
                  barChart('fail_%s', %s, %s, '실패율 (%%)', '%s');
                  barChart('tps_%s', %s, %s, 'TPS', '%s');
                  barChart('retry_%s', %s, [
                    { label: 'retry 평균', backgroundColor: '#f59e0b', data: %s },
                    { label: 'retry 최대', backgroundColor: '#7c2d12', data: %s }
                  ], 'retry 횟수', '%s');
                """.formatted(
                mode, labels, techDatasets(rs, xs, RunResult::failureRatePct), xTitle,
                mode, labels, techDatasets(rs, xs, RunResult::throughputPerSec), xTitle,
                mode, labels, series(opt, xs, RunResult::avgRetry), series(opt, xs, r -> r.maxRetry()), xTitle));
    }

    private static String modeNote(String mode) {
        return mode.equals("burst")
                ? "재고를 충분히 둬 품절 없이 경쟁 실패만 측정. 낙관락 실패율이 동시 요청 수에 따라 급증."
                : "워커 풀이 총 작업량을 처리하는 지속 부하. 실패율은 호출당 기준(포기한 차감 호출 비율).";
    }

    private static Map<Integer, RunResult> byConcurrency(List<RunResult> rs, String label) {
        Map<Integer, RunResult> m = new TreeMap<>();
        for (RunResult r : rs) {
            if (r.label().equals(label)) {
                m.put(r.concurrency(), r);
            }
        }
        return m;
    }

    private static String techDatasets(List<RunResult> rs, List<Integer> xs, ToDoubleFunction<RunResult> metric) {
        Map<String, Map<Integer, RunResult>> idx = new LinkedHashMap<>();
        for (RunResult r : rs) {
            idx.computeIfAbsent(r.label(), k -> new TreeMap<>()).put(r.concurrency(), r);
        }
        List<String> ds = new ArrayList<>();
        for (String tech : TECHNIQUES) {
            if (idx.containsKey(tech)) {
                ds.add("{label:'" + tech + "',backgroundColor:'" + COLORS.get(tech) + "',data:"
                        + series(idx.get(tech), xs, metric) + "}");
            }
        }
        return "[" + String.join(",", ds) + "]";
    }

    private static String series(Map<Integer, RunResult> byX, List<Integer> xs, ToDoubleFunction<RunResult> metric) {
        List<String> vals = new ArrayList<>();
        for (Integer x : xs) {
            RunResult r = byX == null ? null : byX.get(x);
            vals.add(r == null ? "null" : String.format(Locale.ROOT, "%.2f", metric.applyAsDouble(r)));
        }
        return "[" + String.join(",", vals) + "]";
    }

    private static boolean hasMode(String mode) {
        return RESULTS.stream().anyMatch(r -> r.mode().equals(mode));
    }

    private static String row(RunResult r) {
        return """
                    <tr class="%s">
                      <td class="label">%s</td><td>%d</td><td>%d</td><td>%d</td><td>%d</td>
                      %s%s%s
                      <td>%.1f</td><td>%d</td><td>%.1f</td><td>%.2f</td><td>%d</td>
                    </tr>
                """.formatted(
                r.label(), r.label(), r.concurrency(), r.totalAttempts(), r.successCount(), r.soldOutObserved(),
                flagCell(r.lockConflictExhausted()), flagCell(r.timeoutCount()), flagCell(r.exceptionCount()),
                r.failureRatePct(), r.elapsedMillis(), r.throughputPerSec(), r.avgRetry(), r.maxRetry());
    }

    /** 0이 아니면 빨강 강조. */
    private static String flagCell(long value) {
        return value == 0 ? "<td>0</td>" : "<td class=\"bad\">" + value + "</td>";
    }
}
