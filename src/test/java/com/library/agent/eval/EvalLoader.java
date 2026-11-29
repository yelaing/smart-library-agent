package com.library.agent.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 逐行读取 JSONL 黄金集。
 *
 * <p>用 JSONL 而不是一个大数组：单条用例一行，diff 时能看清改了哪条，
 * 也允许空行和 {@code //} 注释行便于分组。</p>
 */
public final class EvalLoader {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private EvalLoader() {
    }

    public static List<EvalCase> load(String classpathLocation) {
        InputStream in = EvalLoader.class.getClassLoader().getResourceAsStream(classpathLocation);
        if (in == null) {
            throw new IllegalStateException("评估集不存在: " + classpathLocation);
        }
        List<EvalCase> cases = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            int lineNo = 0;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (line.isBlank() || line.trim().startsWith("//")) {
                    continue;
                }
                cases.add(parse(line, classpathLocation, lineNo));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("读取评估集失败: " + classpathLocation, e);
        }
        if (cases.isEmpty()) {
            throw new IllegalStateException("评估集为空: " + classpathLocation);
        }
        return cases;
    }

    private static EvalCase parse(String line, String location, int lineNo) {
        try {
            return MAPPER.readValue(line, EvalCase.class);
        } catch (IOException e) {
            throw new IllegalStateException("解析评估集失败: " + location + ":" + lineNo, e);
        }
    }
}
