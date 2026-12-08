package com.cwnupaa.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Duration;
import java.util.List;

@Service
public class LuoguAccountResolver {
    private final RestTemplate http = new RestTemplateBuilder()
            .setConnectTimeout(Duration.ofSeconds(3))
            .setReadTimeout(Duration.ofSeconds(5))
            .build();

    public String resolve(String account) {
        String keyword = account.strip();
        if (keyword.isEmpty()) return "";
        if (keyword.length() > 100 || keyword.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请填写有效的洛谷用户名或数字 UID");
        }
        if (keyword.matches("[0-9]+")) return canonicalUid(keyword);

        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.set(HttpHeaders.USER_AGENT, "Mozilla/5.0");
        headers.set(HttpHeaders.REFERER, "https://www.luogu.com.cn/");
        headers.set("X-Requested-With", "XMLHttpRequest");
        JsonNode result;
        try {
            var uri = UriComponentsBuilder.fromHttpUrl("https://www.luogu.com.cn/api/user/search")
                    .queryParam("keyword", "{keyword}").encode().buildAndExpand(keyword).toUri();
            result = http.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class).getBody();
        } catch (RestClientException e) {
            throw new IllegalArgumentException("洛谷用户查询暂不可用，请稍后重试或填写数字 UID");
        }
        if (result == null || !result.path("users").isArray()) {
            throw new IllegalArgumentException("洛谷返回了无效的用户搜索结果，请稍后重试或填写数字 UID");
        }
        String uid = null;
        for (JsonNode user : result.path("users")) {
            if (!keyword.equals(user.path("name").asText())) continue;
            if (uid != null) throw new IllegalArgumentException("未找到唯一匹配的洛谷用户，请绑定数字 UID");
            uid = canonicalUid(user.path("uid").asText());
        }
        if (uid == null) throw new IllegalArgumentException("未找到唯一匹配的洛谷用户，请核对完整用户名或绑定数字 UID");
        return uid;
    }

    private static String canonicalUid(String uid) {
        if (!uid.matches("0*[1-9][0-9]*") || uid.length() > 100) {
            throw new IllegalArgumentException("洛谷 UID 必须为正整数");
        }
        return uid.replaceFirst("^0+", "");
    }
}
