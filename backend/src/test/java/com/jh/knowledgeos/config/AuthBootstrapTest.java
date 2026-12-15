package com.jh.knowledgeos.config;

import com.jh.knowledgeos.mapper.AuthMapper;
import com.jh.knowledgeos.mapper.KnowledgeMapper;
import com.jh.knowledgeos.service.AuthService;
import com.jh.knowledgeos.service.UserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@ExtendWith(OutputCaptureExtension.class)
class AuthBootstrapTest {

    @Test
    void configuredInitialPasswordStaysOutOfStartupLogs(CapturedOutput output) {
        KnowledgeProperties properties = new KnowledgeProperties();
        String password = "configured-bootstrap-fixture-42!";
        properties.auth().setBootstrapAdminPassword(password);
        UserService users = mock(UserService.class);
        AuthBootstrap bootstrap = new AuthBootstrap(mock(AuthMapper.class),
                mock(KnowledgeMapper.class), users, mock(AuthService.class), properties);

        bootstrap.run(new DefaultApplicationArguments());

        verify(users).create("admin", password, "系统管理员", "", "ADMIN", null);
        assertThat(output.getAll()).contains("初始密码由部署配置提供").doesNotContain(password);
    }
}
