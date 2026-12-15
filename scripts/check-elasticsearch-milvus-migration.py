#!/usr/bin/env python3
"""Verify the V1.1 Elasticsearch + Milvus production retrieval selection."""

from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1]
active = [
    ROOT / "ai-service/app",
    ROOT / "backend/src/main/java",
    ROOT / "backend/src/main/resources/mapper",
    ROOT / "backend/src/main/resources/application.yml",
    ROOT / "docker-compose.yml",
    ROOT / "deploy/docker-compose.prod.yml",
    ROOT / ".env.example",
    ROOT / ".env.production.example",
]
bad = []
for item in active:
    paths = [item] if item.is_file() else list(item.rglob("*"))
    for path in paths:
        if not path.is_file():
            continue
        try:
            text = path.read_text(encoding="utf-8").lower()
        except UnicodeDecodeError:
            continue
        if "opensearch" in text or "qdrant" in text:
            bad.append(str(path.relative_to(ROOT)))
assert not bad, "legacy production engine references remain: " + ", ".join(sorted(set(bad)))
assert (ROOT / "ai-service/app/services/retrieval/elasticsearch_provider.py").exists()
assert (ROOT / "ai-service/app/services/retrieval/milvus_provider.py").exists()
cfg = (ROOT / "ai-service/app/core/config.py").read_text()
for key in ["ELASTICSEARCH_URL", "ELASTICSEARCH_INDEX", "MILVUS_URL", "MILVUS_COLLECTION", "MILVUS_TOKEN"]:
    assert key in cfg, "missing config " + key
for compose_file in ("docker-compose.yml", "deploy/docker-compose.prod.yml", "deploy/docker-compose.release.yml"):
    services = yaml.safe_load((ROOT / compose_file).read_text())["services"]
    elasticsearch = services["elasticsearch"]
    assert elasticsearch["image"] == "${AKB_ELASTICSEARCH_IMAGE:-elasticsearch:9.5.3}", compose_file
    assert "ELASTIC_PASSWORD" in elasticsearch["environment"], compose_file
    assert services["milvus"]["image"] == "milvusdb/milvus:v3.0.1", compose_file
    assert services["milvus"]["environment"]["MINIO_ADDRESS"] == "milvus-minio:9000", compose_file
    assert "bitnamilegacy/minio:2025.7.23-debian-12-r0" in services["milvus-minio"]["image"], compose_file
    if compose_file == "docker-compose.yml":
        assert "19530:19530" in services["milvus"]["ports"], compose_file
print("Elasticsearch + Milvus migration contract passed")
