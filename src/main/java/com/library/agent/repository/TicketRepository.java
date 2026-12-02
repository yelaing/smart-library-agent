package com.library.agent.repository;

import com.library.agent.entity.Ticket;
import com.library.agent.entity.TicketStatus;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TicketRepository extends JpaRepository<Ticket, Long> {

    Optional<Ticket> findByTicketNo(String ticketNo);

    /**
     * 状态流转专用：在事务内对工单行加写锁。
     *
     * <p>和图书借阅同一个坑：两个请求同时读到 IN_PROGRESS，各自认为可以流转到
     * RESOLVED，不加锁就会写两次「解决」、写两条审计记录，SLA 统计跟着翻倍。
     * 加锁后第二个事务阻塞到第一个提交，再基于最新状态判断合法性。</p>
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Ticket t where t.ticketNo = :ticketNo")
    Optional<Ticket> findWithLockByTicketNo(@Param("ticketNo") String ticketNo);

    /** 「我提交的工单」：按提交时间倒序，最近的排前面。 */
    List<Ticket> findByReporterNameOrderByCreatedAtDesc(String reporterName);

    /** 派单池：先按状态筛，再按优先级、创建时间排。 */
    List<Ticket> findByStatusOrderByPriorityAscCreatedAtAsc(TicketStatus status);

    /**
     * 取当日最大流水号，用于生成 {@code IT-2026-000123}。
     *
     * <p>不能用 {@code count()+1}：删过工单之后 count 会回退，生成的号会撞唯一索引。
     * 按号段倒序取最大再 +1，才单调。</p>
     */
    Optional<Ticket> findTopByTicketNoStartingWithOrderByTicketNoDesc(String prefix);

    long countByStatus(TicketStatus status);

    boolean existsByTicketNo(String ticketNo);
}
