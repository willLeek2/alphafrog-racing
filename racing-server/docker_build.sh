#!/usr/bin/env bash
set -euo pipefail

RACING_REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RACING_IMAGE_TAG="${1:-${IMAGE_TAG:-racing-server:latest}}"

# SKIP_PACKAGE=1 时调用方已经打好 jar，只构建镜像。
if [ "${SKIP_PACKAGE:-}" != "1" ]; then
  micro_src=""
  if [ -n "${ALPHAFROG_SRC:-}" ] && [ -f "${ALPHAFROG_SRC}/pom.xml" ] && [ -d "${ALPHAFROG_SRC}/lane-spi" ]; then
    micro_src="${ALPHAFROG_SRC}"
  elif [ -f /srv/alphafrog-beta/var/src/alphafrog-micro/pom.xml ] \
      && [ -d /srv/alphafrog-beta/var/src/alphafrog-micro/lane-spi ]; then
    micro_src=/srv/alphafrog-beta/var/src/alphafrog-micro
  elif [ -f "$RACING_REPO_ROOT/../alphafrog-micro/pom.xml" ] \
      && [ -d "$RACING_REPO_ROOT/../alphafrog-micro/lane-spi" ]; then
    micro_src="$RACING_REPO_ROOT/../alphafrog-micro"
  elif [ -f /var/lib/alphafrog-beta/src/alphafrog-micro/pom.xml ] \
      && [ -d /var/lib/alphafrog-beta/src/alphafrog-micro/lane-spi ]; then
    micro_src=/var/lib/alphafrog-beta/src/alphafrog-micro
  elif [ -f /root/alphafrog/alphafrog-micro/pom.xml ] \
      && [ -d /root/alphafrog/alphafrog-micro/lane-spi ]; then
    micro_src=/root/alphafrog/alphafrog-micro
  fi

  m2_repo="${HOME}/.m2/repository"
  lane_spi_jar="${m2_repo}/world/willfrog/lane-spi/1.0-SNAPSHOT/lane-spi-1.0-SNAPSHOT.jar"
  parent_pom="${m2_repo}/world/willfrog/alphafrog-micro/1.0.0-SNAPSHOT/alphafrog-micro-1.0.0-SNAPSHOT.pom"

  if [ -n "$micro_src" ] && [ -f "$micro_src/pom.xml" ] && [ -d "$micro_src/lane-spi" ]; then
    # 构建用户对 micro 源码只读，把父 POM 和 lane-spi 拷到临时目录再 install。
    micro_tmp="$(mktemp -d)"
    trap 'rm -rf "$micro_tmp"' EXIT
    cp "$micro_src/pom.xml" "$micro_tmp/pom.xml"
    cp -R "$micro_src/lane-spi" "$micro_tmp/lane-spi"
    (cd "$micro_tmp" && mvn -B -N install && mvn -B -f lane-spi/pom.xml install -DskipTests)
  elif [ -f "$lane_spi_jar" ] && [ -f "$parent_pom" ]; then
    echo "未找到 alphafrog-micro 源码，复用本机 Maven 仓库中的 lane-spi-1.0-SNAPSHOT.jar 与父 POM"
  elif [ -f "$lane_spi_jar" ]; then
    echo "本机 Maven 仓库有 lane-spi-1.0-SNAPSHOT.jar，但缺少父 POM world.willfrog:alphafrog-micro:1.0.0-SNAPSHOT，无法解析 lane-spi 的父工程" >&2
    exit 1
  else
    echo "找不到 alphafrog-micro 源码（需要根 pom.xml 与 lane-spi/），本机 Maven 仓库也没有可复用的 lane-spi-1.0-SNAPSHOT.jar 与父 POM" >&2
    exit 1
  fi

  (cd "$RACING_REPO_ROOT" && ./mvnw -B package -DskipTests)
fi

# 代理沿用调用环境，避免在仓库中固定某台机器的网络配置。
docker build --build-arg http_proxy --build-arg https_proxy \
  -t "$RACING_IMAGE_TAG" "$RACING_REPO_ROOT/racing-server"
