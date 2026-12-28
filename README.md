# AMLL Android Native — 原生安卓逐字歌词播放器

[applemusic-like-lyrics](https://github.com/amll-dev/applemusic-like-lyrics/)（AMLL）Dom 歌词播放器的
**纯 Android 原生实现**（Java + Canvas，零第三方依赖，minSdk 21）。

逐词遮罩扫光、亮暗交叉淡入、强调/上浮动画、背景人声、翻译/音译、间奏三点、弹簧滚动、
弧形排列、长按多选、封面 mesh 渐变背景，全部用 Canvas 画出来，可直接当库嵌进别的 Android 项目。

## 效果预览

| 搜索页 | 播放页 + 设置面板 |
|---|---|
| ![搜索页](docs/screenshots/search.png) | ![设置面板](docs/screenshots/settings.png) |
| **逐词扫光（面板已收起）** | **间奏三点** |
| ![逐词扫光](docs/screenshots/player.png) | ![间奏三点](docs/screenshots/interlude.png) |
| **长按多选（复选框 + 完成）** | **粗体 + 弧形排列** |
| ![长按多选](docs/screenshots/multi_select.png) | ![粗体+弧形](docs/screenshots/arc_bold.png) |
| **弧形排列 + 背景着色** | **隐藏已播** |
| ![弧形+着色](docs/screenshots/tint.png) | ![隐藏已播](docs/screenshots/hide_passed.png) |

## 仓库结构

```
amll_lib/          可复用的库（包名 com.maodou.amll，13 个类，无第三方依赖）
  src/com/maodou/amll/    PlayerView / CoverBackgroundView / LyricParser / ...
  build_lib.sh     一条命令编译成 class
  README.md        ★ 库的使用文档（API、配置项、示例）
amll_demo_app/     完整 demo（网易云搜索 → 播放页，演示所有开关）
LICENSE            AGPL-3.0（与上游 amll-dev/applemusic-like-lyrics 一致）
```

## 快速开始

把 `amll_lib/src/com/maodou/amll` 拷进你的工程，然后：

```java
PlayerView player = new PlayerView(context);
container.addView(player);

List<LyricLine> lines = LyricParser.parseYrc(yrcText);   // 或 parseLrc(lrcText)
LyricParser.attachTranslations(lines, tlyricText);
player.setLyricLines(lines, 0);

// 播放中每帧
player.setCurrentTime(positionMs, false);
player.setPlaying(true);
```

完整 API、所有开关/调节项、CoverBackgroundView（封面网格背景）用法见
[`amll_lib/README.md`](amll_lib/README.md)。

## Demo

`amll_demo_app/` 是一个可编译运行的完整演示：搜索网易云歌曲 → 进入播放页
（模拟播放时钟驱动歌词），页面底部有全部开关：模糊/缩放/弹簧/翻译/音译/长按多选/
弧形+角度/粗体/字号/字体/文字颜色/辉光/已唱放大+倍率/背景亮度/饱和/暗角/着色/封面取色，可收起面板。

Demo 的网易云 API 客户端（`NetEaseApi.java` + `Json.java`，同样零依赖）在
`amll_demo_app/src/com/demo/amll/` 里，可以直接拷走用。

## 已实现效果（对应上游特性）

- 逐词遮罩扫光（逐词关键帧，对应 `animator-web.ts`）
- 亮/暗交叉淡入（0.2 静息 → 1/0.4 渐变，300ms / 450ms）
- 强调(emphasize)逐字发光/缩放/位移 + float 上浮动画（32 帧关键帧）
- 背景人声行（bgSlideY 弹簧、0.8 缩放、0.4 透明度）
- 翻译 / 音译副行（逐字扫光，与主行同步）
- 间奏三点动画
- 弹簧滚动（按行间隔动态调 stiffness/damping）
- 模糊、缩放、隐藏已播、点击 seek、长按多选（圆角背景 + 复选框 + 结束回调）
- 正在播放行的已唱内容轻微放大（开关 + 倍率可调，默认 +4%）
- 弧形排列 + 角度调节、字号/粗体/自定义字体、文字颜色/边缘辉光、封面取色
- 封面 mesh 渐变背景（流动 + 暗角 + 亮度/饱和/暗角/着色可调）

## 已知近似

- 文字 blur 用 `BlurMaskFilter` 近似 CSS `filter: blur()`。
- 亮/暗两层用 `p·gradient + (1-p)·0.2` 的 alpha 混合近似上游 plus-lighter 双层合成。
- 副行逐字扫光按整行时长线性推进（数据源只有行级时间）；主行逐词用真实逐词时间。
- 背景 mesh 用 CPU 预光栅化 UV 图每帧采样 32×32 纹理（≈37500 像素/帧）代替 WebGL。

## License

AGPL-3.0（与上游一致）。上游版权归 amll-dev/applemusic-like-lyrics 及其贡献者所有。
