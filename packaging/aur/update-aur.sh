#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "用法: $0 <版本> <caml-launcher-<版本>-linux-x64.tar.gz> [输出目录]" >&2
  exit 2
}

if [ "$#" -lt 2 ] || [ "$#" -gt 3 ]; then
  usage
fi

version=$1
archive=$2
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
output_dir=${3:-"$script_dir/../../build/aur"}

case "$version" in
  ''|*[!0-9.]*)
    echo "版本号必须是数字和点，例如 1.2.3；当前：$version" >&2
    exit 2
    ;;
esac

if [ ! -f "$archive" ]; then
  echo "找不到 Linux app-image 压缩包：$archive" >&2
  exit 2
fi

sha256=$(sha256sum "$archive" | awk '{print $1}')
mkdir -p "$output_dir"

sed -e "s/@PKGVER@/$version/g" \
    -e "s/@SHA256@/$sha256/g" \
    "$script_dir/PKGBUILD.in" > "$output_dir/PKGBUILD"
cp "$script_dir/caml-launcher-bin.install" "$output_dir/"
cp "$archive" "$output_dir/caml-launcher-$version-linux-x64.tar.gz"

if command -v makepkg >/dev/null 2>&1 && [ "$(id -u)" -ne 0 ]; then
  (cd "$output_dir" && makepkg --printsrcinfo > .SRCINFO)
  echo "已生成 AUR 文件：$output_dir"
else
  echo "已生成 PKGBUILD 和安装脚本：$output_dir"
  echo "未生成 .SRCINFO：请在 Arch 上进入该目录运行 makepkg --printsrcinfo > .SRCINFO" >&2
fi

echo "AUR 仓库只提交 PKGBUILD、.SRCINFO 和 caml-launcher-bin.install，不要提交 tar.gz。"
