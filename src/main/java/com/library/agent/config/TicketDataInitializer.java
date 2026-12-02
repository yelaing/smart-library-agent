package com.library.agent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.library.agent.entity.Ticket;
import com.library.agent.entity.TicketLog;
import com.library.agent.entity.TicketStatus;
import com.library.agent.repository.TicketLogRepository;
import com.library.agent.repository.TicketRepository;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

/**
 * 启动时用 {@code classpath:tickets.json} 初始化工单种子数据。
 *
 * <p>和馆藏数据同样的处理方式：外置成 JSON，交付时换文件就行。
 * 唯一的额外动作是给每条种子工单补一条 CREATE 审计记录——
 * 否则查一条老工单时流转记录是空的，看起来像数据没初始化完。</p>
 */
@Component
public class TicketDataInitializer implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(TicketDataInitializer.class);

    private final TicketRepository ticketRepository;
    private final TicketLogRepository ticketLogRepository;
    private final ResourceLoader resourceLoader;
    private final String seedLocation;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public TicketDataInitializer(TicketRepository ticketRepository,
                                 TicketLogRepository ticketLogRepository,
                                 ResourceLoader resourceLoader,
                                 @Value("${ticket.seed.file:classpath:tickets.json}") String seedLocation) {
        this.ticketRepository = ticketRepository;
        this.ticketLogRepository = ticketLogRepository;
        this.resourceLoader = resourceLoader;
        this.seedLocation = seedLocation;
    }

    @Override
    public void run(String... args) {
        if (ticketRepository.count() > 0) {
            return;
        }
        Resource resource = resourceLoader.getResource(seedLocation);
        if (!resource.exists()) {
            log.warn("工单种子文件不存在，跳过初始化: {}", seedLocation);
            return;
        }
        try (InputStream in = resource.getInputStream()) {
            List<Ticket> seeds = Arrays.asList(objectMapper.readValue(in, Ticket[].class));
            if (seeds.isEmpty()) {
                log.info("工单种子为空，跳过初始化");
                return;
            }
            List<Ticket> saved = ticketRepository.saveAll(seeds);
            for (Ticket t : saved) {
                TicketStatus st = t.getStatus();
                ticketLogRepository.save(new TicketLog(t, TicketLog.Action.CREATE, t.getReporterName(),
                        "提交工单：" + t.getTitle()));
                if (st != null && st != TicketStatus.OPEN) {
                    ticketLogRepository.save(new TicketLog(t, TicketLog.Action.ASSIGN,
                            "系统", TicketStatus.OPEN, st, "种子数据初始化"));
                }
            }
            log.info("工单种子初始化完成: {} 条", saved.size());
        } catch (IOException e) {
            log.error("工单种子初始化失败: {}", e.getMessage(), e);
        }
    }
}
