from pathlib import Path

R = Path(__file__).resolve().parents[1]
controller = (R / "backend/src/main/java/com/jh/knowledgeos/controller/KnowledgeQueryController.java").read_text()
mapper = (R / "backend/src/main/resources/mapper/TraceMapper.xml").read_text()
shell = (R / "frontend/src/WorkspaceShell.vue").read_text()
inspection = (R / "frontend/src/useWorkspaceInspection.ts").read_text()
api = (R / "frontend/src/api/knowledge/retrieval.ts").read_text()
for token in ["/traces/{kb}", "queryHistory(kb, limit)"]:
    assert (
        token in controller
        or token in (R / "backend/src/main/java/com/jh/knowledgeos/service/KnowledgeService.java").read_text()
    )
assert 'id="listQueryTraces"' in mapper
for token in ["getQueryHistory", "getTrace"]:
    assert token in api
for token in ["QueryTracePanel", "loadQueryHistory"]:
    assert token in shell
assert "openTrace" in inspection
assert (R / "frontend/src/components/QueryTracePanel.vue").exists()
assert (R / "frontend/src/components/TraceStage.vue").exists()
print("query history + trace workspace contract passed")
