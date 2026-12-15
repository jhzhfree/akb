package com.jh.knowledgeos.controller;

import com.jh.knowledgeos.common.ApiResponse;
import com.jh.knowledgeos.config.KnowledgeProperties;
import com.jh.knowledgeos.domain.ApiCallAudit;
import com.jh.knowledgeos.domain.ApiKey;
import com.jh.knowledgeos.dto.ExternalIngestRequest;
import com.jh.knowledgeos.dto.ExternalQueryRequest;
import com.jh.knowledgeos.dto.ExternalRetrievalRequest;
import com.jh.knowledgeos.exception.RateLimitException;
import com.jh.knowledgeos.exception.UnauthorizedException;
import com.jh.knowledgeos.service.ExternalAccessService;
import com.jh.knowledgeos.service.ExternalAuditService;
import com.jh.knowledgeos.service.ExternalKnowledgeFacade;
import com.jh.knowledgeos.service.PlatformEventPublisher;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import javax.servlet.http.HttpServletRequest;
import javax.validation.Valid;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Versioned RESTful surface for external business systems.
 *
 * <p>Every endpoint is the console's capability published under a stable contract: an API key
 * decides which knowledge base and which verbs are reachable, and each call is audited under
 * the same trace id that the answer carries.</p>
 */
@RestController
@RequestMapping("/api/v1/external")
@Tag(name = "External RESTful", description = "对外知识服务：版本化 RESTful 接口（API Key 或嵌入令牌鉴权）；跨域由 EmbedCorsFilter 统一处理")
public class ExternalApiController {

    private final ExternalAccessService accessService;

    private final ExternalKnowledgeFacade facade;

    private final ExternalAuditService auditService;

    private final KnowledgeProperties.External properties;

    public ExternalApiController(ExternalAccessService accessService, ExternalKnowledgeFacade facade, ExternalAuditService auditService,
        KnowledgeProperties properties) {
        this.accessService = accessService;
        this.facade = facade;
        this.auditService = auditService;
        this.properties = properties.external();
    }

    @GetMapping("/connection")
    @Operation(summary = "检查服务凭证连接")
    public ApiResponse<Object> connection(HttpServletRequest request) throws Exception {
        return call(request, "GET /connection", null, null, false, (key, kb) -> {
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("connected", Boolean.TRUE);
            result.put("agentIdentityRequired", Boolean.FALSE);
            return result;
        });
    }

    @PostMapping("/kb/retrievals")
    @Operation(summary = "以稳定知识库 ID 检索片段")
    public ApiResponse<Object> retrievals(HttpServletRequest request,
        @RequestHeader(value = "X-Knowledge-Base-Id", required = false) String header,
        @Valid @RequestBody ExternalRetrievalRequest body) throws Exception {
        return call(request, "POST /kb/retrievals", null, ApiKey.SCOPE_READ, false, (key, unused) -> {
            String id = body.getKnowledgeBaseId();
            if (header != null && !header.equals(id)) {
                throw new IllegalArgumentException("请求头与请求体的知识库 ID 不一致");
            }
            Long baseId = facade.visibleBaseId(key.getKnowledgeBaseId(), id);
            Long resolved = accessService.resolveKnowledgeBase(key, baseId);
            Map<String, Object> search = facade.search(key, resolved, body.getQuestion(),
                body.getTopK(), null, PlatformEventPublisher.SOURCE_REST);
            Object chunks = search.get("candidates");
            if (!(chunks instanceof List)) {
                throw new IllegalStateException("检索服务未返回片段列表");
            }
            return Collections.singletonMap("chunks", chunks);
        });
    }

    @GetMapping("/bases")
    @Operation(summary = "列出当前 API Key 可见的知识库")
    public ApiResponse<Object> bases(HttpServletRequest request) throws Exception {
        return call(request, "GET /bases", null, ApiKey.SCOPE_READ, false, (key, kb) -> facade.bases(key.getKnowledgeBaseId()));
    }

    @PostMapping("/query")
    @Operation(summary = "可追溯知识问答：返回答案、引用与 queryId")
    public ApiResponse<Object> query(HttpServletRequest request, @Valid @RequestBody ExternalQueryRequest body) throws Exception {
        return call(request, "POST /query", body.getKnowledgeBaseId(), (key, kb) -> facade.query(kb, body.getQuestion(), body.getTopK(),
            body.getPermissionTags(), body.getAnswerFormat(), body.getMinScore()));
    }

    @PostMapping("/search")
    @Operation(summary = "只检索不生成答案：返回候选、重排结果与引用")
    public ApiResponse<Object> search(HttpServletRequest request, @Valid @RequestBody ExternalQueryRequest body) throws Exception {
        return call(request, "POST /search", body.getKnowledgeBaseId(), (key, kb) -> facade.search(kb, body.getQuestion(), body.getTopK(),
            body.getPermissionTags(), body.getMinScore()));
    }

    @GetMapping("/cards")
    @Operation(summary = "知识卡片清单")
    public ApiResponse<Object> cards(HttpServletRequest request, @RequestParam(value = "knowledgeBaseId", required = false) Long kb) throws Exception {
        return call(request, "GET /cards", kb, (key, resolved) -> facade.cards(resolved, null));
    }

    @GetMapping("/cards/{code}")
    @Operation(summary = "知识卡片详情（含证据链）")
    public ApiResponse<Object> card(HttpServletRequest request, @PathVariable String code, @RequestParam(value = "knowledgeBaseId", required = false)
        Long kb) throws Exception {
        return call(request, "GET /cards/{code}", kb, (key, resolved) -> facade.objectDetail(resolved, "CARD", code, null));
    }

    @GetMapping("/claims")
    @Operation(summary = "断言清单")
    public ApiResponse<Object> claims(HttpServletRequest request, @RequestParam(value = "knowledgeBaseId", required = false) Long kb) throws Exception {
        return call(request, "GET /claims", kb, (key, resolved) -> facade.claims(resolved, null));
    }

    @GetMapping("/claims/{code}")
    @Operation(summary = "断言详情")
    public ApiResponse<Object> claim(HttpServletRequest request, @PathVariable String code, @RequestParam(value = "knowledgeBaseId", required = false)
        Long kb) throws Exception {
        return call(request, "GET /claims/{code}", kb, (key, resolved) -> facade.objectDetail(resolved, "CLAIM", code, null));
    }

    @GetMapping("/evidence/{code}")
    @Operation(summary = "证据原文与出处")
    public ApiResponse<Object> evidence(HttpServletRequest request, @PathVariable String code, @RequestParam(value = "knowledgeBaseId", required =
        false) Long kb) throws Exception {
        return call(request, "GET /evidence/{code}", kb, (key, resolved) -> facade.objectDetail(resolved, "EVIDENCE", code, null));
    }

    @GetMapping("/graph/{code}")
    @Operation(summary = "实体 / 知识对象的图谱邻域")
    public ApiResponse<Object> graph(HttpServletRequest request, @PathVariable String code, @RequestParam(value = "knowledgeBaseId", required = false)
        Long kb, @RequestParam(value = "depth", required = false) Integer depth, @RequestParam(value = "limit", required = false) Integer limit)
        throws Exception {
        return call(request, "GET /graph/{code}", kb, (key, resolved) -> facade.graph(resolved, code, depth, limit, null));
    }

    @GetMapping("/queries/{queryId}")
    @Operation(summary = "问答链路回放：按 queryId 取回完整检索与生成轨迹")
    public ApiResponse<Object> trace(HttpServletRequest request, @PathVariable String queryId) throws Exception {
        return call(request, "GET /queries/{queryId}", null, ApiKey.SCOPE_READ, false, (key, kb) -> {
            Map<String, Object> trace = facade.trace(queryId);
            if (trace.isEmpty()) {
                return trace;
            }
            Object baseId = trace.get("knowledgeBaseId");
            if (!(baseId instanceof Number)) {
                throw new SecurityException("无法确定此轨迹的知识库归属");
            }
            accessService.resolveKnowledgeBase(key, ((Number) baseId).longValue());
            return trace;
        });
    }

    @GetMapping("/overview")
    @Operation(summary = "知识库概览计数")
    public ApiResponse<Object> overview(HttpServletRequest request, @RequestParam(value = "knowledgeBaseId", required = false) Long kb) throws Exception {
        return call(request, "GET /overview", kb, (key, resolved) -> facade.overview(resolved, null));
    }

    @PostMapping("/documents/text")
    @Operation(summary = "文本接入：走与控制台上传一致的解析与摄入管道")
    public ApiResponse<Object> ingestText(HttpServletRequest request, @Valid @RequestBody ExternalIngestRequest body) throws Exception {
        return call(request, "POST /documents/text", body.getKnowledgeBaseId(), ApiKey.SCOPE_INGEST, true, (key, kb) -> {
            List<String> tags = body.getPermissionTags();
            return facade.ingestText(kb, body.getTitle(), body.getText(), tags == null || tags.isEmpty() ? null : String.join(",", tags));
        });
    }

    /**
     * One gate for the whole channel: enabled, credential, scope, quota, then audit.
     */
    private ApiResponse<Object> call(HttpServletRequest request, String method, Long requestedKb, ExternalCall body) throws Exception {
        return call(request, method, requestedKb, ApiKey.SCOPE_READ, true, body);
    }

    private ApiResponse<Object> call(HttpServletRequest request, String method, Long requestedKb,
        String scope, boolean requiresBase, ExternalCall body) throws Exception {
        long start = System.currentTimeMillis();
        ApiKey key = null;
        // Read once, then hand it to every outcome below. Messages that "缺少 knowledgeBaseId" are
        // only actionable next to the parameters the caller actually sent, so failures carry the
        // same payload successes do.
        Map<String, Object> params = auditService.requestParamsOf(request);
        try {
            if (!properties.isEnabled()) {
                throw new SecurityException("对外接口服务已关闭");
            }
            key = accessService.authenticateEmbed(request);
            if (scope != null) {
                accessService.assertScope(key, scope);
            }
            Long kb = requiresBase ? accessService.resolveKnowledgeBase(key, requestedKb) : null;
            Object data = body.run(key, kb);
            auditService.record(key, ApiCallAudit.CHANNEL_REST, method, kb, 200, System.currentTimeMillis() - start, null,
                params, data, ExternalAccessService.embedTokenOf(request));
            return ApiResponse.ok(data);
        } catch (UnauthorizedException e) {
            auditService.record(key, ApiCallAudit.CHANNEL_REST, method, requestedKb, 401, System.currentTimeMillis() - start, e.getMessage(), params,
                errorBody(401, e), ExternalAccessService.embedTokenOf(request));
            throw e;
        } catch (SecurityException e) {
            auditService.record(key, ApiCallAudit.CHANNEL_REST, method, requestedKb, 403, System.currentTimeMillis() - start, e.getMessage(), params,
                errorBody(403, e), ExternalAccessService.embedTokenOf(request));
            throw e;
        } catch (RateLimitException e) {
            auditService.record(key, ApiCallAudit.CHANNEL_REST, method, requestedKb, 429, System.currentTimeMillis() - start, e.getMessage(), params,
                errorBody(429, e), ExternalAccessService.embedTokenOf(request));
            throw e;
        } catch (IllegalArgumentException e) {
            // 调用方漏传 knowledgeBaseId 或参数非法属于 400，不应记成服务端故障。
            auditService.record(key, ApiCallAudit.CHANNEL_REST, method, requestedKb, 400, System.currentTimeMillis() - start, e.getMessage(), params,
                errorBody(400, e), ExternalAccessService.embedTokenOf(request));
            throw e;
        } catch (Exception e) {
            auditService.record(key, ApiCallAudit.CHANNEL_REST, method, requestedKb, 500, System.currentTimeMillis() - start, e.getMessage(), params,
                errorBody(500, e), ExternalAccessService.embedTokenOf(request));
            throw e;
        }
    }

    /**
     * The answer a failed call really returned, not just the status code.
     *
     * <p>A rejection is the call an operator has to explain to the caller, so the audit row carries
     * the same body the caller received: the code it can be quoted back by, and the message that
     * says which parameter was missing. Nothing here is secret — it is what the caller already saw.</p>
     */
    private Map<String, Object> errorBody(int status, Exception e) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("success", Boolean.FALSE);
        payload.put("status", status);
        payload.put("message", e.getMessage());
        return payload;
    }

    private interface ExternalCall {

        Object run(ApiKey key, Long knowledgeBaseId) throws Exception;
    }
}
