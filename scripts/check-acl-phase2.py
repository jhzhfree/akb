from pathlib import Path
from xml.etree import ElementTree

R = Path(__file__).resolve().parents[1]
mapper_dir = R / "backend/src/main/resources/mapper"
controller_dir = R / "backend/src/main/java/com/jh/knowledgeos/controller"
resolver = (R / "backend/src/main/java/com/jh/knowledgeos/service/AclContextResolver.java").read_text()
migration = (R / "backend/src/main/resources/db/migration/V11__acl_identity_rbac_abac.sql").read_text()
for table in [
    "t_acl_subject",
    "t_acl_role",
    "t_acl_subject_role",
    "t_acl_role_tag",
    "t_acl_subject_tag",
    "t_acl_department_tag",
    "t_acl_access_audit",
]:
    assert table in migration
assert "X-Authenticated-User-Id" in resolver
assert "resolveAclPermissionTags" in resolver
for mapper_name, controller_name, statement_id, route in [
    ("CardClaimMapper", "KnowledgeGovernanceController", "listCards", "/cards/{kb}"),
    ("CardClaimMapper", "KnowledgeGovernanceController", "listClaims", "/claims/{kb}"),
    ("DocumentMapper", "KnowledgeReadController", "listSources", "/sources/{kb}"),
]:
    mapper = ElementTree.parse(mapper_dir / f"{mapper_name}.xml")
    statement = mapper.find(f"select[@id='{statement_id}']")
    assert statement is not None, statement_id
    tag_match = statement.find(".//foreach[@collection='permissionTags']")
    assert tag_match is not None and "JSON_CONTAINS(permission_tags" in "".join(tag_match.itertext()), statement_id
    no_tags = statement.find(".//otherwise")
    assert no_tags is not None and "JSON_LENGTH(permission_tags)=0" in "".join(no_tags.itertext()), statement_id
    controller = (controller_dir / f"{controller_name}.java").read_text()
    method = controller.split(f'@GetMapping("{route}")', 1)[1].split("@GetMapping", 1)[0]
    assert "aclContextResolver.resolve(permissionTags)" in method, route
print("ACL Phase 2 identity + list leakage contract passed")
