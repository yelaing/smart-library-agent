package com.library.agent.entity;

import java.time.Duration;

/**
 * 工单优先级，带 SLA 响应时限。
 *
 * <p>SLA 是「从创建到首次响应」的承诺，不是「处理完成」的时限——这两者混在一起是
 * 工单系统最常见的口径错误：用户问「多久能好」，SLA 回答的是「多久会有人理你」。
 * 分开之后，超时统计才有意义。</p>
 */
public enum TicketPriority {
    P0("紧急", Duration.ofMinutes(15)),
    P1("高", Duration.ofHours(1)),
    P2("中", Duration.ofHours(4)),
    P3("低", Duration.ofHours(24));

    private final String label;
    private final Duration responseSla;

    TicketPriority(String label, Duration responseSla) {
        this.label = label;
        this.responseSla = responseSla;
    }

    public String getLabel() {
        return label;
    }

    public Duration getResponseSla() {
        return responseSla;
    }

    /**
     * 根据分类给默认优先级。
     *
     * <p>让模型自己判优先级风险很大：它会把「打印机没纸」判成 P0。
     * 这里按分类给一个默认档，模型只能在工具入参里上调、不能下调——升权容易降权难，
     * 和现实里的工单流程一致。</p>
     */
    public static TicketPriority defaultFor(String category) {
        if (category == null) {
            return P2;
        }
        return switch (category.trim()) {
            case "业务中断", "账号被盗", "数据丢失" -> P0;
            case "网络", "系统不可用" -> P1;
            case "硬件", "软件" -> P2;
            case "咨询", "权限申请" -> P3;
            default -> P2;
        };
    }
}
