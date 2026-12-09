package org.example.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 变更-294：登录一次永久有效的配置守卫。
 *
 * <p>踩过两次坑，都是 {@code sa-token.timeout} 这一行：
 * <ul>
 *   <li>{@code ${SA_TOKEN_TIMEOUT:-1}} —— 环境变量缺失时默认值是「1 秒」，登录 1 秒后必掉线，
 *       而健康检查照样全绿，线上表现为「刚登录就什么都点不动」。</li>
 *   <li>{@code ${SA_TOKEN_TIMEOUT:--1}} —— Spring 绑定拿到字面量 {@code "--1"}，启动直接
 *       {@code NumberFormatException: Failed to bind properties under 'sa-token.timeout' to long}，服务起不来。</li>
 * </ul>
 * 所以这一行必须写死 {@code -1}，不许再用占位符。
 */
@DisplayName("Sa-Token 永久登录配置守卫（变更-294）")
class SaTokenTimeoutGuardTest {

    private static List<String> activeLines() throws Exception {
        List<String> lines = new ArrayList<>();
        try (InputStream in = SaTokenTimeoutGuardTest.class.getClassLoader()
                .getResourceAsStream("application.yml")) {
            assertThat(in).as("application.yml 必须在 classpath 上").isNotNull();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.trim().startsWith("#")) {
                    lines.add(line);
                }
            }
        }
        return lines;
    }

    @Test
    @DisplayName("token 有效期必须是写死的 -1，且不许用占位符")
    void tokenTimeoutMustBeHardcodedMinusOne() throws Exception {
        List<String> lines = activeLines();

        assertThat(lines)
                .as("sa-token.timeout 要写死 -1（永不过期）")
                .anySatisfy(line -> assertThat(line.trim()).startsWith("timeout: -1"));

        assertThat(lines)
                .as("这一行不许出现占位符：写 :‑1 会变成 1 秒，写 :--1 会让服务起不来")
                .noneSatisfy(line -> assertThat(line).contains("SA_TOKEN_TIMEOUT"));
    }

    @Test
    @DisplayName("活跃超时也要关掉，否则一直在用的人不受影响、闲一天的人照样掉线")
    void activeTimeoutMustBeDisabled() throws Exception {
        assertThat(activeLines())
                .anySatisfy(line -> assertThat(line.trim()).startsWith("active-timeout: -1"));
    }
}
