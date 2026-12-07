# AUR 发布

`caml-launcher-bin` 使用 GitHub Releases 中的预编译 app-image 压缩包，不要求用户本机安装
Zulu 25 或执行 Gradle 构建。AUR 只托管 `PKGBUILD`、`.SRCINFO` 和安装脚本，不托管二进制包。
`PKGBUILD` 与安装脚本使用 0BSD；CAML 本体仍为 GPL-3.0-only。

> 当前状态（2026-12-07）：AUR 新账号注册关闭，官方没有手动开户流程和恢复时间表；
> 包文件已准备，但尚未创建 AUR 包或推送。恢复注册后再执行下面的发布步骤。

## 生成本地 AUR 文件

先构建与 Release 相同的压缩包：

```bash
./gradlew packageLinuxArchive \
  -PcamlJdkHome=/path/to/zulu-25 \
  -PcamlVersion=1.2.3
```

再渲染 AUR 文件：

```bash
packaging/aur/update-aur.sh 1.2.3 \
  build/packages/linux/caml-launcher-1.2.3-linux-x64.tar.gz
```

输出在 `build/aur/`。在 Arch 上会同时生成 `.SRCINFO`；其他系统需要进入输出目录运行：

```bash
makepkg --printsrcinfo > .SRCINFO
```

## 推送到 AUR

注册恢复后首次发布需要先在 AUR 网页创建 `caml-launcher-bin` 仓库，然后：

```bash
git clone ssh://aur@aur.archlinux.org/caml-launcher-bin.git
cd caml-launcher-bin
cp /path/to/CAML/build/aur/PKGBUILD .
cp /path/to/CAML/build/aur/.SRCINFO .
cp /path/to/CAML/build/aur/caml-launcher-bin.install .
git add PKGBUILD .SRCINFO caml-launcher-bin.install
git commit -m "upgpkg: caml-launcher-bin 1.2.3-1"
git push
```

只提交 `PKGBUILD`、`.SRCINFO` 和 `caml-launcher-bin.install`。压缩包由 AUR 用户从 GitHub
Releases 下载，并通过 `sha256sums` 校验。

## CI 校验

`Build` workflow 会在 Arch 容器中执行 `makepkg`，上传 `caml-aur-package` artifact，包含：

- `PKGBUILD`
- `.SRCINFO`
- `caml-launcher-bin.install`
- `caml-launcher-bin-<版本>-1-x86_64.pkg.tar.zst`

CI 不自动推送 AUR，避免把发布凭据放进构建任务。
