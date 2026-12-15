from pathlib import Path
from xml.etree import ElementTree

R = Path(__file__).resolve().parents[1]
mapper = ElementTree.parse(R / "backend/src/main/resources/mapper/GraphMapper.xml")
for object_type in ("Entity", "Relation"):
    statement_id = f"recompute{object_type}AclMergePolicy"
    statement = mapper.find(f"update[@id='{statement_id}']")
    assert statement is not None, statement_id
    sql = "".join(statement.itertext())
    for condition in ("COUNT(DISTINCT scope_hash)", "'EVIDENCE_SCOPED'", "JSON_ARRAY('__evidence_scoped__')"):
        assert condition in sql, f"{statement_id} omits {condition}"

checks = {
    "V18 migration": "t_entity_acl_scope"
    in (R / "backend/src/main/resources/db/migration/V18__cross_source_acl_scopes.sql").read_text(),
    "entity contribution persistence": "insertEntityAclScope"
    in (R / "backend/src/main/java/com/jh/knowledgeos/service/KnowledgeExtractionService.java").read_text(),
    "relation contribution persistence": "insertRelationAclScope"
    in (R / "backend/src/main/java/com/jh/knowledgeos/service/KnowledgeExtractionService.java").read_text(),
    "stable scope hash": "aclScopeHash"
    in (R / "backend/src/main/java/com/jh/knowledgeos/service/KnowledgeExtractionService.java").read_text(),
}
for k, v in checks.items():
    print(("PASS" if v else "FAIL"), k)
assert all(checks.values())
print("ACL Phase 11 contract:", len(checks), "checks PASS")
