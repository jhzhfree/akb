package com.jh.knowledgeos.controller;

import com.jh.knowledgeos.config.KnowledgeProperties;
import com.jh.knowledgeos.domain.ApiKey;
import com.jh.knowledgeos.dto.ExternalQueryRequest;
import com.jh.knowledgeos.dto.ExternalRetrievalRequest;
import com.jh.knowledgeos.exception.UnauthorizedException;
import com.jh.knowledgeos.service.ExternalAccessService;
import com.jh.knowledgeos.service.ExternalAuditService;
import com.jh.knowledgeos.service.ExternalKnowledgeFacade;
import com.jh.knowledgeos.service.PlatformEventPublisher;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class ExternalApiControllerTest {
    @Test
    void bindsOmittedSearchBaseBeforeRetrieving() throws Exception {
        ExternalAccessService access = mock(ExternalAccessService.class);
        ExternalKnowledgeFacade facade = mock(ExternalKnowledgeFacade.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        ApiKey key = new ApiKey();
        when(access.authenticateEmbed(request)).thenReturn(key);
        when(access.resolveKnowledgeBase(key, null)).thenReturn(17L);
        ExternalQueryRequest body = new ExternalQueryRequest();
        body.setQuestion("What is the procurement limit?");
        controller(access, facade).search(request, body);

        verify(access).assertScope(key, ApiKey.SCOPE_READ);
        verify(facade).search(17L, body.getQuestion(), body.getTopK(), null, body.getMinScore());
    }

    @Test
    void retrievalRequiresTheSameVisibleStableIdInHeaderAndBody() throws Exception {
        ExternalAccessService access = mock(ExternalAccessService.class);
        ExternalKnowledgeFacade facade = mock(ExternalKnowledgeFacade.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        ApiKey key = new ApiKey();
        key.setKnowledgeBaseId(17L);
        ExternalRetrievalRequest body = new ExternalRetrievalRequest();
        body.setKnowledgeBaseId("KB_PROCUREMENT");
        body.setQuestion("What is the procurement limit?");
        body.setTopK(5);
        when(access.authenticateEmbed(request)).thenReturn(key);
        when(facade.visibleBaseId(17L, "KB_PROCUREMENT")).thenReturn(17L);
        when(access.resolveKnowledgeBase(key, 17L)).thenReturn(17L);
        when(facade.search(key, 17L, body.getQuestion(), 5, null, PlatformEventPublisher.SOURCE_REST))
            .thenReturn(Collections.singletonMap("candidates", Collections.emptyList()));
        ExternalApiController controller = controller(access, facade);

        assertThrows(IllegalArgumentException.class, () -> controller.retrievals(request, "KB_OTHER", body));
        verifyNoInteractions(facade);
        controller.retrievals(request, "KB_PROCUREMENT", body);

        verify(facade).visibleBaseId(17L, "KB_PROCUREMENT");
        verify(access).resolveKnowledgeBase(key, 17L);
        verify(facade).search(key, 17L, body.getQuestion(), 5, null, PlatformEventPublisher.SOURCE_REST);
    }

    @Test
    void refusesTraceOutsideTheCredentialScope() throws Exception {
        ExternalAccessService access = mock(ExternalAccessService.class);
        ExternalKnowledgeFacade facade = mock(ExternalKnowledgeFacade.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        ApiKey key = new ApiKey();
        when(access.authenticateEmbed(request)).thenReturn(key);
        when(facade.trace("trace")).thenReturn(Collections.singletonMap("knowledgeBaseId", 42L));
        when(access.resolveKnowledgeBase(key, 42L)).thenThrow(new SecurityException("forbidden"));

        assertThrows(SecurityException.class, () -> controller(access, facade).trace(request, "trace"));
    }

    @Test
    void refusesIdentityAssertionOnLegacyKeyOnlyEndpoint() {
        KnowledgeProperties props = mock(KnowledgeProperties.class);
        ExternalAccessService access = new ExternalAccessService(null, null, null, null, null, props);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-API-Key", "key");
        request.addHeader("X-Octop-Identity", "delegation");
        assertThrows(UnauthorizedException.class, () -> access.authenticate(request));
        assertThrows(UnauthorizedException.class, () -> access.authenticateEmbed(request));
    }

    private ExternalApiController controller(ExternalAccessService access, ExternalKnowledgeFacade facade) {
        KnowledgeProperties properties = mock(KnowledgeProperties.class);
        KnowledgeProperties.External external = mock(KnowledgeProperties.External.class);
        when(properties.external()).thenReturn(external);
        when(external.isEnabled()).thenReturn(true);
        return new ExternalApiController(access, facade, mock(ExternalAuditService.class), properties);
    }
}
