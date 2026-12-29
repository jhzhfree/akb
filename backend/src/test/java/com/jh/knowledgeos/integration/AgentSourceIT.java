package com.jh.knowledgeos.integration;

import com.jh.knowledgeos.mapper.AclPersistenceMapper;
import java.sql.Statement;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Use a fresh, disposable MySQL 8 schema with the lab account. */
@EnabledIfEnvironmentVariable(named = "AKB_LAB_URL", matches = ".+")
class AgentSourceIT {
    @Test void checksCurrentIdentityAndTagsEvenWithinOneSession() throws Exception {
        DriverManagerDataSource db = new DriverManagerDataSource(System.getenv("AKB_LAB_URL"), "lab",
            System.getenv("AKB_LAB_PASSWORD"));
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V11__acl_identity_rbac_abac.sql")).execute(db);
        SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
        factory.setDataSource(db);
        factory.setMapperLocations(new ClassPathResource("mapper/AclPersistenceMapper.xml"));
        try (SqlSession session = factory.getObject().openSession();
             Statement sql = session.getConnection().createStatement()) {
            session.getConnection().setAutoCommit(false);
            sql.execute("CREATE TEMPORARY TABLE t_source(id BIGINT, knowledge_base_id BIGINT, source_code VARCHAR(32),"
                + "name VARCHAR(64), status VARCHAR(16), permission_tags JSON)");
            sql.execute("INSERT INTO t_source VALUES (1,1,'public','desk manual','ACTIVE',NULL),"
                + "(2,1,'private','desk review','ACTIVE',JSON_ARRAY('ops')), (3,2,'foreign','desk','ACTIVE',NULL),"
                + "(4,1,'old','desk','DISABLED',NULL)");
            sql.execute("INSERT INTO t_acl_subject(id,subject_code) VALUES(27,'lab-agent')");
            sql.execute("CREATE TEMPORARY TABLE t_knowledge_base(id BIGINT, status VARCHAR(20))");
            sql.execute("INSERT INTO t_knowledge_base VALUES(1,'ACTIVE')");
            AclPersistenceMapper acl = session.getMapper(AclPersistenceMapper.class);
            assertEquals(0, acl.agentSources(1L, "unknown", "desk").size());
            assertEquals(1, acl.agentSources(1L, "lab-agent", "desk").size());
            sql.execute("INSERT INTO t_acl_subject_tag VALUES(27,'ops')");
            assertEquals(2, acl.agentSources(1L, "lab-agent", "desk").size());
            sql.execute("DELETE FROM t_acl_subject_tag WHERE subject_id=27");
            assertEquals("public", acl.agentSources(1L, "lab-agent", "desk").get(0).get("code"));
            sql.execute("CREATE TEMPORARY TABLE t_source_version(id BIGINT, source_id BIGINT, status VARCHAR(20))");
            sql.execute("CREATE TEMPORARY TABLE t_document(id BIGINT, source_version_id BIGINT, status VARCHAR(20))");
            sql.execute("CREATE TEMPORARY TABLE t_content_unit(id BIGINT, document_id BIGINT, unit_code VARCHAR(32),"
                + "revision INT, content TEXT, status VARCHAR(20), acl_tags JSON)");
            sql.execute("INSERT INTO t_source_version VALUES(1,2,'ACTIVE')");
            sql.execute("INSERT INTO t_document VALUES(1,1,'READY')");
            sql.execute("INSERT INTO t_content_unit VALUES(1,1,'unit',3,'desk','ACTIVE',JSON_ARRAY('staff')),"
                + "(2,1,'inactive',1,'desk','INACTIVE',NULL)");
            sql.execute("INSERT INTO t_acl_subject_tag VALUES(27,'staff')");
            assertEquals(0, acl.agentPassages(1L, "lab-agent", "desk").size());
            sql.execute("INSERT INTO t_acl_subject_tag VALUES(27,'ops')");
            assertEquals(1, acl.agentPassages(1L, "lab-agent", "desk").size());
            assertEquals("unit", acl.agentPassages(1L, "lab-agent", "desk").get(0).get("unit"));
            sql.execute("UPDATE t_knowledge_base SET status='DISABLED'");
            assertEquals(0, acl.agentSources(1L, "lab-agent", "desk").size());
            assertEquals(0, acl.agentPassages(1L, "lab-agent", "desk").size());
            sql.execute("UPDATE t_knowledge_base SET status='ACTIVE'");
            sql.execute("DELETE FROM t_acl_subject_tag WHERE subject_id=27 AND permission_tag='staff'");
            assertEquals(0, acl.agentPassages(1L, "lab-agent", "desk").size());
            sql.execute("UPDATE t_acl_subject SET status='DISABLED' WHERE id=27");
            assertEquals(0, acl.agentSources(1L, "lab-agent", "desk").size());
            session.getConnection().rollback();
        }
    }
}
