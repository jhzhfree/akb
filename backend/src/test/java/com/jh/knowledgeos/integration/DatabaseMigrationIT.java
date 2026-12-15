package com.jh.knowledgeos.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.jh.knowledgeos.service.KnowledgeService;
import java.util.Map;
import com.jh.knowledgeos.domain.QueryTraceRecord;
import com.jh.knowledgeos.mapper.TraceMapper;
import com.jh.knowledgeos.domain.ApiKey;
import com.jh.knowledgeos.service.ApiKeyService;
import com.jh.knowledgeos.service.ExternalKnowledgeFacade;
import com.jh.knowledgeos.service.PlatformEventPublisher;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
public class DatabaseMigrationIT {

    private static MySQLContainer<?> mysql;

    private static final KeyPair employeeKey = employeeKey();
    private static final KeyPair qwenpawKey = employeeKey();
    private static final String QWENPAW_USER = "76a5df4a1dad4ae598fffd2f94ef3812";

    private static KeyPair employeeKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) throws java.io.IOException, SQLException {
        configureDatabase(registry);
        Path publicKey = Files.createTempFile("akb-employee-test", ".pem");
        Path links = Files.createTempFile("akb-employee-test", ".json");
        publicKey.toFile().deleteOnExit();
        links.toFile().deleteOnExit();
        String pem = "-----BEGIN PUBLIC KEY-----\n" + Base64.getEncoder().encodeToString(
            employeeKey.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----";
        Files.write(publicKey, pem.getBytes(StandardCharsets.US_ASCII));
        Files.write(links, "{\"42\":90101}".getBytes(StandardCharsets.US_ASCII));
        registry.add("AKB_OCTOP_EMPLOYEE_ISSUER", () -> "https://octop.example");
        registry.add("AKB_OCTOP_EMPLOYEE_AUDIENCE", () -> "akb-employee");
        registry.add("AKB_OCTOP_EMPLOYEE_INSTANCE", () -> "test-octop");
        registry.add("AKB_OCTOP_EMPLOYEE_KEY_CODE", () -> "AK_EMPLOYEE_SMOKE");
        registry.add("AKB_OCTOP_EMPLOYEE_PUBLIC_KEY_FILE", publicKey::toString);
        registry.add("AKB_OCTOP_EMPLOYEE_LINKS_FILE", links::toString);
        Path qwenpawKeyFile = Files.createTempFile("akb-qwenpaw-test", ".pem");
        Path qwenpawLinks = Files.createTempFile("akb-qwenpaw-test", ".json");
        Path qwenpawTrust = Files.createTempFile("akb-qwenpaw-trust", ".json");
        qwenpawKeyFile.toFile().deleteOnExit();
        qwenpawLinks.toFile().deleteOnExit();
        qwenpawTrust.toFile().deleteOnExit();
        String qwenpawPem = "-----BEGIN PUBLIC KEY-----\n" + Base64.getEncoder().encodeToString(
                qwenpawKey.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----";
        Files.write(qwenpawKeyFile, qwenpawPem.getBytes(StandardCharsets.US_ASCII));
        Files.write(qwenpawLinks, ("{\"" + QWENPAW_USER + "\":90101}").getBytes(StandardCharsets.US_ASCII));
        com.fasterxml.jackson.databind.ObjectMapper trustMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        trustMapper.writeValue(qwenpawTrust.toFile(), trustMapper.createObjectNode()
                .put("issuer", "https://qwenpaw.example/identity").put("audience", "akb-employee")
                .put("instance", "test-qwenpaw").put("keyCode", "AK_QWENPAW_SMOKE")
                .put("publicKeyFile", qwenpawKeyFile.toString()).put("linksFile", qwenpawLinks.toString()));
        registry.add("AKB_QWENPAW_EMPLOYEE_TRUST_FILE", qwenpawTrust::toString);
        registry.add("spring.redis.host", () -> "127.0.0.1");
        registry.add("management.health.redis.enabled", () -> "false");
        registry.add("knowledge.ai-connect-timeout-ms", () -> "100");
        registry.add("knowledge.ai-read-timeout-ms", () -> "1000");
    }

    private static void configureDatabase(DynamicPropertyRegistry registry) throws SQLException {
        String url = System.getenv("AKB_IT_MYSQL_URL");
        if (url == null) {
            mysql = new MySQLContainer<>("mysql:8.0.36")
                .withDatabaseName("knowledge_os").withUsername("knowledge").withPassword("knowledge123");
            mysql.start();
            registry.add("spring.datasource.url", mysql::getJdbcUrl);
            registry.add("spring.datasource.username", mysql::getUsername);
            registry.add("spring.datasource.password", mysql::getPassword);
            return;
        }

        String user = System.getenv("AKB_IT_MYSQL_USER");
        String password = System.getenv("AKB_IT_MYSQL_PASSWORD");
        if (!url.startsWith("jdbc:mysql://") || user == null || user.trim().isEmpty() || password == null) {
            throw new IllegalArgumentException("Set an AKB integration MySQL JDBC URL, user and password.");
        }
        try (Connection connection = DriverManager.getConnection(url, user, password);
            Statement statement = connection.createStatement();
            ResultSet rows = statement.executeQuery(
                "SELECT DATABASE(), "
                + "(SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE())")) {
            if (!rows.next() || rows.getString(1) == null || rows.getInt(2) != 0) {
                throw new IllegalArgumentException("Use an empty MySQL database created for this AKB test run.");
            }
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> user);
        registry.add("spring.datasource.password", () -> password);
    }

    @AfterAll
    static void stopContainer() {
        if (mysql != null) {
            mysql.stop();
        }
    }

    @Autowired
    private DataSource dataSource;

    @Autowired
    private TraceMapper traceMapper;

    @Test
    void flywayCreatesRequiredTablesAndTraceColumns() throws Exception {
        try (Connection connection = dataSource.getConnection();
            Statement st = connection.createStatement()) {
            assertTrue(tableExists(st, "t_knowledge_card"));
            assertTrue(tableExists(st, "t_claim"));
            assertTrue(tableExists(st, "t_query_trace"));
            assertTrue(tableExists(st, "t_index_outbox"));
            assertTrue(tableExists(st, "t_index_aggregate_version"));
            assertTrue(tableExists(st, "t_index_delivery_attempt"));
            assertTrue(tableExists(st, "t_index_outbox_archive"));
            assertTrue(tableExists(st, "t_index_delivery_attempt_archive"));
            assertTrue(tableExists(st, "t_index_schema_release"));
            assertTrue(tableExists(st, "t_index_schema_snapshot_audit"));
            assertTrue(columnExists(st, "t_index_schema_release", "snapshot_checksum"));
            assertTrue(columnExists(st, "t_index_schema_release", "source_high_watermark"));
            assertTrue(columnExists(st, "t_query_trace", "trace_id"));
            assertTrue(columnExists(st, "t_query_trace", "rerank_json"));
            assertTrue(columnExists(st, "t_query_trace", "latency_ms"));
            assertTrue(indexExists(st, "t_claim", "idx_claim_lookup"));
            assertTrue(indexExists(st, "t_knowledge_card", "idx_card_updated"));
            assertTrue(indexExists(st, "t_evidence", "idx_evidence_source_status"));
            assertTrue(indexExists(st, "t_index_outbox", "idx_index_outbox_due"));
            assertTrue(indexExists(st, "t_index_outbox", "idx_index_outbox_aggregate"));
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM flyway_schema_history WHERE success=1")) {
                assertTrue(rs.next());
                assertTrue(rs.getInt(1) >= 6);
            }
        }
    }

    @Test
    void mapperCanPersistAndReadStructuredQueryTrace() {
        QueryTraceRecord trace = new QueryTraceRecord();
        trace.setQueryId("Q_IT_001");
        trace.setKnowledgeBaseId(1L);
        trace.setTraceId("TRACE_IT_001");
        trace.setOriginalQuery("integration test");
        trace.setRewrittenQueriesJson("[\"integration test\"]");
        trace.setRouterDecisionJson("{\"questionType\":\"FACT\"}");
        trace.setRetrievalJson("{}");
        trace.setFusionJson("{\"algorithm\":\"weighted_rrf\"}");
        trace.setRerankJson("{\"name\":\"test\"}");
        trace.setSelectedContextJson("[]");
        trace.setCitationsJson("[]");
        trace.setModelName("none");
        trace.setLatencyMs(12L);
        trace.setTokenUsageJson("{}");
        trace.setErrorCode(null);
        trace.setTraceJson("{\"totalLatencyMs\":12}");
        trace.setAnswer("ok");
        assertEquals(1, traceMapper.insertTrace(trace));
        Map<String, Object> stored = traceMapper.getTrace("Q_IT_001");
        assertNotNull(stored);
        assertEquals("TRACE_IT_001", String.valueOf(stored.get("traceId")));
        assertEquals("none", String.valueOf(stored.get("modelName")));
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApiKeyService keys;

    @SpyBean
    private ExternalKnowledgeFacade knowledge;

    @Test
    void fixedLibraryConnectionAndSearchUseThePersistedKeyAndStableId() throws Exception {
        String code = "KB_OFFICE_PHASE1";
        jdbc.update("INSERT INTO t_knowledge_base(base_code,name,status,visibility) VALUES(?,?,?,?)",
            code, "Office procurement", "ACTIVE", "PRIVATE");
        Long base = jdbc.queryForObject("SELECT id FROM t_knowledge_base WHERE base_code=?", Long.class, code);
        Map<String, Object> credential = keys.create("Octop release smoke", base,
            Collections.singletonList(ApiKey.SCOPE_READ), 60, null, null);
        String secret = (String) credential.get("secret");
        doReturn(Collections.singletonMap("candidates",
            Collections.singletonList(Collections.singletonMap("content", "Office procurement policy"))))
            .when(knowledge).search(any(ApiKey.class), eq(base), eq("purchase"), eq(5),
                isNull(), eq(PlatformEventPublisher.SOURCE_REST));

        mvc.perform(get("/api/v1/external/connection").header("X-API-Key", secret))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.connected").value(true));
        mvc.perform(get("/api/v1/external/bases").header("X-API-Key", secret))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].knowledgeBaseId").value(code))
            .andExpect(jsonPath("$.data.length()").value(1));
        String path = "/api/v1/external/kb/retrievals";
        String query = "{\"knowledgeBaseId\":\"" + code + "\",\"question\":\"purchase\",\"topK\":5}";
        mvc.perform(post(path).header("X-API-Key", secret).header("X-Knowledge-Base-Id", code)
                .contentType("application/json").content(query))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.chunks[0].content").value("Office procurement policy"));
        mvc.perform(post(path).header("X-API-Key", secret).contentType("application/json")
                .content(query.replace(code, "KB_UNRELATED")))
            .andExpect(status().isForbidden());
        mvc.perform(post(path).header("X-API-Key", secret).contentType("application/json")
                .header("X-Octop-Identity", "unsupported").content(query))
            .andExpect(status().isUnauthorized());
    }

    @SpyBean
    private KnowledgeService retrieval;

    private static String assertion(String subject) throws Exception {
        return assertion(subject, false);
    }

    private static String assertion(String subject, boolean qwenpaw) throws Exception {
        long now = System.currentTimeMillis();
        SignedJWT signed = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), new JWTClaimsSet.Builder()
                .issuer(qwenpaw ? "https://qwenpaw.example/identity" : "https://octop.example")
                .audience("akb-employee").subject(subject).claim("agent_id", "procurement")
                .claim(qwenpaw ? "qwenpaw_instance_id" : "octop_instance_id", qwenpaw ? "test-qwenpaw" : "test-octop")
                .issueTime(new Date(now)).expirationTime(new Date(now + 60_000))
                .jwtID(UUID.randomUUID().toString().replace("-", "")).build());
        signed.sign(new RSASSASigner((RSAPrivateKey) (qwenpaw ? qwenpawKey : employeeKey).getPrivate()));
        return signed.serialize();
    }

    @Test
    void employeeCatalogAndRetrievalEnforceScopeAndReplayProtection() throws Exception {
        jdbc.update("INSERT INTO t_user(id,user_code,username,password_hash,role) VALUES(90101,'USR_EMPLOYEE','octop-employee','fixture','VIEWER')");
        jdbc.update("INSERT INTO t_knowledge_base(base_code,name,status,visibility,created_by) VALUES(?,?,?,?,?)",
            "KB_MINE", "Employee procurement", "ACTIVE", "PRIVATE", 90101);
        jdbc.update("INSERT INTO t_knowledge_base(base_code,name,status,visibility) VALUES('KB_HIDDEN','Hidden','ACTIVE','PRIVATE')");
        Map<String, Object> credential = keys.create("Employee smoke", null,
                Collections.singletonList(ApiKey.SCOPE_EMPLOYEE_READ), 60, null, null);
        jdbc.update("UPDATE t_api_key SET key_code='AK_EMPLOYEE_SMOKE' WHERE id=?", credential.get("id"));
        String secret = (String) credential.get("secret");
        String catalog = "/api/v1/external/employee/bases";
        String first = assertion("42");
        mvc.perform(get(catalog).header("X-API-Key", secret).header("X-Octop-Identity", first))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.knowledgeBaseId=='KB_MINE')]").isNotEmpty())
                .andExpect(jsonPath("$.data[?(@.knowledgeBaseId=='KB_HIDDEN')]").isEmpty());
        mvc.perform(get(catalog).header("X-API-Key", secret).header("X-Octop-Identity", first))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(catalog).header("X-API-Key", secret).header("X-Octop-Identity", assertion("999")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/external/bases").header("X-API-Key", secret))
                .andExpect(status().isForbidden());

        Map<String, Object> candidate = new LinkedHashMap<>();
        candidate.put("content", "Allowed policy");
        candidate.put("title", "Purchasing handbook");
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("source_name", "Procurement office");
        source.put("page_no", 7);
        source.put("evidence_code", "EV_PURCHASING_07");
        source.put("source_uri", "internal-storage://restricted");
        source.put("permission_tags", Collections.singletonList("internal"));
        candidate.put("metadata", source);
        String longText = String.join("", Collections.nCopies(1200, "文"));
        doReturn(Collections.singletonMap("candidates", Arrays.asList(candidate,
                Collections.singletonMap("content", longText + "字"))))
                .when(retrieval).retrieve(anyMap());
        String search = "/api/v1/external/employee/retrievals";
        String body = "{\"knowledgeBaseId\":\"KB_MINE\",\"question\":\"采购\",\"topK\":3}";
        mvc.perform(post(search).header("X-API-Key", secret).header("X-Octop-Identity", assertion("42"))
                .contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.chunks[0].content").value("Allowed policy"));
        Map<String, Object> qwenpawCredential = keys.create("QwenPaw employee smoke", null,
                Collections.singletonList(ApiKey.SCOPE_EMPLOYEE_READ), 60, null, null);
        jdbc.update("UPDATE t_api_key SET key_code='AK_QWENPAW_SMOKE' WHERE id=?", qwenpawCredential.get("id"));
        String qwenpawSecret = (String) qwenpawCredential.get("secret");
        String qwenpawAssertion = assertion(QWENPAW_USER, true);
        mvc.perform(get(catalog).header("X-API-Key", secret).header("X-QwenPaw-Identity", qwenpawAssertion))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(catalog).header("X-API-Key", qwenpawSecret).header("X-Octop-Identity", first)
                .header("X-QwenPaw-Identity", qwenpawAssertion)).andExpect(status().isUnauthorized());
        mvc.perform(get(catalog).header("X-API-Key", qwenpawSecret).header("X-QwenPaw-Identity", qwenpawAssertion))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.knowledgeBaseId=='KB_MINE')]").isNotEmpty())
                .andExpect(jsonPath("$.data[?(@.knowledgeBaseId=='KB_HIDDEN')]").isEmpty());
        mvc.perform(get(catalog).header("X-API-Key", qwenpawSecret).header("X-QwenPaw-Identity", qwenpawAssertion))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(search).header("X-API-Key", qwenpawSecret)
                .header("X-QwenPaw-Identity", assertion(QWENPAW_USER, true)).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.chunks[0].content").value("Allowed policy"));
        mvc.perform(post(search).param("view", "excerpt").header("X-API-Key", qwenpawSecret)
                .header("X-QwenPaw-Identity", assertion(QWENPAW_USER, true)).contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.chunks[0].title").value("Purchasing handbook"))
                .andExpect(jsonPath("$.data.chunks[0].source_name").value("Procurement office"))
                .andExpect(jsonPath("$.data.chunks[0].page_no").value(7))
                .andExpect(jsonPath("$.data.chunks[0].evidence_code").value("EV_PURCHASING_07"))
                .andExpect(jsonPath("$.data.chunks[0].metadata").doesNotExist())
                .andExpect(jsonPath("$.data.chunks[1].content").value(longText))
                .andExpect(jsonPath("$.data.chunks[1].truncated").value(true));
        mvc.perform(post(search).param("view", "excerpt").header("X-API-Key", qwenpawSecret)
                .header("X-QwenPaw-Identity", assertion(QWENPAW_USER, true)).contentType("application/json")
                .content(body.replace("\"topK\":3", "\"topK\":1")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.chunks.length()").value(1));
        mvc.perform(post(search).param("view", "excerpt").header("X-API-Key", qwenpawSecret)
                .header("X-QwenPaw-Identity", assertion(QWENPAW_USER, true)).contentType("application/json")
                .content(body.replace("KB_MINE", "KB_HIDDEN"))).andExpect(status().isForbidden());
        mvc.perform(post(search).header("X-API-Key", secret).header("X-Octop-Identity", assertion("42"))
                .contentType("application/json").content(body.replace("KB_MINE", "KB_HIDDEN")))
                .andExpect(status().isForbidden());
        mvc.perform(post(search).header("X-API-Key", secret).header("X-Octop-Identity", assertion("42"))
                .contentType("application/json").content(body.replace("KB_MINE", "KB_mine")))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE t_api_key SET knowledge_base_id=1 WHERE id=?", credential.get("id"));
        mvc.perform(post(search).header("X-API-Key", secret).header("X-Octop-Identity", assertion("42"))
                .contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE t_api_key SET knowledge_base_id=NULL WHERE id=?", credential.get("id"));
        jdbc.update("UPDATE t_knowledge_base SET status='ARCHIVED' WHERE base_code='KB_MINE'");
        mvc.perform(post(search).header("X-API-Key", secret).header("X-Octop-Identity", assertion("42"))
                .contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE t_user SET status='DISABLED' WHERE id=90101");
        mvc.perform(get(catalog).header("X-API-Key", secret).header("X-Octop-Identity", assertion("42")))
                .andExpect(status().isUnauthorized());
    }

    private boolean tableExists(Statement st, String table) throws Exception {
        try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='" + table + "'")) {
            rs.next();
            return rs.getInt(1) == 1;
        }
    }

    private boolean indexExists(Statement st, String table, String index) throws Exception {
        String sql = "SELECT COUNT(*) FROM information_schema.statistics " + "WHERE table_schema=DATABASE() AND table_name='" + table +
            "' AND index_name='" + index + "'";
        try (ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1) > 0;
        }
    }

    private boolean columnExists(Statement st, String table, String column) throws Exception {
        String sql = "SELECT COUNT(*) FROM information_schema.columns " + "WHERE table_schema=DATABASE() AND table_name='" + table +
            "' AND column_name='" + column + "'";
        try (ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1) == 1;
        }
    }
}
