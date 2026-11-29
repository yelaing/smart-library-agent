package com.library.agent.repository;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 悲观锁的确定性验证：事务 A 持有行锁并阻塞，事务 B 对同一行加锁必须等待。
 *
 * <p>不用“并发借书偶尔失败”来证明锁生效——那种测试在没有锁时也可能因为调度顺序通过。
 * 这里直接测锁的阻塞语义，去掉 {@code @Lock} 后 B 会立即完成，断言必然失败。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("图书悲观锁测试")
class BookRepositoryLockTest {

    private static final String ISBN = "9787111636996";

    @Autowired
    private BookRepository bookRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    @DisplayName("第二个事务必须等待第一个事务释放行锁")
    void findWithLockByIsbn_shouldBlockConcurrentTransaction() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch firstLocked = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondDone = new CountDownLatch(1);
        AtomicLong secondElapsedMillis = new AtomicLong();
        try {
            Future<?> first = pool.submit(() -> transactionTemplate.execute(status -> {
                bookRepository.findWithLockByIsbn(ISBN).orElseThrow();
                firstLocked.countDown();
                await(releaseFirst);
                return null;
            }));
            assertTrue(firstLocked.await(5, TimeUnit.SECONDS), "第一个事务应能拿到行锁");

            Future<?> second = pool.submit(() -> {
                long start = System.nanoTime();
                transactionTemplate.execute(status -> {
                    bookRepository.findWithLockByIsbn(ISBN).orElseThrow();
                    return null;
                });
                secondElapsedMillis.set((System.nanoTime() - start) / 1_000_000);
                secondDone.countDown();
            });

            assertFalse(secondDone.await(300, TimeUnit.MILLISECONDS),
                    "第一个事务未释放锁时，第二个事务不应完成");

            releaseFirst.countDown();
            assertTrue(secondDone.await(5, TimeUnit.SECONDS), "释放锁后第二个事务应完成");
            assertTrue(secondElapsedMillis.get() >= 300,
                    "第二个事务的实际等待时间应覆盖第一个事务持锁的时间");

            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
