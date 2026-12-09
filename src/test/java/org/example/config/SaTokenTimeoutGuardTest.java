package org.example.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 变更-294：登录一次永久有效的配置守卫。
 *
 * <p>坑：Spring 占位符 {@code ${NAME:default}} 里，默认值紧跟在第一个冒号后面。
 * 想表达「默认 -1」必须写成 {@code ${SA_TOKEN_TIMEOUT:--1}}。
 * 写成 {@code ${SA_TOKEN_TIMEOUT:-1}} 时，环境变量缺失会解析成 <b>1 秒</b>，
 * 表现是「刚登录就掉线、什么都点不动」，而且健康检查全绿，极难发现。
 */
@DisplayName("Sa-Token 永久登录配置守卫（变更-294）")
class SaTokenTimeoutGuardTest {

    @Test
    @DisplayName("token 有效期默认值必须是 -1，不能写成 1")
    void tokenTimeoutDefaultMustBeMinusOne() throws Exception {
        String yml;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("application.yml")) {
            assertThat(in).as("application.yml 必须在 classpath 上").isNotNull();
            yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(yml)
                .as("要写成 ${SA_TOKEN_TIMEOUT:--1}；写成 ${SA_TOKEN_TIMEOUT:-1} 会解析成 1 秒，所有人登录后 1 秒掉线")
                .contains("${SA_TOKEN_TIMEOUT:--1}");

        assertThat(yml)
                .as("不允许出现 ${SA_TOKEN_TIMEOUT:-1}（少了那个负号，默认值变成 1 秒）")
                .doesNotContain("${SA_TOKEN_TIMEOUT:-1}");
    }
}
