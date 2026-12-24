# 绅夜食堂

首页右上角「更多 → 食堂」进入文章列表。文章与漫画独立建模，列表和详情不把上传者当作作者，保留正文署名。

## 加载与分页

`EmbeddedDinnerApi` 复用 SDK 客户端。`DinnerRepository` 从 `blogs?page=N&blog_type=dinner` 读取每页 12 篇及总数 `count`，从 `blog?id=N` 读取 `info.content`。翻页依据服务端原始条数，过滤不改变页码或总数。

- 交错网格沿用首页列数：1–6 固定，0 自适应（手机最小 118dp、平板 160dp）。封面按真实比例显示，标题最多三行，两者都可点击。
- `DinnerViewModel` 按 URL 记住宽高比，`ListPositionMemory` 的 `dinner` 键保存各列索引与偏移。跨 Glass 宿主重建只恢复位置，不保留位图或 View。
- 触底、未铺满或过滤后整页为空时继续加载。新页布局完成后再判断；加载中防重入，失败保留列表并重试原页。快速切换文章时丢弃旧响应。

## 推广过滤

1. [ArticlePromotionFilter](../app/src/main/java/com/par9uet/jm/dinner/atom/ArticlePromotionFilter.kt) 检查 `content` 与 `game_url`。明确推广文案或已确认链接任一命中即拦截。作者、署名缺失、普通外链或单独的「VIP」「充值」均不作为证据。
2. 匹配实际主机边界；短链只匹配确认过的路径。忽略脚本、样式及图片属性，不追踪外部重定向。
3. 只有疑似导流且证据不足时才补查详情，限时 3 秒。失败或超时保留卡片、不缓存，取消继续抛出。成功结果缓存 10 分钟、最多 128 条，正文或 `game_url` 变化即失效。
4. 打开详情时重新请求并复检，确认推广后从列表移除。

## 正文与图片

Jsoup 将 HTML 转成原生文本、标题、列表、引用、图片、代码和横向滚动表格，保留顺序与样式，不执行脚本。排版参考 [PilcrowMD](https://github.com/pilcrowmd/pilcrow)。

跨文本片段识别 JM 编码、数字传送门、`album/`、`photo/` 和 `blog/`。站内目标映射为 `jm://comic/编号` 或 `jm://article/编号`，图片链接也保留目标；其余 HTTP(S) 链接交给浏览器。

图片复用封面加载器。标准 JM 封面共用 `jm-cover-{id}`，其他图片按原始 URL 缓存，保留路径与查询参数。JM 图片使用所选漫画图源，外站图片不换域。原图支持缩放与重试，窗口变化后按 Fit 尺寸重新约束位移。
