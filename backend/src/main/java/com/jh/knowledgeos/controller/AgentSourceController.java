package com.jh.knowledgeos.controller;

import com.jh.knowledgeos.common.ApiResponse;
import com.jh.knowledgeos.common.Permissions;
import com.jh.knowledgeos.domain.User;
import com.jh.knowledgeos.mapper.AclPersistenceMapper;
import com.jh.knowledgeos.service.AuthContext;
import com.jh.knowledgeos.service.KnowledgeBaseAccessService;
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

    public AgentSourceController(KnowledgeBaseAccessService access, @Qualifier("aclPersistenceMapper") AclPersistenceMapper acl) {
        this.access = access;
        this.acl = acl;
    }

    public static class Search {
        public Long knowledgeBaseId;
        public String keyword;
    }

    @PostMapping("/api/knowledge/agent/sources")
    public ApiResponse<List<Map<String, Object>>> sources(@RequestBody Search search) {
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
        return ApiResponse.ok(acl.agentSources(search.knowledgeBaseId, user.getUserCode(), keyword));
    }
}
