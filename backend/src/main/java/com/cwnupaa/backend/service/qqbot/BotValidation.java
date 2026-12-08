package com.cwnupaa.backend.service.qqbot;

import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;

public final class BotValidation {
    // Official OpenIDs are opaque; keep them safe as a path segment and reject old numeric group numbers.
    static final String GROUP_OPEN_ID_PATTERN = "^[A-Za-z0-9_-]{16,128}$";
    private static final Pattern GROUP_OPEN_ID = Pattern.compile(GROUP_OPEN_ID_PATTERN);
    private static final Pattern LEGACY_GROUP_NUMBER = Pattern.compile("[1-9][0-9]{4,14}");
    private static final Pattern APP_ID = Pattern.compile("[1-9][0-9]{0,31}");

    private BotValidation() {}

    public static boolean isGroupOpenId(String id) {
        return id != null && GROUP_OPEN_ID.matcher(id).matches();
    }

    public static String group(String id) {
        if (!isGroupOpenId(id)) throw new IllegalArgumentException("请填写 QQ 官方群 OpenID");
        return id;
    }

    static boolean isAppId(String id) {
        return id != null && APP_ID.matcher(id).matches();
    }

    public static List<String> groups(List<String> ids, List<String> previous) {
        if (ids == null) return new ArrayList<>();
        if (ids.size() > 100) throw new IllegalArgumentException("最多配置100个群");
        var validated = new LinkedHashSet<String>();
        for (String id : ids) {
            boolean legacy = id != null && LEGACY_GROUP_NUMBER.matcher(id).matches() && previous != null && previous.contains(id);
            validated.add(legacy ? id : group(id));
        }
        return new ArrayList<>(validated);
    }
    public static URI httpEndpoint(String value) {
        try {
            URI uri = URI.create(value);
            if (!Set.of("https", "http").contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getFragment() != null || uri.getQuery() != null || value.length() > 1024) throw new IllegalArgumentException();
            return uri;
        } catch (Exception e) { throw new IllegalArgumentException("请填写有效的 http/https 服务地址"); }
    }
    public static String secret(String value, int max) {
        if (value != null && (value.length() > max || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0))
            throw new IllegalArgumentException("密钥长度或格式不合法");
        return value;
    }
    public static void publicImage(String value) {
        try {
            URI uri = URI.create(value);
            if (value.length() > 2048 || !"https".equals(uri.getScheme()) || uri.getUserInfo() != null
                    || uri.getFragment() != null || uri.getHost() == null || !com.cwnupaa.backend.utils.DeploymentUrls.imageHosts().contains(uri.getHost().toLowerCase(Locale.ROOT))
                    || uri.getPort() != -1 && uri.getPort() != 443) throw new IllegalArgumentException();
        } catch (Exception e) { throw new IllegalArgumentException("图片请使用协会官网公开的 HTTPS 图片链接，其他图片请先上传官网"); }
    }
    public static void range(int v, int min, int max, String name) {
        if (v < min || v > max) throw new IllegalArgumentException(name + "需在" + min + "–" + max + "之间");
    }
}
