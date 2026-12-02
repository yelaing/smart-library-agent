package com.library.agent.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

/**
 * 工单流转记录（审计日志）。
 *
 * <p>每次状态变更、派单、升级、评论都写一条。这张表只追加、不修改——
 * 一旦某条记录能被改，审计就失去意义。查询时按 ticket_id 等值 + created_at 排序，
 * 所以建复合索引；单看 created_at 的全局流水很少用，不为它单独建索引。</p>
 */
@Entity
@Table(name = "ticket_logs", indexes = {
        @Index(name = "idx_ticket_logs_ticket_created", columnList = "ticket_id, created_at")
})
public class TicketLog {

    public enum Action {
        CREATE("创建"),
        ASSIGN("派单"),
        COMMENT("备注"),
        ESCALATE("升级"),
        RESOLVE("解决"),
        CLOSE("关闭"),
        CANCEL("取消");

        private final String label;

        Action(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_id", nullable = false)
    private Ticket ticket;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Action action;

    @Column(nullable = false, length = 50)
    private String operator;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", length = 20)
    private TicketStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", length = 20)
    private TicketStatus toStatus;

    @Column(length = 500)
    private String content;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void prePersist() {
        createdAt = LocalDateTime.now();
    }

    public TicketLog() {}

    public TicketLog(Ticket ticket, Action action, String operator, String content) {
        this.ticket = ticket;
        this.action = action;
        this.operator = operator;
        this.content = content;
    }

    public TicketLog(Ticket ticket, Action action, String operator,
                     TicketStatus fromStatus, TicketStatus toStatus, String content) {
        this(ticket, action, operator, content);
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Ticket getTicket() { return ticket; }
    public void setTicket(Ticket ticket) { this.ticket = ticket; }
    public Action getAction() { return action; }
    public void setAction(Action action) { this.action = action; }
    public String getOperator() { return operator; }
    public void setOperator(String operator) { this.operator = operator; }
    public TicketStatus getFromStatus() { return fromStatus; }
    public void setFromStatus(TicketStatus fromStatus) { this.fromStatus = fromStatus; }
    public TicketStatus getToStatus() { return toStatus; }
    public void setToStatus(TicketStatus toStatus) { this.toStatus = toStatus; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
