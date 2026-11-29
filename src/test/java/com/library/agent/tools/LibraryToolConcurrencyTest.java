package com.library.agent.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.library.agent.entity.Book;
import com.library.agent.entity.BookStatus;
import com.library.agent.entity.BorrowRecord;
import com.library.agent.repository.BookRepository;
import com.library.agent.repository.BorrowRecordRepository;
import com.library.agent.service.RecommendationService;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 并发借阅的端到端验证：两个线程同时借同一本在馆图书，
 * 悲观锁保证只有一个线程能把状态改成 BORROWED。
 *
 * <p>不加 {@code @Transactional}：两个线程必须各自提交事务，行锁才会真正竞争/释放。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("并发借阅测试")
class LibraryToolConcurrencyTest {

    private static final String ISBN = "9787111636996";

    @Autowired
    private BookRepository bookRepository;
    @Autowired
    private BorrowRecordRepository borrowRecordRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private RecommendationService recommendationService;

    private LibraryTool libraryTool;

    @BeforeEach
    void setUp() {
        libraryTool = new LibraryTool(bookRepository, borrowRecordRepository, transactionTemplate,
                recommendationService);
        resetState();
    }

    @AfterEach
    void tearDown() {
        resetState();
    }

    @Test
    @DisplayName("两个读者同时借同一本书：只有一个成功，只产生一条未归还记录")
    void borrowBook_shouldAllowOnlyOneSuccess_whenTwoReadersRace() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<String> first = pool.submit(() -> borrowAfterSignal(start, "并发读者甲"));
            Future<String> second = pool.submit(() -> borrowAfterSignal(start, "并发读者乙"));
            start.countDown();

            String resultA = first.get(10, TimeUnit.SECONDS);
            String resultB = second.get(10, TimeUnit.SECONDS);

            long successes = Stream.of(resultA, resultB).filter(r -> r.contains("借阅成功")).count();
            assertEquals(1, successes, "应恰好一个线程借阅成功，实际结果：" + resultA + " / " + resultB);
            assertTrue((resultA + resultB).contains("已被借出"), "失败的一方应得到已被借出的提示");

            Book book = bookRepository.findByIsbn(ISBN).orElseThrow();
            assertEquals(BookStatus.BORROWED, book.getStatus());
            assertEquals(1, borrowRecordRepository.findByBookIdAndReturnDateIsNull(book.getId()).size(),
                    "未归还的借阅记录应恰好一条");
        } finally {
            pool.shutdownNow();
        }
    }

    private String borrowAfterSignal(CountDownLatch start, String borrower) throws InterruptedException {
        start.await(5, TimeUnit.SECONDS);
        return libraryTool.borrowBook(ISBN, borrower);
    }

    private void resetState() {
        Book book = bookRepository.findByIsbn(ISBN).orElseThrow();
        List<BorrowRecord> active = borrowRecordRepository.findByBookIdAndReturnDateIsNull(book.getId());
        borrowRecordRepository.deleteAll(active);
        book.setStatus(BookStatus.AVAILABLE);
        bookRepository.save(book);
    }
}
