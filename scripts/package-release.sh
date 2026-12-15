#!/usr/bin/env bash
# 构建发布镜像并打包为离线安装产品包
#
# 用法：
#   ./scripts/package-release.sh [VERSION]
#   VERSION=1.1.1 IMAGE_PREFIX=registry.example.com/knowledge-os ./scripts/package-release.sh
#   INCLUDE_MIDDLEWARE=0 ./scripts/package-release.sh   # 只打应用镜像，中间件在线拉取
#
# 产物：dist/ai-knowledge-<VERSION>.tar.gz
set -euo pipefail

ROOT="$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd)"
cd "$ROOT"

VERSION="${1:-${VERSION:-1.1.1}}"
IMAGE_PREFIX="${IMAGE_PREFIX:-knowledge-os}"
INCLUDE_MIDDLEWARE="${INCLUDE_MIDDLEWARE:-1}"
OUT="${OUT:-$ROOT/dist}"
PKG_NAME="ai-knowledge-${VERSION}"
PKG="$OUT/$PKG_NAME"

export VERSION IMAGE_PREFIX

log() { printf '[package] %s\n' "$*"; }
die() { printf '[package][ERROR] %s\n' "$*" >&2; exit 1; }

command -v docker >/dev/null 2>&1 || die "未检测到 docker"
docker compose version >/dev/null 2>&1 || die "未检测到 docker compose 插件"

# ---------------------------------------------------------------- 1. 构建应用镜像
log "构建应用镜像 ${IMAGE_PREFIX}/*:${VERSION}"
AKB_DEV_ENV_FILE=.env.example docker compose --env-file .env.example -f docker-compose.yml build ai-service backend frontend

APP_IMAGES=(
  "${IMAGE_PREFIX}/ai-service:${VERSION}"
  "${IMAGE_PREFIX}/backend:${VERSION}"
  "${IMAGE_PREFIX}/frontend:${VERSION}"
)

# ---------------------------------------------------------------- 2. 组装目录
log "组装产品目录 $PKG"
rm -rf "$PKG"
mkdir -p "$PKG/images" "$PKG/monitoring"

cp deploy/docker-compose.release.yml "$PKG/docker-compose.yml"
cp deploy/docker-compose.octop-employee.yml "$PKG/docker-compose.octop-employee.yml"
cp deploy/docker-compose.qwenpaw-employee.yml "$PKG/docker-compose.qwenpaw-employee.yml"
cp .env.production.example          "$PKG/.env.example"
cp -r monitoring/.                  "$PKG/monitoring/"
cp deploy/package/README.md         "$PKG/README.md"

for f in deploy/package/*.sh; do
  cp "$f" "$PKG/$(basename "$f")"
  chmod +x "$PKG/$(basename "$f")"
done

printf 'VERSION=%s\nIMAGE_PREFIX=%s\n' "$VERSION" "$IMAGE_PREFIX" > "$PKG/release.env"
for image_setting in AKB_ELASTICSEARCH_IMAGE AKB_MINIO_IMAGE; do
  if [[ -n "${!image_setting:-}" ]]; then
    printf '%s=%q\n' "$image_setting" "${!image_setting}" >> "$PKG/release.env"
  fi
done

release_images() (
  cd "$PKG"
  cp .env.example .env
  trap 'rm -f -- .env' EXIT
  docker compose config --images | sort -u
)

image_list=$(release_images)
mapfile -t DEPLOYMENT_IMAGES <<< "$image_list"
MIDDLEWARE_IMAGES=()
for image in "${DEPLOYMENT_IMAGES[@]}"; do
  case "$image" in
    "${IMAGE_PREFIX}/ai-service:${VERSION}" | "${IMAGE_PREFIX}/backend:${VERSION}" | "${IMAGE_PREFIX}/frontend:${VERSION}") ;;
    *) MIDDLEWARE_IMAGES+=("$image") ;;
  esac
done

# ---------------------------------------------------------------- 3. 导出离线镜像
save_group() {
  local archive="$1"; shift
  for img in "$@"; do
    docker image inspect "$img" >/dev/null 2>&1 || die "缺少镜像 $img"
  done
  log "导出 $(basename "$archive")（$# 个镜像）"
  docker save "$@" | gzip -c > "$archive"
}

save_group "$PKG/images/app-images.tar.gz" "${APP_IMAGES[@]}"
if [ "$INCLUDE_MIDDLEWARE" = "1" ]; then
  for index in "${!MIDDLEWARE_IMAGES[@]}"; do
    image="${MIDDLEWARE_IMAGES[$index]}"
    if ! docker image inspect "$image" >/dev/null 2>&1; then
      docker pull "$image"
    fi
    printf -v archive 'middleware-%02d.tar.gz' "$((index + 1))"
    save_group "$PKG/images/$archive" "$image"
  done
fi

# ---------------------------------------------------------------- 4. 校验与归档
( cd "$PKG" && find . -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS )

mkdir -p "$OUT"
TARBALL="$OUT/${PKG_NAME}.tar.gz"
rm -f "$TARBALL"
log "归档 $TARBALL"
tar -czf "$TARBALL" -C "$OUT" "$PKG_NAME"

log "完成：$(du -h "$TARBALL" | cut -f1)  $TARBALL"
log "目标机执行：tar -xzf ${PKG_NAME}.tar.gz && cd ${PKG_NAME} && ./install.sh && ./start.sh"
