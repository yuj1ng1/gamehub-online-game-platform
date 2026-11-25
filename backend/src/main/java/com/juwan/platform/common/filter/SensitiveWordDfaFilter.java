package com.juwan.platform.common.filter;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 启动时构建只读前缀树，匹配时忽略空白，输出时保留原始文本的其他字符。 */
@Component
public final class SensitiveWordDfaFilter {

    private final Node root = new Node();

    @Autowired
    public SensitiveWordDfaFilter() throws IOException {
        this(readDictionary());
    }

    public SensitiveWordDfaFilter(Collection<String> words) {
        for (String word : words) {
            String value = word.strip();
            if (value.isEmpty() || value.startsWith("#")) {
                continue;
            }
            Node node = root;
            for (int point : value.codePoints().toArray()) {
                if (!isIgnored(point)) {
                    node = node.next.computeIfAbsent(normalize(point), ignored -> new Node());
                }
            }
            if (node != root) {
                node.terminal = true;
            }
        }
    }

    public void requireClean(String text) {
        if (text != null && !matches(text.codePoints().toArray()).isEmpty()) {
            throw new BizException(ErrorCode.SENSITIVE_WORD_BLOCKED);
        }
    }

    public String mask(String text) {
        int[] points = text.codePoints().toArray();
        BitSet matched = matches(points);
        if (matched.isEmpty()) {
            return text;
        }

        StringBuilder result = new StringBuilder(text.length());
        for (int index = 0; index < points.length; index++) {
            result.appendCodePoint(matched.get(index) ? '*' : points[index]);
        }
        return result.toString();
    }

    private BitSet matches(int[] points) {
        BitSet matched = new BitSet(points.length);
        for (int start = 0; start < points.length; start++) {
            if (isIgnored(points[start])) {
                continue;
            }

            Node node = root;
            for (int cursor = start; cursor < points.length; cursor++) {
                if (isIgnored(points[cursor])) {
                    continue;
                }
                node = node.next.get(normalize(points[cursor]));
                if (node == null) {
                    break;
                }
                if (node.terminal) {
                    // 按原文位置标记，重叠命中合并，夹在词内的空白也按一字一星替换。
                    matched.set(start, cursor + 1);
                }
            }
        }
        return matched;
    }

    private boolean isIgnored(int point) {
        return Character.isWhitespace(point)
                || Character.isSpaceChar(point)
                || point == 0x200B
                || point == 0xFEFF;
    }

    private int normalize(int point) {
        int narrow = point >= 0xFF01 && point <= 0xFF5E ? point - 0xFEE0 : point;
        return Character.toLowerCase(narrow);
    }

    private static List<String> readDictionary() throws IOException {
        try (InputStream stream = new ClassPathResource("sensitive-words.txt").getInputStream()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }

    private static final class Node {

        private final Map<Integer, Node> next = new HashMap<>();
        private boolean terminal;
    }
}
