package com.library.agent.entity;

/**
 * 工单状态。
 *
 * <p>状态不是随便改的：每次流转都要过 {@link #canTransitionTo(TicketStatus)} 校验。
 * 之所以把状态机写在枚举里而不是散落在 Service 中，是因为 Agent 会通过工具接口
 * 直接触发流转——模型可能把「已关闭」的工单再改回「处理中」，这类越权流转必须
 * 在数据模型这一层就拦住，不能指望提示词写得好。</p>
 */
public enum TicketStatus {
    OPEN("待处理"),
    ASSIGNED("已派单"),
    IN_PROGRESS("处理中"),
    PENDING_USER("待用户确认"),
    RESOLVED("已解决"),
    CLOSED("已关闭"),
    CANCELLED("已取消");

    private final String label;

    /**
     * 允许的流转方向，用转移表而不是 switch。
     *
     * <p>转移表的好处是加状态时只改数据不改逻辑，也不用担心漏写分支；
     * 代价是这个 Map 必须在枚举常量构造完之后才初始化，所以放在 static 块里。</p>
     */
    private static final java.util.Map<TicketStatus, java.util.Set<TicketStatus>> ALLOWED =
            new java.util.EnumMap<>(TicketStatus.class);

    static {
        ALLOWED.put(OPEN, java.util.EnumSet.of(ASSIGNED, IN_PROGRESS));
        ALLOWED.put(ASSIGNED, java.util.EnumSet.of(IN_PROGRESS));
        ALLOWED.put(IN_PROGRESS, java.util.EnumSet.of(PENDING_USER, RESOLVED));
        ALLOWED.put(PENDING_USER, java.util.EnumSet.of(IN_PROGRESS, RESOLVED, CLOSED));
        ALLOWED.put(RESOLVED, java.util.EnumSet.of(CLOSED, PENDING_USER));
        ALLOWED.put(CLOSED, java.util.EnumSet.noneOf(TicketStatus.class));
        ALLOWED.put(CANCELLED, java.util.EnumSet.noneOf(TicketStatus.class));
    }

    TicketStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /** 是否为终态：终态不允许再流转，只能留痕。 */
    public boolean isTerminal() {
        return this == CLOSED || this == CANCELLED;
    }

    /**
     * 判断能否流转到目标状态。
     *
     * <p>刻意不给 OPEN 直接到 RESOLVED 的边：跳过「处理中」意味着没有处理记录，
     * 事后追责时查不到人。取消则允许从任何非终态发起。</p>
     */
    public boolean canTransitionTo(TicketStatus target) {
        if (target == null || target == this || isTerminal()) {
            return false;
        }
        if (target == CANCELLED) {
            return true;
        }
        return ALLOWED.getOrDefault(this, java.util.EnumSet.noneOf(TicketStatus.class)).contains(target);
    }
}
