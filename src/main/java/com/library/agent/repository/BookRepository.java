package com.library.agent.repository;

import com.library.agent.entity.Book;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface BookRepository extends JpaRepository<Book, Long> {
    Optional<Book> findByIsbn(String isbn);

    /**
     * 借还书专用：在事务内对图书行加写锁。
     *
     * <p>普通 {@link #findByIsbn(String)} 读到 AVAILABLE 后、写回 BORROWED 之前，
     * 另一个事务可能也读到 AVAILABLE，两个读者会同时借到同一本书。
     * 加锁后第二个事务会阻塞到第一个事务提交，再基于最新状态判断。</p>
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Book> findWithLockByIsbn(String isbn);

    List<Book> findByTitleContaining(String keyword);
}
