package com.xixi.log.mask;

import java.util.regex.Pattern;

/**
 * 日志脱敏：把 JSON 请求体、URL 查询串里常见的敏感字段的值替换成 ******。
 * 字段名匹配不区分大小写；想增加敏感字段，改 SENSITIVE_KEYS。
 */
public final class SensitiveMasker {

    private static final String SENSITIVE_KEYS =
            "password|passwd|pwd|secret|token|accessToken|refreshToken|authorization|apiKey|idCard|bankCard";
    private static final String MASK = "******";

    /** JSON：  "password" : "xxx"  →  "password" : "******"（只处理字符串值） */
    private static final Pattern JSON_STRING_VALUE = Pattern.compile(
            "(?i)(\"(?:" + SENSITIVE_KEYS + ")\"\\s*:\\s*)\"(?:\\\\.|[^\"\\\\])*\"");

    /** 查询串：  password=xxx&  →  password=******& */
    private static final Pattern QUERY_VALUE = Pattern.compile(
            "(?i)((?:^|&)(?:" + SENSITIVE_KEYS + ")=)[^&]*");

    private SensitiveMasker() {
    }

    public static String maskJson(String json) {
        return json == null ? null : JSON_STRING_VALUE.matcher(json).replaceAll("$1\"" + MASK + "\"");
    }

    public static String maskQuery(String query) {
        return query == null ? null : QUERY_VALUE.matcher(query).replaceAll("$1" + MASK);
    }
}
