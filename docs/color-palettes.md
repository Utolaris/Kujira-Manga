# 调色板

「外观 → 主题」支持跟随系统、日间和夜间。预设按 Material 角色适配，具体色值见 [PalettePresets.kt](../app/src/main/java/com/par9uet/jm/ui/theme/PalettePresets.kt)。**保留设置 ID**，以兼容旧设置与备份。

| 预设与参考 | ID | 配色 |
| --- | --- | --- |
| [Linear](https://linear.app/brand) | `default` | 蓝紫，浅色主色 `#5C68D0` |
| [Vercel](https://vercel.com/geist/colors) | `ocean` | Geist 蓝、灰、紫、红 |
| [Raycast](https://www.raycast.com/press) | `sunset` | 珊瑚红，浅色加深 |
| [Dracula](https://draculatheme.com/spec) | `forest` | 浅色 Alucard，深色 Classic |
| [Catppuccin](https://catppuccin.com/palette/) | `lavender` | 浅色 Latte，深色 Mocha |

四色预览与自定义编辑器使用当前主题，自动取色交给系统。`PaletteContrast` 按 WCAG 相对亮度为角色色、容器色分别选择对比度更高的黑字或白字。漫画标签使用容器前景色。

预设深浅主题的文字对比度至少 4.5:1，包括角色色用作页面文字的情形。自定义颜色只调整前景，不改用户选色。
