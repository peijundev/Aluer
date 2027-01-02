# Arch Linux 打包

`PKGBUILD` 使用 GitHub Release 中的 Linux AppImage 制作可安装包（解包到 `/opt/aluer`，不依赖 FUSE）：

```bash
cd packaging/arch
makepkg -si
```

发布新版本时同步更新 `pkgver` 与 `sha256sums`（对应 `Aluer-<pkgver>-linux-x64.AppImage`）。
