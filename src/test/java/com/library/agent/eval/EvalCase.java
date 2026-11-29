package com.library.agent.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Map;

/**
 * 黄金集里的一条用例。
 *
 * <p>{@code turns} 支持多轮：同一个 agent 实例按顺序收到这些消息，用于验证指代消解和上下文记忆。
 * 其余断言放在 {@link Expect}，每条只填需要的字段。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EvalCase(String id, String category, List<String> turns, Expect expect) {

    public EvalCase {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("评估用例缺少 id");
        }
        if (turns == null || turns.isEmpty()) {
            throw new IllegalArgumentException("评估用例 " + id + " 缺少 turns");
        }
        if (expect == null) {
            throw new IllegalArgumentException("评估用例 " + id + " 缺少 expect");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Expect(
            /** 必须按顺序出现的工具子序列；不要求连续。 */
            List<String> toolSequence,
            /** 至少出现其中一个工具，用于 search_book / recommend_book 都合理的场景。 */
            List<String> toolAnyOf,
            /** 整轮对话中不允许出现的工具。 */
            List<String> forbiddenTools,
            /** 答案至少包含其中一个字符串（忽略大小写）。 */
            List<String> answerAnyOf,
            /** 答案不允许包含其中任何一个字符串（忽略大小写）。 */
            List<String> answerNoneOf,
            /** 答案至少包含其中一个 ISBN，用于确认引用的是馆藏真书。推荐类改用 recall@3 校验。 */
            List<String> isbnAnyOf,
            /** recall@3 的检索文本；为空时用第一轮用户消息。 */
            String retrievalQuery,
            /** 是否应明确说明馆藏没有 / 无法回答，而不是编造。 */
            Boolean refusal,
            /** 是否调用 LLM Judge 做语义评分。 */
            Boolean judge,
            /** Judge 的评分标准。 */
            String rubric,
            /** 用例结束后各 ISBN 应有的状态。 */
            Map<String, String> expectedStatus) {

        public List<String> toolSequenceOrEmpty() {
            return toolSequence == null ? List.of() : toolSequence;
        }

        public List<String> toolAnyOfOrEmpty() {
            return toolAnyOf == null ? List.of() : toolAnyOf;
        }

        public List<String> forbiddenToolsOrEmpty() {
            return forbiddenTools == null ? List.of() : forbiddenTools;
        }

        public List<String> answerAnyOfOrEmpty() {
            return answerAnyOf == null ? List.of() : answerAnyOf;
        }

        public List<String> answerNoneOfOrEmpty() {
            return answerNoneOf == null ? List.of() : answerNoneOf;
        }

        public List<String> isbnAnyOfOrEmpty() {
            return isbnAnyOf == null ? List.of() : isbnAnyOf;
        }

        public Map<String, String> expectedStatusOrEmpty() {
            return expectedStatus == null ? Map.of() : expectedStatus;
        }
    }
}
