# 玻璃材质

调色板中切换模式时分别保留强度。拖动只更新预览值，松手写入，保存成功后由 `AppearancePreferences` 发布。

| 模式 | 设置字段 | 范围与默认值 |
| --- | --- | --- |
| 高斯模糊 | `glassBlurLevel` | 0–100，默认 50；透明 → 平衡 → 实心 |
| 柔光玻璃 | `softGlassLevel` | 16–168，默认 84；通透 → 柔和，标出默认位置 |

备份保留两项强度和 `glassEffect`。未知或缺失模式回退高斯；柔光值缺失或为 null 取 84，越界时截到允许范围。

## 渲染边界

- `GlassCaptureHost` 向 source、overlay 和嵌套宿主传递 `LocalGlassAppearance`。底图只录制一次，滚动复用 RenderNode 和效果，材质或几何变化时重建。前景文字和按钮保持清晰。
- `GlassModal`、`GlassSurface` 放在宿主的 `overlayContent`；页面负责弹窗，组件只发事件。平板面板宽度为窗口的 75%。收藏筛选使用实色 `ModalBottomSheet`；无底图的引导弹窗使用纯色。
- `GlassMaterialStyle.withAppearance` 统一解析材质。柔光半径为强度 × 0.4 **物理像素**，不再乘密度。API 30 使用半透明底色，31–32 支持颜色处理、模糊和高光，33+ 增加颗粒和边缘折射。
- 手机详情背景按 3:4 顶部对齐，覆盖封面、元数据和标签，止于评论前。标签展开只改变裁剪和渐变范围；独立渐变层末尾 5% 与页面底色一致。骨架与正文共用范围。

材质、参数和滑块参考 [Hyper-PiliPlus](https://github.com/AritxOnly/Hyper-PiliPlus)（GPL-3.0）。
