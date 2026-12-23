package com.jh.knowledgeos;

import com.jh.knowledgeos.controller.AgentSourceController;
import com.jh.knowledgeos.domain.User;
import com.jh.knowledgeos.mapper.AclPersistenceMapper;
import com.jh.knowledgeos.service.AuthContext;
import com.jh.knowledgeos.service.KnowledgeBaseAccessService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class AgentSourceTest {
    @AfterEach void clear() { AuthContext.clear(); }

    @Test void requiresSessionAndCurrentWorkspaceAccess() {
        KnowledgeBaseAccessService access = mock(KnowledgeBaseAccessService.class);
        AclPersistenceMapper acl = mock(AclPersistenceMapper.class);
        AgentSourceController controller = new AgentSourceController(access, acl, "");
        AgentSourceController.Search request = new AgentSourceController.Search();
        request.keyword = " maintenance ";
        request.knowledgeBaseId = 1L;
        assertThrows(SecurityException.class, () -> controller.sources(request));
        User user = new User();
        user.setUserCode("employee");
        user.setRole("KNOWLEDGE_VIEWER");
        user.setStatus("ACTIVE");
        AuthContext.set(user);
        controller.sources(request);
        String key = java.util.UUID.randomUUID().toString();
        AgentSourceController secured = new AgentSourceController(access, acl, key);
        request.expectedSubject = "someone-else";
        assertThrows(SecurityException.class, () -> secured.passages(request, key));
        request.expectedSubject = "employee";
        assertThrows(SecurityException.class, () -> secured.passages(request, null));
        assertThrows(SecurityException.class, () -> controller.passages(request, key));
        secured.passages(request, key);
        verify(acl).agentPassages(1L, "employee", "maintenance");
        doThrow(SecurityException.class).when(access).assertRead(1L);
        assertThrows(SecurityException.class, () -> controller.sources(request));
        request.knowledgeBaseId = null;
        assertThrows(IllegalArgumentException.class, () -> controller.sources(request));
        verify(acl, times(1)).agentSources(1L, "employee", "maintenance");
        verifyNoMoreInteractions(acl);
    }
}
