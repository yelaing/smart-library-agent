package com.library.agent.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * IT 服务工单。
 *
 * <p>{@code ticketNo} 对外展示、可由用户口头报出（"我的单号是 IT-2026-000123"），
 * 所以单独建唯一索引，走精确查询；{@code id} 只在内部用。
 * 状态与优先级的复合索引服务于「派单池」页面：先筛状态、再按优先级排序，
 * 单列索引在这个查询里会被 MySQL 只用上一半。</p>
 */
@Entity
@Table(name = "tickets", indexes = {
        @Index(name = "idx_tickets_status_priority", columnList = "status, priority"),
        @Index(name = "idx_tickets_reporter_created", columnList = "reporter_name, created_at")
})
public class Ticket {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ticket_no", nullable = false, unique = true, length = 32)
    private String ticketNo;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(length = 2000)
    private String description;

    /** 分类：业务中断 / 账号被盗 / 数据丢失 / 网络 / 系统不可用 / 硬件 / 软件 / 权限申请 / 咨询 */
    @Column(nullable = false, length = 50)
    private String category;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private TicketPriority priority;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TicketStatus status;

    @Column(name = "reporter_name", nullable = false, length = 50)
    private String reporterName;

    @Column(name = "assignee_name", length = 50)
    private String assigneeName;

    /** 关联资产编号，可空——咨询类工单通常没有资产。 */
    @Column(name = "asset_no", length = 50)
    private String assetNo;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    /** 首次响应时间，用于算 SLA 是否超时；与「解决时间」是两个指标。 */
    @Column(name = "first_responded_at")
    private LocalDateTime firstRespondedAt;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    @PrePersist
    void prePersist() {
        createdAt = LocalDateTime.now();
        updatedAt = createdAt;
        if (status == null) {
            status = TicketStatus.OPEN;
        }
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }

    public Ticket() {}

    public Ticket(String ticketNo, String title, String description, String category,
                  TicketPriority priority, TicketStatus status, String reporterName, String assetNo) {
        this.ticketNo = ticketNo;
        this.title = title;
        this.description = description;
        this.category = category;
        this.priority = priority;
        this.status = status;
        this.reporterName = reporterName;
        this.assetNo = assetNo;
    }

    /**
     * 流转状态。非法流转直接抛异常，由工具层捕获后转成给模型看的自然语言提示。
     *
     * <p>不返回 boolean 而选择抛异常：调用方（工具层）拿到失败原因才能告诉用户
     * "工单已关闭，不能再改为处理中"，光一个 false 拼不出这句话。</p>
     */
    public void transitionTo(TicketStatus target) {
        if (!status.canTransitionTo(target)) {
            throw new IllegalStateException(
                    String.format("工单 %s 当前为「%s」，不能直接改为「%s」",
                            ticketNo, status.getLabel(), target.getLabel()));
        }
        this.status = target;
        if (target == TicketStatus.RESOLVED) {
            this.resolvedAt = LocalDateTime.now();
        }
    }

    /** 首次响应只打一次点：重复调用不覆盖，否则 SLA 统计会被"刷新"掉。 */
    public void markResponded() {
        if (firstRespondedAt == null) {
            firstRespondedAt = LocalDateTime.now();
        }
    }

    /** 是否已超出首次响应 SLA。未响应的工单才算超时，已响应的按响应时长判断。 */
    public boolean isSlaBreached() {
        LocalDateTime baseline = firstRespondedAt != null ? firstRespondedAt : LocalDateTime.now();
        if (firstRespondedAt != null) {
            return Duration.between(createdAt, firstRespondedAt).compareTo(priority.getResponseSla()) > 0;
        }
        return Duration.between(createdAt, baseline).compareTo(priority.getResponseSla()) > 0;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getTicketNo() { return ticketNo; }
    public void setTicketNo(String ticketNo) { this.ticketNo = ticketNo; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public TicketPriority getPriority() { return priority; }
    public void setPriority(TicketPriority priority) { this.priority = priority; }
    public TicketStatus getStatus() { return status; }
    public void setStatus(TicketStatus status) { this.status = status; }
    public String getReporterName() { return reporterName; }
    public void setReporterName(String reporterName) { this.reporterName = reporterName; }
    public String getAssigneeName() { return assigneeName; }
    public void setAssigneeName(String assigneeName) { this.assigneeName = assigneeName; }
    public String getAssetNo() { return assetNo; }
    public void setAssetNo(String assetNo) { this.assetNo = assetNo; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public LocalDateTime getFirstRespondedAt() { return firstRespondedAt; }
    public void setFirstRespondedAt(LocalDateTime firstRespondedAt) { this.firstRespondedAt = firstRespondedAt; }
    public LocalDateTime getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(LocalDateTime resolvedAt) { this.resolvedAt = resolvedAt; }
}
