package com.jh.knowledgeos.controller;

import com.jh.knowledgeos.common.ApiResponse;
import com.jh.knowledgeos.config.KnowledgeProperties;
import com.jh.knowledgeos.domain.ApiCallAudit;
import com.jh.knowledgeos.dto.ExternalRetrievalRequest;
import com.jh.knowledgeos.service.AclContextResolver;
import com.jh.knowledgeos.service.AuthContext;
import com.jh.knowledgeos.service.ExternalAuditService;
import com.jh.knowledgeos.service.ExternalKnowledgeFacade;
import com.jh.knowledgeos.service.KnowledgeBaseAccessService;
import com.jh.knowledgeos.service.KnowledgeService;
import com.jh.knowledgeos.service.OctopEmployeeIdentity;
import com.jh.knowledgeos.service.OctopEmployeeIdentity.Context;
import com.jh.knowledgeos.service.PlatformEventPublisher;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/external/employee")
public class OctopEmployeeController {
    private final OctopEmployeeIdentity identity;
    private final KnowledgeBaseAccessService access;
    private final ExternalKnowledgeFacade facade;
    private final KnowledgeService knowledge;
    private final AclContextResolver acl;
    private final ExternalAuditService audit;
    private final KnowledgeProperties.External external;

    public OctopEmployeeController(OctopEmployeeIdentity identity, KnowledgeBaseAccessService access,
            ExternalKnowledgeFacade facade, KnowledgeService knowledge, AclContextResolver acl,
            ExternalAuditService audit, KnowledgeProperties properties) {
        this.identity = identity;
        this.access = access;
        this.facade = facade;
        this.knowledge = knowledge;
        this.acl = acl;
        this.audit = audit;
        this.external = properties.external();
    }

    @GetMapping("/bases")
    public ApiResponse<Object> bases(HttpServletRequest request) {
        Context context = authenticate(request);
        long started = System.currentTimeMillis();
        AuthContext.set(context.user);
        try {
            List<Map<String, Object>> visible = visible(context);
            record(context, "GET /employee/bases", null, started);
            return ApiResponse.ok(visible);
        } finally {
            AuthContext.clear();
        }
    }

    @PostMapping("/retrievals")
    public ApiResponse<Object> retrieve(HttpServletRequest request, @Valid @RequestBody ExternalRetrievalRequest body)
            throws Exception {
        Context context = authenticate(request);
        long started = System.currentTimeMillis();
        AuthContext.set(context.user);
        try {
            String baseCode = body.getKnowledgeBaseId();
            String header = request.getHeader("X-Knowledge-Base-Id");
            if (header != null && !header.equals(baseCode)) {
                throw new IllegalArgumentException("请求头与请求体的知识库 ID 不一致");
            }
            Long baseId = visible(context).stream()
                    .filter(row -> baseCode.equals(row.get("knowledgeBaseId")))
                    .map(row -> (Long) row.get("id")).findFirst()
                    .orElseThrow(() -> new SecurityException("当前员工无权检索指定知识库"));
            access.assertRead(baseId);
            Map<String, Object> query = new LinkedHashMap<String, Object>();
            query.put("knowledgeBaseId", baseId);
            query.put("query", body.getQuestion());
            query.put("topK", ExternalKnowledgeFacade.effectiveTopK(body.getTopK()));
            query.put("permissionTags", acl.resolveVerifiedEmployee(context.user));
            query.put("generate", false);
            query.put("source", PlatformEventPublisher.SOURCE_REST);
            Object chunks = knowledge.retrieve(query).get("candidates");
            if (!(chunks instanceof List)) {
                throw new IllegalStateException("检索服务未返回片段列表");
            }
            record(context, "POST /employee/retrievals", baseId, started);
            return ApiResponse.ok(Collections.singletonMap("chunks", chunks));
        } finally {
            AuthContext.clear();
        }
    }

    private Context authenticate(HttpServletRequest request) {
        if (!external.isEnabled()) {
            throw new SecurityException("对外接口服务已关闭");
        }
        return identity.authenticate(request.getHeader("X-API-Key"), request.getHeader("X-Octop-Identity"));
    }

    private List<Map<String, Object>> visible(Context context) {
        return facade.employeeBases(context.credential.getKnowledgeBaseId(), base -> access.canRead(context.user, base));
    }

    private void record(Context context, String method, Long baseId, long started) {
        audit.record(context.credential, ApiCallAudit.CHANNEL_REST, method, baseId, 200,
                System.currentTimeMillis() - started, "AKB employee " + context.user.getId());
    }
}
