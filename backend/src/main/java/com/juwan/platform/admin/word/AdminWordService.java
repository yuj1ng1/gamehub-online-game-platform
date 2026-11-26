package com.juwan.platform.admin.word;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.juwan.platform.admin.AdminFields;
import com.juwan.platform.admin.audit.AdminAuditLog;
import com.juwan.platform.admin.audit.AdminAuditLogMapper.Action;
import com.juwan.platform.admin.word.mapper.WordDrawGuessMapper;
import com.juwan.platform.admin.word.mapper.WordUndercoverPairMapper;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.api.PageResult;
import com.juwan.platform.common.exception.BizException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** 在同一事务内更新词库和审计，提交后立即替换对应的不可变快照。 */
@Service
public class AdminWordService {

    private static final Pattern DRAW_WORD = Pattern.compile("[\\p{IsHan}]{2,8}");

    private final WordDrawGuessMapper draws;
    private final WordUndercoverPairMapper pairs;
    private final DrawGuessWordSnapshot drawSnapshot;
    private final UndercoverWordSnapshot pairSnapshot;
    private final AdminAuditLog audit;
    private final TransactionTemplate transaction;

    public AdminWordService(
            WordDrawGuessMapper draws,
            WordUndercoverPairMapper pairs,
            DrawGuessWordSnapshot drawSnapshot,
            UndercoverWordSnapshot pairSnapshot,
            AdminAuditLog audit,
            PlatformTransactionManager manager
    ) {
        this.draws = draws;
        this.pairs = pairs;
        this.drawSnapshot = drawSnapshot;
        this.pairSnapshot = pairSnapshot;
        this.audit = audit;
        this.transaction = new TransactionTemplate(manager);
    }

    public PageResult<WordDrawGuess> drawWords(Filter filter) {
        Page<WordDrawGuess> page = AdminFields.page(filter.page(), filter.size());
        String keyword = filter.keyword();
        String category = filter.category();
        draws.selectPage(page, Wrappers.lambdaQuery(WordDrawGuess.class)
                .like(!keyword.isEmpty(), WordDrawGuess::getWordText, keyword)
                .eq(!category.isEmpty(), WordDrawGuess::getCategory, category)
                .eq(filter.enabled() != null, WordDrawGuess::isEnabled, filter.enabled())
                .orderByDesc(WordDrawGuess::getId));
        return result(page);
    }

    public PageResult<WordUndercoverPair> undercoverWords(Filter filter) {
        Page<WordUndercoverPair> page = AdminFields.page(filter.page(), filter.size());
        String keyword = filter.keyword();
        String category = filter.category();
        pairs.selectPage(page, Wrappers.lambdaQuery(WordUndercoverPair.class)
                .and(!keyword.isEmpty(), q -> q.like(WordUndercoverPair::getWordA, keyword)
                        .or()
                        .like(WordUndercoverPair::getWordB, keyword))
                .eq(!category.isEmpty(), WordUndercoverPair::getCategory, category)
                .eq(filter.enabled() != null, WordUndercoverPair::isEnabled, filter.enabled())
                .orderByDesc(WordUndercoverPair::getId));
        return result(page);
    }

    public WordDrawGuess saveDraw(
            long adminId,
            Long id,
            DrawInput input
    ) {
        String word = validateDrawWord(input.wordText());
        String category = category(input.category());
        return commit(drawSnapshot::refresh, () -> {
            WordDrawGuess row = id == null ? new WordDrawGuess() : lockDraw(id);
            row.setWordText(word);
            row.setWordLength(word.codePointCount(0, word.length()));
            row.setCategory(category);
            row.setEnabled(input.enabled() == null ? id == null || row.isEnabled() : input.enabled());
            if (id == null) {
                draws.insert(row);
            } else {
                draws.updateById(row);
            }
            record(
                    adminId,
                    "DRAW_GUESS",
                    row.getId(),
                    id == null ? "新增" : "修改",
                    row.isEnabled()
            );
            return row;
        });
    }

    public WordUndercoverPair savePair(
            long adminId,
            Long id,
            PairInput input
    ) {
        String wordA = wordPart(input.wordA());
        String wordB = wordPart(input.wordB());
        String category = category(input.category());
        return commit(pairSnapshot::refresh, () -> {
            if (pairs.equivalent(wordA, wordB)) {
                throw new BizException(ErrorCode.ADMIN_CONFLICT, "两个词语必须不同");
            }
            WordUndercoverPair row = id == null ? new WordUndercoverPair() : lockPair(id);
            row.setWordA(wordA);
            row.setWordB(wordB);
            row.setCategory(category);
            row.setEnabled(input.enabled() == null ? id == null || row.isEnabled() : input.enabled());
            if (id == null) {
                pairs.insert(row);
            } else {
                pairs.updateById(row);
            }
            record(
                    adminId,
                    "UNDERCOVER",
                    row.getId(),
                    id == null ? "新增" : "修改",
                    row.isEnabled()
            );
            return row;
        });
    }

    public void deleteDraw(long adminId, long id) {
        commit(drawSnapshot::refresh, () -> {
            WordDrawGuess row = lockDraw(id);
            draws.deleteById(id);
            record(
                    adminId,
                    "DRAW_GUESS",
                    id,
                    "删除",
                    row.isEnabled()
            );
            return null;
        });
    }

    public void deletePair(long adminId, long id) {
        commit(pairSnapshot::refresh, () -> {
            WordUndercoverPair row = lockPair(id);
            pairs.deleteById(id);
            record(
                    adminId,
                    "UNDERCOVER",
                    id,
                    "删除",
                    row.isEnabled()
            );
            return null;
        });
    }

    private <T> T commit(Runnable refresh, Supplier<T> work) {
        T written;
        try {
            written = transaction.execute(status -> work.get());
        } catch (DuplicateKeyException exception) {
            throw new BizException(ErrorCode.ADMIN_CONFLICT, "词语或正反词对已存在");
        }
        refresh.run();
        return written;
    }

    private WordDrawGuess lockDraw(long id) {
        WordDrawGuess row = draws.selectOne(Wrappers.lambdaQuery(WordDrawGuess.class)
                .eq(WordDrawGuess::getId, id)
                .last("FOR UPDATE"));
        if (row == null) {
            throw new BizException(ErrorCode.ADMIN_CONFLICT, "词条已不存在");
        }
        return row;
    }

    private WordUndercoverPair lockPair(long id) {
        WordUndercoverPair row = pairs.selectOne(Wrappers.lambdaQuery(WordUndercoverPair.class)
                .eq(WordUndercoverPair::getId, id)
                .last("FOR UPDATE"));
        if (row == null) {
            throw new BizException(ErrorCode.ADMIN_CONFLICT, "词对已不存在");
        }
        return row;
    }

    private void record(
            long adminId,
            String library,
            long id,
            String operation,
            boolean enabled
    ) {
        // 审计保留操作和词条 ID，避免记录可用于猜题的正文。
        audit.append(
                adminId,
                Action.WORD_CHANGE,
                "WORD",
                id,
                operation + "词库条目",
                Map.of("library", library, "enabled", enabled)
        );
    }

    private <T> PageResult<T> result(Page<T> page) {
        return new PageResult<>(
                page.getCurrent(),
                page.getSize(),
                page.getTotal(),
                page.getRecords()
        );
    }

    private String validateDrawWord(String input) {
        String word = input == null ? "" : input.strip();
        if (!DRAW_WORD.matcher(word).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "画猜词语须为 2 到 8 个汉字");
        }
        return word;
    }

    private String wordPart(String raw) {
        return AdminFields.text(
                raw,
                "卧底词语",
                16,
                true
        );
    }

    private String category(String raw) {
        return AdminFields.text(
                raw,
                "分类",
                16,
                true
        );
    }

    public record Filter(
            String keyword,
            String category,
            Boolean enabled,
            int page,
            int size
    ) {
        public Filter {
            keyword = keyword == null ? "" : keyword.strip();
            category = category == null ? "" : category.strip();
        }
    }

    public record DrawInput(
            String wordText,
            String category,
            Boolean enabled
    ) {
    }

    public record PairInput(
            String wordA,
            String wordB,
            String category,
            Boolean enabled
    ) {
    }
}
