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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.servlet.http.HttpServletRequest;
import javax.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Exposes identity-bound knowledge discovery and retrieval to registered employee workloads. */
@RestController
@RequestMapping("/api/v1/external/employee")
public class OctopEmployeeController {
    private static final int MAX_EXCERPTS = 5;
    private static final Pattern EVIDENCE_CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}");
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
    public ApiResponse<Object> retrieve(HttpServletRequest request, @Valid @RequestBody ExternalRetrievalRequest body,
            @RequestParam(defaultValue = "raw") String view)
            throws Exception {
        Context context = authenticate(request);
        long started = System.currentTimeMillis();
        AuthContext.set(context.user);
        try {
            if (!"raw".equals(view) && !"excerpt".equals(view)) {
                throw new IllegalArgumentException("检索视图只能是 raw 或 excerpt");
            }
            String baseCode = body.getKnowledgeBaseId();
            String header = request.getHeader("X-Knowledge-Base-Id");
            if (header != null && !header.equals(baseCode)) {
                throw new IllegalArgumentException("请求头与请求体的知识库 ID 不一致");
            }
            Long baseId = facade.employeeBaseId(context.credential.getKnowledgeBaseId(), baseCode,
                    base -> access.canRead(context.user, base));
            access.assertRead(baseId);
            int topK = ExternalKnowledgeFacade.effectiveTopK(body.getTopK());
            boolean excerptView = "excerpt".equals(view);
            if (excerptView) topK = Math.min(topK, MAX_EXCERPTS);
            Map<String, Object> query = new LinkedHashMap<String, Object>();
            query.put("knowledgeBaseId", baseId);
            query.put("query", body.getQuestion());
            query.put("topK", topK);
            query.put("permissionTags", acl.resolveVerifiedEmployee(context.user));
            query.put("generate", false);
            query.put("source", PlatformEventPublisher.SOURCE_REST);
            Object chunks = knowledge.retrieve(query).get("candidates");
            if (!(chunks instanceof List)) {
                throw new IllegalStateException("检索服务未返回片段列表");
            }
            record(context, "POST /employee/retrievals", baseId, started);
            Object visibleChunks = excerptView ? excerpts((List<?>) chunks, topK) : chunks;
            return ApiResponse.ok(Collections.singletonMap("chunks", visibleChunks));
        } finally {
            AuthContext.clear();
        }
    }

    private static List<Map<String, Object>> excerpts(List<?> chunks, int limit) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : chunks) {
            if (!(item instanceof Map)) continue;
            Map<?, ?> candidate = (Map<?, ?>) item;
            Object rawContent = candidate.get("content");
            if (!(rawContent instanceof String) || ((String) rawContent).trim().isEmpty()) continue;
            String content = (String) rawContent;
            Map<String, Object> excerpt = new LinkedHashMap<>();
            excerpt.put("content", clip(content, 1200));
            excerpt.put("truncated", content.codePointCount(0, content.length()) > 1200);
            copyText(excerpt, "title", candidate.get("title"));
            Object metadata = candidate.get("metadata");
            if (metadata instanceof Map) {
                Map<?, ?> source = (Map<?, ?>) metadata;
                copyText(excerpt, "source_name", source.get("source_name"));
                Object evidence = source.get("evidence_code");
                if (evidence instanceof String && EVIDENCE_CODE.matcher((String) evidence).matches()) {
                    excerpt.put("evidence_code", evidence);
                }
                Object page = source.get("page_no");
                if (page instanceof Integer && (Integer) page > 0) excerpt.put("page_no", page);
            }
            result.add(excerpt);
            if (result.size() == limit) break;
        }
        return result;
    }

    private static void copyText(Map<String, Object> excerpt, String field, Object value) {
        if (value instanceof String && !((String) value).trim().isEmpty()) {
            excerpt.put(field, clip((String) value, 200));
        }
    }

    private static String clip(String value, int maxCodePoints) {
        int count = value.codePointCount(0, value.length());
        return count <= maxCodePoints ? value : value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
    }

    private Context authenticate(HttpServletRequest request) {
        if (!external.isEnabled()) {
            throw new SecurityException("对外接口服务已关闭");
        }
        return identity.authenticate(request.getHeader("X-API-Key"), request.getHeader("X-Octop-Identity"),
                request.getHeader("X-QwenPaw-Identity"));
    }

    private List<Map<String, Object>> visible(Context context) {
        return facade.employeeBases(context.credential.getKnowledgeBaseId(), base -> access.canRead(context.user, base));
    }

    private void record(Context context, String method, Long baseId, long started) {
        audit.record(context.credential, ApiCallAudit.CHANNEL_REST, method, baseId, 200,
                System.currentTimeMillis() - started, "AKB employee " + context.user.getId());
    }
}
