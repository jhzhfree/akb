#!/usr/bin/env python3
"""Static release qualification gate for Elasticsearch + Milvus."""

import ast
import re
from pathlib import Path
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[1]
mapper = ElementTree.parse(ROOT / "backend/src/main/resources/mapper/IndexMapper.xml")
contracts = ast.parse((ROOT / "ai-service/app/core/contracts.py").read_text())
assignment = next(
    node
    for node in contracts.body
    if isinstance(node, ast.Assign)
    and any(isinstance(target, ast.Name) and target.id == "RETRIEVABLE_STATUSES" for target in node.targets)
)
statuses = ast.literal_eval(assignment.value)
for statement_id in ("countIndexableObjects", "listAuthoritativeIndexSnapshot"):
    statement = mapper.find(f"select[@id='{statement_id}']")
    assert statement is not None, statement_id
    sql = "".join(statement.itertext())
    status_filters = re.findall(r"\bstatus\s+IN\s*\(([^)]+)\)", sql, re.IGNORECASE)
    assert len(status_filters) == 2, f"Missing card or claim status filter in {statement_id}"
    for status_filter in status_filters:
        assert set(re.findall(r"'([^']+)'", status_filter)) == statuses, statement_id

snapshot = mapper.find("select[@id='listAuthoritativeIndexSnapshot']")
assert "permissionTags" in "".join(snapshot.itertext())
release = mapper.find("update[@id='completeIndexSchemaRelease']")
assert release is not None
sql = "".join(release.itertext())
assert "elasticsearch_count=#{elasticsearchCount}" in sql
assert "milvus_count=#{milvusCount}" in sql
indexer = (ROOT / "ai-service/app/services/indexer.py").read_text()
assert "/v2/vectordb/collections/drop" in indexer
for legacy in ["MILVUS_URL=http://milvus:6333", "/collections/%s"]:
    assert legacy not in "\n".join(
        (ROOT / p).read_text()
        for p in [".env.example", ".env.production.example", "ai-service/app/services/indexer.py"]
    )
print("release qualification static gate passed")
