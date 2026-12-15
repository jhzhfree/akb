from pathlib import Path

R = Path(__file__).resolve().parents[1]
controller = (R / "backend/src/main/java/com/jh/knowledgeos/controller/KnowledgeGraphController.java").read_text()
java_dir = R / "backend/src/main/java/com/jh/knowledgeos/mapper"
xml_dir = R / "backend/src/main/resources/mapper"
shell = (R / "frontend/src/WorkspaceShell.vue").read_text()
workbench = (R / "frontend/src/components/WorkbenchPage.vue").read_text()
detail = (R / "frontend/src/components/KnowledgeDetailWorkspace.vue").read_text()
api = (R / "frontend/src/api/knowledge/retrieval.ts").read_text()
for token in ["/objects/{kb}/{type}/{code}", "knowledgeDetail"]:
    assert token in controller
for name, statements in {
    "KnowledgeObjectMapper": ("getKnowledgeObject",),
    "GovernanceMapper": ("listReviewsForObject", "listAssessmentsForObject"),
    "EvidenceMapper": ("listEvidenceForObject",),
}.items():
    mapper = (java_dir / f"{name}.java").read_text()
    xml = (xml_dir / f"{name}.xml").read_text()
    for statement in statements:
        assert statement in mapper and f'id="{statement}"' in xml, statement
for token in ["detail.evidence", "detail.reviews", "detail.assessments", "detail.conflicts", "permissionTags"]:
    assert token in detail, token
assert "getKnowledgeObjectDetail" in api
assert "<KnowledgeDetailWorkspace" in shell and '@open-detail="shell.openDetail"' in workbench
print("knowledge detail workspace contract passed")
