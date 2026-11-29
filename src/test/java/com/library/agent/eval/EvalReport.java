package com.library.agent.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 评估结果：写 Markdown/JSON 报告，并按门禁阈值判定构建是否通过。
 *
 * <p>报告同时输出到控制台与文件，CI 直接上传文件；本地跑完打开
 * {@code target/eval-report.md} 就能看到失败用例的完整答案。</p>
 */
public record EvalReport(List<Result> results) {

    public record Result(String id, String category, boolean passed, String reason,
                         String answer, List<String> tools, long durationMillis,
                         long tokens, boolean judged, double judgeScore, Boolean recallHit) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int ANSWER_PREVIEW_LENGTH = 200;

    public double passRate() {
        return results.isEmpty() ? 0 : (double) passedCount() / results.size();
    }

    public long passedCount() {
        return results.stream().filter(Result::passed).count();
    }

    public long totalTokens() {
        return results.stream().mapToLong(Result::tokens).sum();
    }

    public long totalModelMillis() {
        return results.stream().mapToLong(Result::durationMillis).sum();
    }

    public long recallHits() {
        return results.stream().filter(result -> Boolean.TRUE.equals(result.recallHit())).count();
    }

    public long recallTotal() {
        return results.stream().filter(result -> result.recallHit() != null).count();
    }

    public Map<String, double[]> passRateByCategory() {
        Map<String, List<Result>> grouped = results.stream()
                .collect(Collectors.groupingBy(Result::category, TreeMap::new, Collectors.toList()));
        Map<String, double[]> rates = new LinkedHashMap<>();
        grouped.forEach((category, list) -> {
            long passed = list.stream().filter(Result::passed).count();
            rates.put(category, new double[]{passed, list.size()});
        });
        return rates;
    }

    public void write(Path outputDir) {
        try {
            Files.createDirectories(outputDir);
            MAPPER.writerWithDefaultPrettyPrinter()
                    .writeValue(outputDir.resolve("eval-report.json").toFile(), this);
            Files.writeString(outputDir.resolve("eval-report.md"), markdown(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("写入评估报告失败: " + outputDir, e);
        }
    }

    public void assertPassRate(double minimum) {
        if (passRate() < minimum) {
            List<String> failures = results.stream()
                    .filter(result -> !result.passed())
                    .map(result -> result.id() + " (" + result.reason() + ")")
                    .toList();
            throw new AssertionError(String.format(Locale.ROOT,
                    "评估通过率 %.1f%% 低于门禁 %.1f%%，失败用例: %s",
                    passRate() * 100, minimum * 100, failures));
        }
    }

    private String markdown() {
        StringBuilder md = new StringBuilder("# Agent 评估报告\n\n");
        md.append(String.format(Locale.ROOT, "- 用例数：%d%n", results.size()));
        md.append(String.format(Locale.ROOT, "- 通过：%d / %d（%.1f%%）%n",
                passedCount(), results.size(), passRate() * 100));
        md.append(String.format(Locale.ROOT, "- 总 token：%d%n", totalTokens()));
        md.append(String.format(Locale.ROOT, "- 模型总耗时：%.1fs%n", totalModelMillis() / 1000.0));
        if (recallTotal() > 0) {
            md.append(String.format(Locale.ROOT, "- Recall@3：%d / %d（%.1f%%）%n",
                    recallHits(), recallTotal(), (double) recallHits() / recallTotal() * 100));
        }
        md.append('\n');

        md.append("## 分类通过率\n\n| 分类 | 通过 / 总数 | 通过率 |\n|---|---:|---:|\n");
        passRateByCategory().forEach((category, counts) -> md.append(String.format(Locale.ROOT,
                "| %s | %.0f / %.0f | %.1f%% |%n",
                category, counts[0], counts[1], counts[0] / counts[1] * 100)));

        md.append("\n## 失败用例\n\n");
        List<Result> failures = results.stream().filter(result -> !result.passed()).toList();
        if (failures.isEmpty()) {
            md.append("无。\n");
        } else {
            for (Result result : failures) {
                md.append("### ").append(result.id()).append("（").append(result.category()).append("）\n\n");
                md.append("- 原因：").append(result.reason()).append('\n');
                md.append("- 工具：").append(result.tools()).append('\n');
                md.append("- 答案：").append(preview(result.answer())).append("\n\n");
            }
        }

        md.append("## 全量明细\n\n| 用例 | 分类 | 结果 | 工具 | 耗时 | 原因 |\n")
                .append("|---|---|---:|---|---:|---|\n");
        for (Result result : results) {
            md.append(String.format(Locale.ROOT, "| %s | %s | %s | %s | %dms | %s |%n",
                    result.id(), result.category(), result.passed() ? "PASS" : "FAIL",
                    String.join(" → ", result.tools()), result.durationMillis(),
                    result.reason().replace("|", "\\|")));
        }
        return md.toString();
    }

    private static String preview(String answer) {
        String singleLine = answer == null ? "" : answer.replaceAll("\\s+", " ").trim();
        if (singleLine.length() <= ANSWER_PREVIEW_LENGTH) {
            return singleLine;
        }
        return singleLine.substring(0, ANSWER_PREVIEW_LENGTH) + "…";
    }
}
