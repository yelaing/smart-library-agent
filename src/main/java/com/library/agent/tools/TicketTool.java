package com.library.agent.tools;

import com.library.agent.entity.Ticket;
import com.library.agent.entity.TicketLog;
import com.library.agent.entity.TicketPriority;
import com.library.agent.entity.TicketStatus;
import com.library.agent.repository.TicketLogRepository;
import com.library.agent.repository.TicketRepository;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * IT 服务工单工具集。
 *
 * <p>和图书工具同一个原则：只做 LLM 参数适配与结果格式化，业务规则下沉到实体和仓储。
 * 额外多一条约束——<b>凡是会改变状态的工具，都必须带操作人并且写审计日志</b>。
 * 模型可以查、可以建、可以提级，但每一次写都要留下是谁干的，
 * 否则出事后没法回答"这条工单为什么被关掉了"。</p>
 */
public class TicketTool {

    private static final Logger log = LoggerFactory.getLogger(TicketTool.class);

    private static final int MAX_TITLE_LEN = 200;
    private static final int MAX_DESC_LEN = 2000;
    private static final int MAX_NAME_LEN = 50;
    private static final int MAX_SOLUTION_LEN = 500;
    private static final DateTimeFormatter NO_DATE = DateTimeFormatter.ofPattern("yyyy");
    private static final String NO_PREFIX = "IT-";

    private final TicketRepository ticketRepository;
    private final TicketLogRepository ticketLogRepository;
    private final TransactionTemplate transactionTemplate;

    public TicketTool(TicketRepository ticketRepository,
                      TicketLogRepository ticketLogRepository,
                      TransactionTemplate transactionTemplate) {
        this.ticketRepository = ticketRepository;
        this.ticketLogRepository = ticketLogRepository;
        this.transactionTemplate = transactionTemplate;
    }

    // ------------------------------------------------------------------ 查询

    @Tool(name = "query_ticket", description = "按工单号查询工单的当前状态、优先级、处理人和流转记录")
    public String queryTicket(
            @ToolParam(name = "ticketNo", description = "工单号，形如 IT-2026-000123") String ticketNo) {
        String err = validateTicketNo(ticketNo);
        if (err != null) {
            return "查询失败：" + err;
        }
        String no = ticketNo.trim().toUpperCase();
        Optional<Ticket> found = ticketRepository.findByTicketNo(no);
        log.info("工具执行 query_ticket: ticketNo={}, hit={}", no, found.isPresent());
        if (found.isEmpty()) {
            return "没有找到工单 " + no + "，请确认单号是否正确（形如 IT-2026-000123）";
        }
        Ticket t = found.get();
        StringBuilder sb = new StringBuilder("【工单详情】\n");
        sb.append(formatTicket(t)).append("\n");

        List<TicketLog> logs = ticketLogRepository.findByTicketIdOrderByCreatedAtAsc(t.getId());
        if (!logs.isEmpty()) {
            sb.append("【流转记录】\n");
            for (TicketLog l : logs) {
                sb.append("· ").append(l.getCreatedAt().toLocalTime().withNano(0))
                  .append(" [").append(l.getAction().getLabel()).append("] ")
                  .append(l.getOperator());
                if (l.getContent() != null && !l.getContent().isBlank()) {
                    sb.append("：").append(l.getContent());
                }
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    @Tool(name = "list_my_tickets", description = "按提交人姓名查询其名下最近的工单列表（最多返回 10 条）")
    public String listMyTickets(
            @ToolParam(name = "reporter", description = "提交人工号或姓名") String reporter) {
        if (reporter == null || reporter.isBlank()) {
            return "请提供提交人姓名";
        }
        if (reporter.trim().length() > MAX_NAME_LEN) {
            return "姓名过长，请控制在 " + MAX_NAME_LEN + " 个字符以内";
        }
        String name = reporter.trim();
        List<Ticket> list = ticketRepository.findByReporterNameOrderByCreatedAtDesc(name);
        log.info("工具执行 list_my_tickets: reporter={}, hits={}", name, list.size());
        if (list.isEmpty()) {
            return name + " 名下没有工单记录";
        }
        StringBuilder sb = new StringBuilder("【" + name + " 的工单】共 " + list.size() + " 条\n");
        int n = Math.min(list.size(), 10);
        for (int i = 0; i < n; i++) {
            Ticket t = list.get(i);
            sb.append("· ").append(t.getTicketNo()).append(" | ")
              .append(t.getTitle()).append(" | ")
              .append(t.getStatus().getLabel()).append(" | ")
              .append(t.getPriority().getLabel()).append("\n");
        }
        if (list.size() > n) {
            sb.append("（只显示最近 ").append(n).append(" 条）\n");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ 写入

    @Tool(name = "create_ticket", description = "创建一张新的 IT 服务工单。分类用于决定默认优先级，可选值：业务中断、账号被盗、数据丢失、网络、系统不可用、硬件、软件、权限申请、咨询")
    public String createTicket(
            @ToolParam(name = "title", description = "工单标题，一句话说清问题") String title,
            @ToolParam(name = "description", description = "问题详情：什么设备或系统、什么时候开始、影响了谁") String description,
            @ToolParam(name = "category", description = "问题分类，取值见工具说明") String category,
            @ToolParam(name = "reporter", description = "提交人姓名") String reporter,
            @ToolParam(name = "assetNo", description = "关联资产编号，没有可留空", required = false) String assetNo) {

        String err = validateTitle(title);
        if (err != null) {
            return "创建失败：" + err;
        }
        if (description != null && description.length() > MAX_DESC_LEN) {
            return "创建失败：问题详情超过 " + MAX_DESC_LEN + " 字，请精简后重试";
        }
        if (reporter == null || reporter.isBlank()) {
            return "创建失败：请提供提交人姓名";
        }
        if (reporter.trim().length() > MAX_NAME_LEN) {
            return "创建失败：提交人姓名不能超过 " + MAX_NAME_LEN + " 个字符";
        }

        String cat = (category == null || category.isBlank()) ? "咨询" : category.trim();
        String rep = reporter.trim();
        String asset = (assetNo == null || assetNo.isBlank()) ? null : assetNo.trim();
        TicketPriority priority = TicketPriority.defaultFor(cat);

        try {
            Ticket saved = transactionTemplate.execute(status -> {
                String no = nextTicketNo();
                Ticket t = new Ticket(no, title.trim(), description, cat, priority,
                        TicketStatus.OPEN, rep, asset);
                ticketRepository.save(t);
                ticketLogRepository.save(new TicketLog(t, TicketLog.Action.CREATE, rep,
                        "提交工单：" + title.trim()));
                return t;
            });
            log.info("工具执行 create_ticket: no={}, category={}, priority={}",
                    saved.getTicketNo(), cat, priority);
            return String.format("已创建工单 %s\n优先级：%s（%s 分类默认档，%s 内响应 SLA）\n当前状态：%s",
                    saved.getTicketNo(), priority.getLabel(), cat,
                    humanSla(priority), saved.getStatus().getLabel());
        } catch (Exception e) {
            log.warn("create_ticket 失败: {}", e.toString());
            return "创建失败：" + e.getMessage();
        }
    }

    @Tool(name = "escalate_ticket", description = "升级工单优先级并记录原因。只能由提交人或当前处理人发起，且不能把已关闭的工单升级")
    public String escalateTicket(
            @ToolParam(name = "ticketNo", description = "工单号") String ticketNo,
            @ToolParam(name = "reason", description = "升级原因，例如影响范围扩大、等待超时") String reason,
            @ToolParam(name = "operator", description = "操作人姓名") String operator) {

        String err = validateTicketNo(ticketNo);
        if (err != null) {
            return "升级失败：" + err;
        }
        if (reason == null || reason.isBlank()) {
            return "升级失败：请说明升级原因";
        }
        if (operator == null || operator.isBlank()) {
            return "升级失败：请提供操作人姓名";
        }
        String no = ticketNo.trim().toUpperCase();
        String op = operator.trim();

        try {
            String result = transactionTemplate.execute(status -> {
                Ticket t = ticketRepository.findWithLockByTicketNo(no).orElse(null);
                if (t == null) {
                    return null;
                }
                if (!canOperate(t, op)) {
                    return "无权限：只有提交人或当前处理人可以升级工单 " + no;
                }
                if (t.getStatus().isTerminal()) {
                    return "工单 " + no + " 已" + t.getStatus().getLabel() + "，不能再升级";
                }
                TicketPriority from = t.getPriority();
                TicketPriority to = bumpPriority(from);
                if (to == from) {
                    return "工单 " + no + " 已经是最高优先级（" + from.getLabel() + "），无法继续升级";
                }
                t.setPriority(to);
                t.markResponded();
                ticketRepository.save(t);
                ticketLogRepository.save(new TicketLog(t, TicketLog.Action.ESCALATE, op,
                        from.getLabel() + " → " + to.getLabel() + "；原因：" + reason.trim()));
                return String.format("工单 %s 已从「%s」升级到「%s」，响应 SLA 收紧为 %s",
                        no, from.getLabel(), to.getLabel(), humanSla(to));
            });
            log.info("工具执行 escalate_ticket: no={}, result={}", no,
                    result == null ? "not-found" : "ok");
            return result == null ? "没有找到工单 " + no : result;
        } catch (Exception e) {
            log.warn("escalate_ticket 失败: {}", e.toString());
            return "升级失败：" + e.getMessage();
        }
    }

    @Tool(name = "resolve_ticket", description = "将工单标记为已解决并记录处理方案。只能由当前处理人操作")
    public String resolveTicket(
            @ToolParam(name = "ticketNo", description = "工单号") String ticketNo,
            @ToolParam(name = "solution", description = "处理方案，写清做了什么、用户需要做什么") String solution,
            @ToolParam(name = "operator", description = "处理人姓名") String operator) {

        String err = validateTicketNo(ticketNo);
        if (err != null) {
            return "操作失败：" + err;
        }
        if (solution == null || solution.isBlank()) {
            return "操作失败：请填写处理方案";
        }
        if (solution.length() > MAX_SOLUTION_LEN) {
            return "操作失败：处理方案超过 " + MAX_SOLUTION_LEN + " 字，请精简";
        }
        if (operator == null || operator.isBlank()) {
            return "操作失败：请提供处理人姓名";
        }
        String no = ticketNo.trim().toUpperCase();
        String op = operator.trim();

        try {
            String result = transactionTemplate.execute(status -> {
                Ticket t = ticketRepository.findWithLockByTicketNo(no).orElse(null);
                if (t == null) {
                    return null;
                }
                if (t.getAssigneeName() != null && !t.getAssigneeName().isBlank()
                        && !t.getAssigneeName().equals(op)) {
                    return "无权限：工单 " + no + " 的处理人是 " + t.getAssigneeName() + "，只能由本人标记解决";
                }
                TicketStatus from = t.getStatus();
                try {
                    t.transitionTo(TicketStatus.RESOLVED);
                } catch (IllegalStateException e) {
                    return e.getMessage();
                }
                t.markResponded();
                ticketRepository.save(t);
                ticketLogRepository.save(new TicketLog(t, TicketLog.Action.RESOLVE, op,
                        from, TicketStatus.RESOLVED, solution.trim()));
                return "工单 " + no + " 已标记为解决，用户确认后可关闭。处理方案已记入流转记录。";
            });
            log.info("工具执行 resolve_ticket: no={}, result={}", no,
                    result == null ? "not-found" : "ok");
            return result == null ? "没有找到工单 " + no : result;
        } catch (Exception e) {
            log.warn("resolve_ticket 失败: {}", e.toString());
            return "操作失败：" + e.getMessage();
        }
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 生成当日流水号 {@code IT-2026-000123}。
     *
     * <p>先取同前缀的最大号再 +1，不用 {@code count()+1}——删过单之后 count 会回退，
     * 生成出来的号会撞唯一索引。并发下仍可能撞号，由 {@code ticket_no} 的唯一索引兜底，
     * 调用方重试一次即可（实际单机工单量很小，冲突概率接近零）。</p>
     */
    private String nextTicketNo() {
        String prefix = NO_PREFIX + LocalDate.now().format(NO_DATE) + "-";
        int seq = ticketRepository.findTopByTicketNoStartingWithOrderByTicketNoDesc(prefix)
                .map(t -> {
                    String tail = t.getTicketNo().substring(prefix.length());
                    try {
                        return Integer.parseInt(tail) + 1;
                    } catch (NumberFormatException e) {
                        return 1;
                    }
                })
                .orElse(1);
        return prefix + String.format("%06d", seq);
    }

    private boolean canOperate(Ticket t, String operator) {
        return operator.equals(t.getReporterName()) || operator.equals(t.getAssigneeName());
    }

    /** 升级一档：P3 → P2 → P1 → P0，到顶返回原值。 */
    private TicketPriority bumpPriority(TicketPriority p) {
        return switch (p) {
            case P3 -> TicketPriority.P2;
            case P2 -> TicketPriority.P1;
            case P1 -> TicketPriority.P0;
            case P0 -> TicketPriority.P0;
        };
    }

    private String humanSla(TicketPriority p) {
        long m = p.getResponseSla().toMinutes();
        return m < 60 ? m + " 分钟" : (m / 60) + " 小时";
    }

    private String formatTicket(Ticket t) {
        StringBuilder sb = new StringBuilder();
        sb.append("单号：").append(t.getTicketNo()).append("\n")
          .append("标题：").append(t.getTitle()).append("\n")
          .append("分类：").append(t.getCategory()).append("\n")
          .append("优先级：").append(t.getPriority().getLabel()).append("\n")
          .append("状态：").append(t.getStatus().getLabel()).append("\n")
          .append("提交人：").append(t.getReporterName()).append("\n")
          .append("处理人：").append(t.getAssigneeName() == null ? "未分配" : t.getAssigneeName()).append("\n");
        if (t.getAssetNo() != null) {
            sb.append("关联资产：").append(t.getAssetNo()).append("\n");
        }
        sb.append("创建时间：").append(t.getCreatedAt().withNano(0)).append("\n");
        if (t.getFirstRespondedAt() != null) {
            sb.append("首次响应：").append(t.getFirstRespondedAt().withNano(0)).append("\n");
        }
        if (t.isSlaBreached() && t.getStatus() != TicketStatus.RESOLVED
                && t.getStatus() != TicketStatus.CLOSED) {
            sb.append("⚠ 已超出首次响应 SLA，建议升级或催办\n");
        }
        return sb.toString();
    }

    private String validateTicketNo(String ticketNo) {
        if (ticketNo == null || ticketNo.isBlank()) {
            return "请提供工单号";
        }
        String s = ticketNo.trim();
        if (s.length() > 32) {
            return "工单号过长";
        }
        if (!s.toUpperCase().startsWith(NO_PREFIX)) {
            return "工单号格式不对，应以 " + NO_PREFIX + " 开头，形如 IT-2026-000123";
        }
        return null;
    }

    private String validateTitle(String title) {
        if (title == null || title.isBlank()) {
            return "请提供工单标题";
        }
        if (title.trim().length() > MAX_TITLE_LEN) {
            return "标题超过 " + MAX_TITLE_LEN + " 字，请精简";
        }
        return null;
    }
}
