package com.jh.knowledgeos.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jh.knowledgeos.config.KnowledgeProperties;
import com.jh.knowledgeos.domain.ApiKey;
import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ExternalAccessServiceTest {

    private final ApiKeyService keys = mock(ApiKeyService.class);
    private final KnowledgeBaseAccessService kbAccess = mock(KnowledgeBaseAccessService.class);
    private final ExternalAccessService service = new ExternalAccessService(keys, mock(ExternalRateLimiter.class), kbAccess,
        mock(EmbedTokenService.class), mock(EmbedTokenLifecycleService.class), new KnowledgeProperties());

    @Test
    void ambiguousEmployeeHeadersCannotFallBackToServiceAccess() {
        for (String value : Arrays.asList(" ", "one,two", "one")) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("X-API-Key", "service");
            request.addHeader("X-Octop-Identity", value);
            if ("one".equals(value)) request.addHeader("X-Octop-Identity", "two");
            assertThrows(com.jh.knowledgeos.exception.UnauthorizedException.class,
                () -> service.authenticate(request));
            assertThrows(com.jh.knowledgeos.exception.UnauthorizedException.class,
                () -> service.authenticateMcpDiscovery(request));
        }
        verify(keys, never()).authenticate("service");
    }

    @Test
    void retrievalAndMemoryWritesRequireSeparateGrants() {
        ApiKey credential = key(19L, null);
        credential.setScopes("QUERY,WRITE,MEMORY_READ");
        service.assertScope(credential, ApiKey.SCOPE_QUERY);
        assertThrows(SecurityException.class, () -> service.assertScope(credential, ApiKey.SCOPE_MEMORY_WRITE));
        credential.setScopes("QUERY,MEMORY_WRITE");
        credential.setMemoryWriteEnabled(true);
        service.assertScope(credential, ApiKey.SCOPE_MEMORY_WRITE);
        credential.setMemoryWriteEnabled(false);
        assertThrows(SecurityException.class, () -> service.assertScope(credential, ApiKey.SCOPE_MEMORY_WRITE));
        credential.setMemoryWriteEnabled(true);
        credential.setIdentityMode("APPLICATION_WORKLOAD");
        assertThrows(SecurityException.class, () -> service.assertScope(credential, ApiKey.SCOPE_MEMORY_WRITE));
    }

    @Test
    void principalGrantAllowsMultipleBasesAndRejectsAnUnlistedBase() {
        ApiKey key = key(19L, 10L);
        when(keys.grantedKnowledgeBases(key)).thenReturn(Arrays.asList(10L, 11L));

        assertEquals(11L, service.resolveKnowledgeBase(key, 11L));
        assertThrows(SecurityException.class, () -> service.resolveKnowledgeBase(key, 12L));
        verify(kbAccess, never()).assertExternalAccess(12L, false);
    }

    @Test
    void contextRecordsRealResourceDecisionsWithoutRequiringIdentityReads() {
        ApiKey key = key(19L, 10L);
        when(keys.grantedKnowledgeBases(key)).thenReturn(Arrays.asList(10L, 11L));
        try (CallerContext.Scope ignored = CallerContext.open(key)) {
            assertEquals(11L, service.resolveKnowledgeBase(key, 11L));
            assertThrows(SecurityException.class, () -> service.resolveKnowledgeBase(key, 12L));
            java.util.List<?> decisions = (java.util.List<?>) CallerContext.audit().get("authorizationDecisions");
            assertEquals(2, decisions.size());
            assertEquals("allow", ((java.util.Map<?, ?>) decisions.get(0)).get("decision"));
            assertEquals("deny", ((java.util.Map<?, ?>) decisions.get(1)).get("decision"));
            assertEquals(0, CallerContext.audit().get("identityReads"));
        }
    }

    @Test
    void revokingLegacyBoundGrantDoesNotFallBackToTheOldBoundColumn() {
        ApiKey key = key(19L, 10L);
        when(keys.grantedKnowledgeBases(key)).thenReturn(Collections.<Long>emptyList());

        assertThrows(SecurityException.class, () -> service.resolveKnowledgeBase(key, 10L));
        verify(kbAccess, never()).assertExternalAccess(10L, false);
    }

    @Test
    void unboundPrincipalWithExplicitGrantsCannotFallBackToOtherPublicBases() {
        ApiKey key = key(19L, null);
        when(keys.grantedKnowledgeBases(key)).thenReturn(Collections.singletonList(10L));

        assertThrows(SecurityException.class, () -> service.resolveKnowledgeBase(key, 11L));
        verify(kbAccess, never()).assertExternalAccess(11L, false);
    }

    @Test
    void delegatedEmployeeAccessIsTheIntersectionOfAgentAndEmployeeGrants() {
        ApiKey key = key(19L, null);
        key.setDelegatedPrincipalId(27L);
        when(keys.grantedKnowledgeBases(key)).thenReturn(Arrays.asList(10L, 11L));
        when(keys.grantedKnowledgeBases(27L)).thenReturn(Collections.singletonList(11L));

        assertEquals(Collections.singletonList(11L), service.grantedKnowledgeBases(key));
        assertEquals(11L, service.resolveKnowledgeBase(key, 11L));
        assertThrows(SecurityException.class, () -> service.resolveKnowledgeBase(key, 10L));
        assertThrows(SecurityException.class, () -> service.resolveKnowledgeBase(key, 12L));
        verify(kbAccess, never()).assertExternalAccess(12L, false);
    }

    @Test
    void delegatedAuthenticationRequiresSeparateAgentKeyAndOidcBearer() {
        DelegatedIdentityService identity = mock(DelegatedIdentityService.class);
        when(identity.isEnabled()).thenReturn(true);
        when(identity.authenticateBearer("Bearer signed-jwt")).thenReturn(27L);
        ApiKey key = key(19L, null);
        key.setPrincipalType("APPLICATION");
        when(keys.authenticate("agent-secret")).thenReturn(key);
        ExternalAccessService delegated = new ExternalAccessService(keys, mock(ExternalRateLimiter.class), kbAccess,
            mock(EmbedTokenService.class), mock(EmbedTokenLifecycleService.class), new KnowledgeProperties(), identity);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(ExternalAccessService.HEADER, "agent-secret");
        request.addHeader("Authorization", "Bearer signed-jwt");
        assertEquals(27L, delegated.authenticate(request).getDelegatedPrincipalId());

        MockHttpServletRequest missingAgentKey = new MockHttpServletRequest();
        missingAgentKey.addHeader("Authorization", "Bearer signed-jwt");
        assertThrows(com.jh.knowledgeos.exception.UnauthorizedException.class, () -> delegated.authenticate(missingAgentKey));
    }

    @Test
    void discoveryDoesNotGrantToolAccessAndPresentProofIsAlwaysVerified() {
        WorkloadIdentityService identity = mock(WorkloadIdentityService.class);
        service.setWorkloadIdentityService(identity);
        ApiKey key = key(19L, null);
        key.setPrincipalType("APPLICATION");
        key.setIdentityMode("APPLICATION_WORKLOAD");
        when(keys.authenticate("agent-secret")).thenReturn(key);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(ExternalAccessService.HEADER, "agent-secret");
        assertEquals(key, service.authenticateMcpDiscovery(request));
        verify(identity).authenticateDiscovery(request, key);
        assertThrows(SecurityException.class, () -> service.assertScope(key, ApiKey.SCOPE_QUERY));
        request.addHeader(com.jh.knowledgeos.config.WorkloadRequestFilter.HEADER, "invalid");
        org.mockito.Mockito.doThrow(new com.jh.knowledgeos.exception.UnauthorizedException("bad proof"))
            .when(identity).authenticate(request, key);
        assertThrows(com.jh.knowledgeos.exception.UnauthorizedException.class,
            () -> service.authenticateMcpDiscovery(request));
    }

    @Test
    void ordinaryServiceCredentialNeedsNoAgentIdentity() {
        ApiKey key = key(19L, null);
        key.setScopes(ApiKey.SCOPE_QUERY);
        when(keys.authenticate("service-secret")).thenReturn(key);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer service-secret");
        assertEquals(key, service.authenticate(request));
        service.assertScope(key, ApiKey.SCOPE_QUERY);
    }

    @Test void invalidProofStillConsumesBudgetBeforeExpensiveVerification() {
        ExternalRateLimiter limiter = mock(ExternalRateLimiter.class);
        WorkloadIdentityService identity = mock(WorkloadIdentityService.class);
        ExternalAccessService access = new ExternalAccessService(keys, limiter, kbAccess, mock(EmbedTokenService.class), mock(EmbedTokenLifecycleService.class), new KnowledgeProperties());
        access.setWorkloadIdentityService(identity);
        ApiKey key = key(19L, null); key.setIdentityMode("APPLICATION_WORKLOAD"); key.setWorkloadPolicyId(7L);
        when(keys.authenticate("synthetic")).thenReturn(key);
        MockHttpServletRequest request = new MockHttpServletRequest(); request.addHeader(ExternalAccessService.HEADER, "synthetic");
        org.mockito.Mockito.doThrow(new com.jh.knowledgeos.exception.WorkloadProofException()).when(identity).authenticate(request,key);
        assertThrows(com.jh.knowledgeos.exception.UnauthorizedException.class, () -> access.authenticate(request));
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(limiter, identity);
        order.verify(limiter).check(key); order.verify(identity).authenticate(request,key);
        verify(limiter,never()).checkAgent(key);
    }

    private ApiKey key(Long principalId, Long knowledgeBaseId) {
        ApiKey key = new ApiKey();
        key.setPrincipalId(principalId);
        key.setKnowledgeBaseId(knowledgeBaseId);
        return key;
    }
}
