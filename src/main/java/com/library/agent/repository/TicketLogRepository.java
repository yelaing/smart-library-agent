package com.library.agent.repository;

import com.library.agent.entity.TicketLog;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TicketLogRepository extends JpaRepository<TicketLog, Long> {

    /** 时间线展示：按发生顺序正序，和聊天记录一个方向。 */
    List<TicketLog> findByTicketIdOrderByCreatedAtAsc(Long ticketId);
}
