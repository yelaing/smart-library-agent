package com.library.agent.tools;

import com.library.agent.entity.Book;
import com.library.agent.entity.BookStatus;
import com.library.agent.entity.BorrowRecord;
import com.library.agent.repository.BookRepository;
import com.library.agent.repository.BorrowRecordRepository;
import com.library.agent.service.RecommendationService;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Agent 工具集：只做 LLM 参数适配与结果格式化，业务逻辑下沉到 Service。
 */
public class LibraryTool {

    private static final Logger log = LoggerFactory.getLogger(LibraryTool.class);
    private static final Pattern ISBN_PATTERN = Pattern.compile("^(?:\\d{9}[\\dXx]|\\d{13})$");
    private static final int MAX_BORROWER_LENGTH = 50;
    private static final int MAX_KEYWORD_LENGTH = 100;
    private static final int MAX_QUERY_LENGTH = 200;

    private final BookRepository bookRepository;
    private final BorrowRecordRepository borrowRecordRepository;
    private final TransactionTemplate transactionTemplate;
    private final RecommendationService recommendationService;

    public LibraryTool(BookRepository bookRepository,
                       BorrowRecordRepository borrowRecordRepository,
                       TransactionTemplate transactionTemplate,
                       RecommendationService recommendationService) {
        this.bookRepository = bookRepository;
        this.borrowRecordRepository = borrowRecordRepository;
        this.transactionTemplate = transactionTemplate;
        this.recommendationService = recommendationService;
    }

    @Tool(name = "search_book", description = "按书名关键词搜索图书，返回匹配的图书列表及其库存状态")
    public String searchBook(
            @ToolParam(name = "keyword", description = "书名关键词，支持模糊匹配") String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return "请输入书名关键词";
        }
        if (keyword.trim().length() > MAX_KEYWORD_LENGTH) {
            return "关键词过长，请缩短到 " + MAX_KEYWORD_LENGTH + " 个字符以内";
        }
        String normalized = keyword.trim();
        var books = bookRepository.findByTitleContaining(normalized);
        log.info("工具执行 search_book: keyword={}, hits={}", normalized, books.size());
        if (books.isEmpty()) {
            return "未找到包含「" + normalized + "」的图书";
        }
        StringBuilder sb = new StringBuilder("【搜索结果】\n");
        for (Book book : books) {
            sb.append(formatBook(book)).append("\n");
        }
        return sb.toString();
    }

    @Tool(name = "query_stock", description = "通过ISBN精确查询某本书的库存状态和位置")
    public String queryStock(@ToolParam(name = "isbn", description = "图书ISBN编号") String isbn) {
        String isbnError = validateIsbn(isbn);
        if (isbnError != null) {
            return "查询失败：" + isbnError;
        }
        String normalized = isbn.trim();
        log.info("工具执行 query_stock: isbn={}", normalized);
        return bookRepository.findByIsbn(normalized)
                .map(book -> String.format("《%s》- 状态：%s | 位置：%s", book.getTitle(), book.getStatus().getLabel(), book.getLocation()))
                .orElse("未找到ISBN为 " + normalized + " 的图书");
    }

    @Tool(name = "borrow_book", description = "借阅图书。需要提供ISBN和借阅人姓名")
    public String borrowBook(
            @ToolParam(name = "isbn", description = "图书ISBN编号") String isbn,
            @ToolParam(name = "borrower", description = "借阅人姓名") String borrower) {
        String isbnError = validateIsbn(isbn);
        if (isbnError != null) {
            return "借阅失败：" + isbnError;
        }
        if (borrower == null || borrower.isBlank()) {
            return "借阅失败：请提供借阅人姓名";
        }
        if (borrower.trim().length() > MAX_BORROWER_LENGTH) {
            return "借阅失败：借阅人姓名不能超过 " + MAX_BORROWER_LENGTH + " 个字符";
        }
        String normalizedIsbn = isbn.trim();
        String normalizedBorrower = borrower.trim();
        return transactionTemplate.execute(status -> {
            Book book = bookRepository.findWithLockByIsbn(normalizedIsbn).orElse(null);
            if (book == null) {
                return "借阅失败：未找到ISBN为 " + normalizedIsbn + " 的图书";
            }
            if (book.getStatus() == BookStatus.BORROWED) {
                return "借阅失败：《" + book.getTitle() + "》已被借出，暂时无法借阅。请在回答开头先明确告知读者本次借阅未成功。";
            }
            book.setStatus(BookStatus.BORROWED);
            bookRepository.save(book);
            borrowRecordRepository.save(new BorrowRecord(book, normalizedBorrower));
            log.info("工具执行 borrow_book: borrower={}, isbn={}, title={}",
                    normalizedBorrower, normalizedIsbn, book.getTitle());
            return "借阅成功！《" + book.getTitle() + "》已登记到「" + normalizedBorrower
                    + "」名下，请于30天内归还。";
        });
    }

    @Tool(name = "return_book", description = "归还已借出的图书")
    public String returnBook(@ToolParam(name = "isbn", description = "图书ISBN编号") String isbn) {
        String isbnError = validateIsbn(isbn);
        if (isbnError != null) {
            return "归还失败：" + isbnError;
        }
        String normalizedIsbn = isbn.trim();
        return transactionTemplate.execute(status -> {
            Book book = bookRepository.findWithLockByIsbn(normalizedIsbn).orElse(null);
            if (book == null) {
                return "归还失败：未找到ISBN为 " + normalizedIsbn + " 的图书";
            }
            if (book.getStatus() != BookStatus.BORROWED) {
                return "归还失败：《" + book.getTitle() + "》当前状态为「" + book.getStatus().getLabel() + "」，无需归还。";
            }
            book.setStatus(BookStatus.AVAILABLE);
            bookRepository.save(book);

            borrowRecordRepository.findTopByBookIdAndReturnDateIsNullOrderByBorrowDateDesc(book.getId())
                    .ifPresent(record -> {
                        record.setReturnDate(java.time.LocalDateTime.now());
                        borrowRecordRepository.save(record);
                    });

            log.info("工具执行 return_book: isbn={}, title={}", normalizedIsbn, book.getTitle());
            return "归还成功！《" + book.getTitle() + "》已归还入库。";
        });
    }

    @Tool(name = "recommend_book", description = "根据用户的模糊需求推荐图书。用户可以说想看某类主题或风格的书，Agent 会通过语义检索匹配最相关的馆藏图书。优先使用此工具处理推荐类请求")
    public String recommendBook(
            @ToolParam(name = "query", description = "用户的阅读需求描述，如'想学并发编程'、'对设计模式感兴趣'") String query) {
        if (query == null || query.isBlank()) {
            return "请描述你想看的主题，例如「想学并发编程」";
        }
        if (query.trim().length() > MAX_QUERY_LENGTH) {
            return "描述过长，请缩短到 " + MAX_QUERY_LENGTH + " 个字符以内";
        }
        String normalizedQuery = query.trim();
        if (!recommendationService.isReady()) {
            log.warn("工具执行 recommend_book 失败: 向量索引未就绪, query={}", normalizedQuery);
            return "推荐服务暂不可用，向量索引为空。请确认图书数据已初始化。";
        }
        try {
            List<Book> books = recommendationService.search(normalizedQuery);
            if (books.isEmpty()) {
                return "抱歉，没有找到与「" + normalizedQuery + "」相关的馆藏图书。";
            }
            StringBuilder sb = new StringBuilder("【智能推荐 - 语义检索结果】\n");
            for (Book book : books) {
                sb.append(formatBook(book)).append("\n");
            }
            sb.append("\n如需借阅，请告诉我 ISBN 编号和借阅人姓名。");
            return sb.toString();
        } catch (Exception e) {
            log.error("工具执行 recommend_book 失败: query={}", normalizedQuery, e);
            return "推荐服务暂时不可用，请稍后重试或使用 search_book 按书名关键词搜索。";
        }
    }

    private String validateIsbn(String isbn) {
        if (isbn == null || isbn.isBlank()) {
            return "请提供 ISBN 编号";
        }
        if (!ISBN_PATTERN.matcher(isbn.trim()).matches()) {
            return "ISBN 格式不正确，应为 10 位或 13 位数字";
        }
        return null;
    }

    private String formatBook(Book book) {
        return String.format("[%s] 《%s》- %s | 状态：%s | 位置：%s",
                book.getIsbn(), book.getTitle(), book.getAuthor(), book.getStatus().getLabel(), book.getLocation());
    }
}
