from pathlib import Path

root = Path(__file__).resolve().parents[1] / "frontend"
required = ["src/main.ts", "src/types.ts", "src/api/knowledge.ts", "vite.config.ts", "tsconfig.json"]
for rel in required:
    assert (root / rel).exists(), "missing " + rel
assert not (root / "src/main.js").exists()
assert not (root / "src/api/knowledge.js").exists()
for vue in (root / "src").rglob("*.vue"):
    text = vue.read_text()
    if "<script" in text:
        assert '<script setup lang="ts">' in text, str(vue) + " must use TypeScript"
shell = (root / "src/WorkspaceShell.vue").read_text()
assert "KnowledgeBaseDialog" in shell and "IngestionLogPanel" not in shell
base = (root / "src/api/knowledge/base.ts").read_text()
ingestion = (root / "src/useWorkspaceIngestion.ts").read_text()
assert "getKnowledgeBases" in base and "getIngestionRuns" in ingestion
print("frontend TypeScript contract passed")
