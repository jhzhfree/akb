from pathlib import Path

R = Path(__file__).resolve().parents[1]
controller = (R / "backend/src/main/java/com/jh/knowledgeos/controller/KnowledgeReadController.java").read_text()
mapper = (R / "backend/src/main/resources/mapper/EvidenceMapper.xml").read_text()
shell = (R / "frontend/src/WorkspaceShell.vue").read_text()
inspection = (R / "frontend/src/useWorkspaceInspection.ts").read_text()
detail = (R / "frontend/src/components/KnowledgeDetailWorkspace.vue").read_text()
query = (R / "frontend/src/components/QueryPanel.vue").read_text()
engine = (R / "ai-service/app/services/query_engine.py").read_text()
for token in ["/evidence/{kb}/{evidenceCode}", "/content-unit/{kb}/{contentUnitId}"]:
    assert token in controller
for token in ['id="getEvidenceDetail"', 'id="getContentUnitDetail"']:
    assert token in mapper
assert "<EvidenceViewer" in shell
for token in ["openEvidence", "openCitation", "getContentUnitDetail"]:
    assert token in inspection
assert "'open-evidence'" in detail and "查看原文" in detail
assert "'open-citation'" in query
assert "objectType" in engine and "contentUnitId" in engine
assert (R / "frontend/src/components/EvidenceViewer.vue").exists()
print("evidence viewer + cross navigation contract passed")
