#!/usr/bin/env bash
# 运行本地验证：模块引用/循环依赖检查 + JVM 单元测试（全量模式下同步编译 androidTest）。
#
# 用法：
#   ./run-unit-tests.sh                    # 引用检查 + 全量单元测试 + androidTest 编译
#   ./run-unit-tests.sh --tests <模式>     # 引用检查 + 只跑指定类或用例
#   ./run-unit-tests.sh --rerun-tasks      # 强制重跑，不复用缓存
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT_DIR"

usage() {
  cat <<'USAGE'
用法：./run-unit-tests.sh [Gradle 参数...]

自动使用当前环境的 Temurin 21（经 scripts/jdk-guard.sh 校验），依次执行：
  1. python3 scripts/check-coupling.py --strict-cycles   # 跨层引用与模块环检查
  2. ./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin [Gradle 参数...]
     （传入 --tests 时仅执行 :app:testDebugUnitTest）

示例：
  ./run-unit-tests.sh
  ./run-unit-tests.sh --offline
  ./run-unit-tests.sh --tests "com.par9uet.jm.*"
  ./run-unit-tests.sh --rerun-tasks --console=plain
USAGE
}

if [ "${1:-}" = "-h" ] || [ "${1:-}" = "--help" ]; then
  usage
  exit 0
fi

source "$ROOT_DIR/scripts/jdk-guard.sh"
require_gradle_jdk

python3 "$ROOT_DIR/scripts/check-coupling.py" --strict-cycles

has_tests_filter=0
for arg in "$@"; do
  if [ "$arg" = "--tests" ] || [[ "$arg" == --tests=* ]]; then
    has_tests_filter=1
    break
  fi
done

if [ "$has_tests_filter" -eq 1 ]; then
  exec ./gradlew :app:testDebugUnitTest "$@"
else
  exec ./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin ${1+"$@"}
fi
