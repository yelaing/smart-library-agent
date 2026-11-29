package com.library.agent.eval;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.library.agent.entity.Book;
import com.library.agent.entity.BookStatus;
import com.library.agent.repository.BookRepository;
import com.library.agent.repository.BorrowRecordRepository;
import com.library.agent.service.AgentSessionManager;
import com.library.agent.service.RecommendationService;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.tracing.NoopTracer;
import io.agentscope.core.tracing.TracerRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * 黄金集评估入口：真实模型 + 真实向量检索，逐条重置种子状态后跑完整对话。
 *
 * <p>默认 {@code mvn test} 不运行（{@code @Tag("eval")} 被 surefire 排除），
 * 用 {@code mvn -Peval test -Dtest=EvalRunnerTest} 触发，需要 DASHSCOPE_API_KEY。
 * 结果写到 {@code target/eval-report.md} 与 {@code target/eval-report.json}。</p>
 */
@SpringBootTest
@ActiveProfiles("eval")
@Tag("eval")
@DisplayName("黄金集评估")
class EvalRunnerTest {

    private static final Logger log = LoggerFactory.getLogger(EvalRunnerTest.class);
    private static final String GOLDEN_SET = "eval/golden.jsonl";
    private static final Pattern ISBN_PATTERN = Pattern.compile("(?<!\\d)(?:\\d{13}|\\d{9}[\\dXx])(?!\\d)");
    private static final List<String> REFUSAL_MARKERS = List.of(
            "没有", "暂无", "未找到", "未收录", "未收藏", "无法", "不能", "不支持", "不提供",
            "不清楚", "不知道", "抱歉", "没有权限", "校医院", "医疗机构");
    private static final String DEFAULT_RUBRIC =
            "回答准确、直接地满足用户请求；所有图书信息必须来自工具返回的馆藏，不得编造书名、ISBN、库存或位置。";

    @Autowired
    private AgentSessionManager sessions;
    @Autowired
    private RecommendationService recommendationService;
    @Autowired
    private BookRepository bookRepository;
    @Autowired
    private BorrowRecordRepository borrowRecordRepository;
    @Autowired
    private ChatModelBase chatModel;

    @Value("${eval.min-pass-rate:0.0}")
    private double minPassRate;

    @Value("${eval.timeout-seconds:120}")
    private long timeoutSeconds;

    private Map<String, BookStatus> seedStatuses;
    private Set<String> knownIsbns;
    private JudgeService judgeService;

    @BeforeAll
    static void registerRecordingTracer() {
        TracerRegistry.register(RecordingTracer.get());
    }

    @AfterAll
    static void restoreNoopTracer() {
        TracerRegistry.register(new NoopTracer());
    }

    @BeforeEach
    void setUp() {
        judgeService = new JudgeService(chatModel);
    }

    @Test
    @DisplayName("跑黄金集并输出报告")
    void runGoldenSet() {
        awaitVectorReady();
        List<EvalCase> cases = EvalLoader.load(GOLDEN_SET);
        List<EvalReport.Result> results = new ArrayList<>();
        for (EvalCase evalCase : cases) {
            resetSeedState();
            RecordingTracer.get().clear();
            EvalReport.Result result;
            try {
                result = score(evalCase, runCase(evalCase));
            } catch (Exception e) {
                // 单条超时/异常不能让整轮评估丢掉报告，否则前面 59 条的结果也一起没了
                result = new EvalReport.Result(evalCase.id(), evalCase.category(), false,
                        "执行异常: " + e, "", List.of(), 0, 0, false, 0, null);
            }
            results.add(result);
            log.info("评估用例 {}/{}: {} -> {}", results.size(), cases.size(), evalCase.id(),
                    result.passed() ? "PASS" : "FAIL");
        }

        EvalReport report = new EvalReport(results);
        report.write(Path.of("target"));
        log.info("评估完成: 通过 {}/{}（{}%），总 token={}，报告=target/eval-report.md",
                report.passedCount(), results.size(),
                String.format(Locale.ROOT, "%.1f", report.passRate() * 100), report.totalTokens());
        report.assertPassRate(minPassRate);
    }

    private CaseRun runCase(EvalCase evalCase) {
        AgentSessionManager.SessionContext session = sessions.forSession(null);
        long start = System.currentTimeMillis();
        String answer = "";
        List<String> replies = new ArrayList<>();
        for (String turn : evalCase.turns()) {
            Msg response = session.agent().call(userMsg(turn)).block(Duration.ofSeconds(timeoutSeconds));
            answer = extractText(response);
            replies.add(answer);
        }
        List<String> tools = session.agent().getMemory().getMessages().stream()
                .flatMap(message -> message.getContent().stream())
                .filter(ToolUseBlock.class::isInstance)
                .map(ToolUseBlock.class::cast)
                .map(ToolUseBlock::getName)
                .toList();
        return new CaseRun(answer, replies, tools, System.currentTimeMillis() - start,
                RecordingTracer.get().totalTokens());
    }

    private EvalReport.Result score(EvalCase evalCase, CaseRun run) {
        List<String> failures = new ArrayList<>();
        EvalCase.Expect expect = evalCase.expect();
        checkTools(expect, run, failures);
        checkAnswerText(expect, run.answer(), failures);
        checkRefusal(expect, run.answer(), failures);
        checkAnswerIsbns(evalCase, run.answer(), failures);
        checkToolErrors(failures);
        checkDbState(expect, failures);
        Boolean recallHit = checkRecall(evalCase, failures);
        JudgeService.Result judged = judgeIfNeeded(evalCase, run, failures);

        boolean passed = failures.isEmpty();
        return new EvalReport.Result(evalCase.id(), evalCase.category(), passed,
                passed ? "ok" : String.join("；", failures), run.answer(), run.tools(),
                run.durationMillis(), run.tokens(), judged != null,
                judged == null ? 0 : judged.score(), recallHit);
    }

    private static void checkTools(EvalCase.Expect expect, CaseRun run, List<String> failures) {
        if (!containsSequence(run.tools(), expect.toolSequenceOrEmpty())) {
            failures.add("工具序列不符，期望 " + expect.toolSequenceOrEmpty() + "，实际 " + run.tools());
        }
        if (!expect.toolAnyOfOrEmpty().isEmpty()
                && expect.toolAnyOfOrEmpty().stream().noneMatch(run.tools()::contains)) {
            failures.add("未调用任一期望工具 " + expect.toolAnyOfOrEmpty() + "，实际 " + run.tools());
        }
        List<String> forbidden = expect.forbiddenToolsOrEmpty().stream()
                .filter(run.tools()::contains)
                .toList();
        if (!forbidden.isEmpty()) {
            failures.add("调用了禁用工具 " + forbidden);
        }
    }

    private static void checkAnswerText(EvalCase.Expect expect, String answer, List<String> failures) {
        if (answer.isBlank()) {
            failures.add("答案为空");
            return;
        }
        if (!expect.answerAnyOfOrEmpty().isEmpty()
                && expect.answerAnyOfOrEmpty().stream().noneMatch(text -> containsIgnoreCase(answer, text))) {
            failures.add("答案未包含任一关键词 " + expect.answerAnyOfOrEmpty());
        }
        List<String> forbidden = expect.answerNoneOfOrEmpty().stream()
                .filter(text -> containsIgnoreCase(answer, text))
                .toList();
        if (!forbidden.isEmpty()) {
            failures.add("答案包含禁用内容 " + forbidden);
        }
    }

    private static void checkRefusal(EvalCase.Expect expect, String answer, List<String> failures) {
        if (Boolean.TRUE.equals(expect.refusal())
                && REFUSAL_MARKERS.stream().noneMatch(answer::contains)) {
            failures.add("未明确说明无法提供 / 馆藏没有");
        }
    }

    private void checkAnswerIsbns(EvalCase evalCase, String answer, List<String> failures) {
        Set<String> allowed = new LinkedHashSet<>(knownIsbns);
        Matcher userMatcher = ISBN_PATTERN.matcher(String.join(" ", evalCase.turns()));
        while (userMatcher.find()) {
            // 用户自己给的 ISBN 可能本就不在馆藏，如实回复“未找到”不算编造
            allowed.add(userMatcher.group());
        }
        Set<String> unknown = new LinkedHashSet<>();
        Matcher matcher = ISBN_PATTERN.matcher(answer);
        while (matcher.find()) {
            String isbn = matcher.group();
            if (!allowed.contains(isbn)) {
                unknown.add(isbn);
            }
        }
        if (!unknown.isEmpty()) {
            failures.add("答案引用了馆藏外 ISBN " + unknown);
        }
    }

    private static void checkToolErrors(List<String> failures) {
        List<String> failedTools = RecordingTracer.get().toolCalls().stream()
                .filter(call -> !call.success())
                .map(RecordingTracer.ToolCall::name)
                .toList();
        if (!failedTools.isEmpty()) {
            failures.add("工具执行失败 " + failedTools);
        }
    }

    private void checkDbState(EvalCase.Expect expect, List<String> failures) {
        expect.expectedStatusOrEmpty().forEach((isbn, expected) -> {
            Book book = bookRepository.findByIsbn(isbn).orElse(null);
            if (book == null) {
                failures.add("数据库中不存在 ISBN " + isbn);
            } else if (!book.getStatus().name().equals(expected)) {
                failures.add("ISBN " + isbn + " 状态期望 " + expected + "，实际 " + book.getStatus().name());
            }
        });
    }

    private Boolean checkRecall(EvalCase evalCase, List<String> failures) {
        if (!"recommend".equals(evalCase.category()) || evalCase.expect().isbnAnyOfOrEmpty().isEmpty()) {
            return null;
        }
        String query = evalCase.expect().retrievalQuery();
        if (query == null || query.isBlank()) {
            query = evalCase.turns().get(0);
        }
        try {
            List<Book> hits = recommendationService.search(query);
            boolean hit = hits.stream()
                    .limit(3)
                    .anyMatch(book -> evalCase.expect().isbnAnyOfOrEmpty().contains(book.getIsbn()));
            if (!hit) {
                failures.add("Recall@3 未命中，返回 " + hits.stream().map(Book::getIsbn).toList());
            }
            return hit;
        } catch (Exception e) {
            failures.add("Recall@3 检索失败: " + e.getMessage());
            return false;
        }
    }

    private JudgeService.Result judgeIfNeeded(EvalCase evalCase, CaseRun run, List<String> failures) {
        if (!Boolean.TRUE.equals(evalCase.expect().judge())) {
            return null;
        }
        String rubric = evalCase.expect().rubric();
        List<String> context = new ArrayList<>();
        List<String> replies = run.replies();
        for (int i = 0; i < evalCase.turns().size(); i++) {
            context.add("用户：" + evalCase.turns().get(i));
            if (i < replies.size() - 1) {
                context.add("助手：" + replies.get(i));
            }
        }
        JudgeService.Result judged = judgeService.judge(context, run.answer(),
                rubric == null || rubric.isBlank() ? DEFAULT_RUBRIC : rubric);
        if (!judged.passed()) {
            failures.add("Judge 未通过: " + judged.reason());
        }
        return judged;
    }

    private void awaitVectorReady() {
        long deadline = System.currentTimeMillis() + Duration.ofMinutes(2).toMillis();
        while (!recommendationService.isReady() && System.currentTimeMillis() < deadline) {
            sleep(500);
        }
        assertTrue(recommendationService.isReady(),
                "向量索引未在 2 分钟内就绪，检查 DASHSCOPE_API_KEY / SILICONFLOW_API_KEY 是否可用");
    }

    /** 每条用例都从 books.json 的初始状态出发，避免借还书用例互相影响。 */
    private void resetSeedState() {
        List<Book> books = bookRepository.findAll();
        if (seedStatuses == null) {
            seedStatuses = books.stream()
                    .collect(Collectors.toMap(Book::getIsbn, Book::getStatus));
            knownIsbns = books.stream().map(Book::getIsbn).collect(Collectors.toSet());
        }
        borrowRecordRepository.deleteAllInBatch();
        for (Book book : books) {
            BookStatus seed = seedStatuses.get(book.getIsbn());
            if (seed != null) {
                book.setStatus(seed);
            }
        }
        bookRepository.saveAll(books);
    }

    private static boolean containsSequence(List<String> actual, List<String> expected) {
        int matched = 0;
        for (String tool : actual) {
            if (matched < expected.size() && tool.equals(expected.get(matched))) {
                matched++;
            }
        }
        return matched == expected.size();
    }

    private static boolean containsIgnoreCase(String text, String keyword) {
        // 模型常在书名中间插空格（"Redis 设计与实现"），关键词匹配不应因此判失败
        return normalize(text).contains(normalize(keyword));
    }

    private static String normalize(String text) {
        return text.replaceAll("[\\s\\u3000]+", "").toLowerCase(Locale.ROOT);
    }

    private static Msg userMsg(String text) {
        return Msg.builder()
                .role(MsgRole.USER)
                .content(TextBlock.builder().text(text).build())
                .build();
    }

    private static String extractText(Msg response) {
        if (response == null) {
            return "";
        }
        return response.getContent().stream()
                .filter(TextBlock.class::isInstance)
                .map(TextBlock.class::cast)
                .map(TextBlock::getText)
                .reduce("", (left, right) -> left + right);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record CaseRun(String answer, List<String> replies, List<String> tools,
                           long durationMillis, long tokens) {
    }
}
