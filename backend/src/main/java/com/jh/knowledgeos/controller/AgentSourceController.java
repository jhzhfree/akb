package com.jh.knowledgeos.controller;

import com.jh.knowledgeos.common.ApiResponse;
import com.jh.knowledgeos.common.Permissions;
import com.jh.knowledgeos.domain.User;
import com.jh.knowledgeos.mapper.AclPersistenceMapper;
import com.jh.knowledgeos.service.AuthContext;
import com.jh.knowledgeos.service.KnowledgeBaseAccessService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.web.bind.annotation.RequestHeader;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Session-bound catalog for agents. No caller-supplied identity or permission tags. */
@RestController
public class AgentSourceController {
    private final KnowledgeBaseAccessService access;
    private final AclPersistenceMapper acl;
    private final String gatewayKey;

    public AgentSourceController(KnowledgeBaseAccessService access, @Qualifier("aclPersistenceMapper") AclPersistenceMapper acl,
        @Value("${AKB_GATEWAY_KEY:}") String gatewayKey) {
        this.gatewayKey = gatewayKey;
        this.access = access;
        this.acl = acl;
    }

    public static class Search {
        public Long knowledgeBaseId;
        public String keyword;
        public String expectedSubject;
    }

    @PostMapping("/api/knowledge/agent/sources")
    public ApiResponse<List<Map<String, Object>>> sources(@RequestBody Search search) {
        User user = authorize(search);
        return ApiResponse.ok(acl.agentSources(search.knowledgeBaseId, user.getUserCode(), search.keyword.trim()));
    }

    @PostMapping("/api/knowledge/agent/passages")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> passages(@RequestBody Search search,
        @RequestHeader(value = "X-AKB-Gateway", required = false) String key) {
        if (gatewayKey.length() < 32 || key == null || !MessageDigest.isEqual(
                gatewayKey.getBytes(StandardCharsets.UTF_8), key.getBytes(StandardCharsets.UTF_8))) {
            throw new SecurityException("正文仅限已授权网关访问");
        }
        User user = authorize(search);
        if (!user.getUserCode().equals(search.expectedSubject)) {
            throw new SecurityException("知识库身份与网关映射不一致");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
            ApiResponse.ok(acl.agentPassages(search.knowledgeBaseId, user.getUserCode(), search.keyword.trim())));
    }

    private User authorize(Search search) {
        User user = AuthContext.get();
        if (user == null || !"ACTIVE".equals(user.getStatus()) || user.getUserCode() == null
            || user.getUserCode().trim().isEmpty()) {
            throw new SecurityException("需要有效的知识库登录身份");
        }
        Permissions.require(Permissions.SEARCH_QUERY);
        String keyword = search.keyword == null ? "" : search.keyword.trim();
        if (search.knowledgeBaseId == null || search.knowledgeBaseId <= 0 || keyword.isEmpty() || keyword.length() > 80) {
            throw new IllegalArgumentException("需要知识库编号及 1 至 80 字符的关键词");
        }
        access.assertRead(search.knowledgeBaseId);
        return user;
    }
}
