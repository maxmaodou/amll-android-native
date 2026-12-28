# AMLL 原生安卓歌词播放器库（amll_lib）

把 [applemusic-like-lyrics](https://github.com/amll-dev/applemusic-like-lyrics/) 的 Dom 歌词播放器
（逐词遮罩、亮暗交叉淡入、强调/上浮动画、背景人声、翻译/音译、间奏三点、弹簧滚动、mesh 渐变背景）
用 **纯 Android 原生 Java + Canvas** 实现成一个可直接嵌入其它项目的库。

- 零第三方依赖（不依赖 Gson / OkHttp / Kotlin / AndroidX）
- 只依赖 `android.jar`，`minSdk 21`
- 包名：`com.maodou.amll`

---

## 1. 目录结构

```
amll_lib/
├── src/com/maodou/amll/                 # 库源码（13 个文件，全部无第三方依赖）
│   ├── PlayerView.java           # ★ 歌词播放器 View（核心，Canvas 绘制）
│   ├── CoverBackgroundView.java  # ★ 封面 mesh 渐变背景 View
│   ├── LyricLine.java            # 歌词行 / 词数据模型
│   ├── LyricParser.java          # YRC / LRC 解析 + 翻译/音译挂载
│   ├── LyricOptimizer.java       # 歌词优化（对应上游 optimize-lyric.ts）
│   ├── LineLayout.java           # 单行排版（切词 / chunk / 换行 / 逐字拆分）
│   ├── TimelineController.java   # 时间轴状态机（高亮 / 滚动目标 / 间奏）
│   ├── LayoutCalculator.java     # 焦点对齐与行位置计算
│   ├── InterludeDots.java        # 间奏三点动画
│   ├── ScrollInteractionEngine.java # 触摸拖拽 / 惯性 / 边界
│   ├── Spring.java               # 弹簧（上游 utils/spring.ts）
│   ├── SpringPolicy.java         # 滚动弹簧参数策略
│   └── Easing.java               # 贝塞尔缓动
├── build_lib.sh                  # 用本机 android-toolchain 编译成 class 目录
├── build/classes/                # 编译产物（可直接当 libs 用）
├── build/amll.jar                # 打包好的 jar
└── README.md
```

## 2. 引入方式

### 方式 A：拷源码（推荐）

把 `amll_lib/src/com/maodou/amll` 整个目录拷到你项目的 `src/` 下（或 `app/src/main/java/`）。
不需要任何额外依赖。包名不喜欢可以全局替换 `com.maodou.amll`。

### 方式 B：用编译好的 class / jar

把 `build/classes` 目录或 `build/amll.jar` 加到工程 classpath（例如放到 `libs/amll.jar`）。

重新编译（可选）：

```sh
./amll_lib/build_lib.sh          # 输出 amll_lib/build/classes
```

---

## 3. 最快上手：PlayerView

```java
// 在 Activity / Fragment 里
PlayerView player = new PlayerView(context);
container.addView(player);                 // 自己画背景/歌词/动画

// 1) 准备歌词数据
List<LyricLine> lines = LyricParser.parseYrc(yrcText);   // 逐字；没有就 parseLrc(lrcText)
LyricParser.attachTranslations(lines, tlyricText);       // 可选：翻译
LyricParser.attachRomanizations(lines, romalrcText);     // 可选：音译

// 2) 设置歌词（initialTime 毫秒，一般传当前播放时间）
player.setLyricLines(lines, 0);

// 3) 播放中喂时间（可每 16ms 调一次）
player.setCurrentTime(positionMs, false);   // false=播放推进；true=seek（直接跳，不滚动）
player.setPlaying(true);                    // 暂停 / 恢复
```

> 所有时间单位都是 **毫秒（double）**。

### 回调

```java
player.setOnLineClickedListener(new PlayerView.OnLineClickedListener() {
    @Override public void onLineClicked(int lineIndex) { seekTo(lineStartTime(lineIndex)); }
});

player.setOnSelectionChangedListener(new PlayerView.OnSelectionChangedListener() {
    @Override public void onSelectionChanged(boolean selectionMode, int selectedCount) { }
});

// 多选结束后回调，拿到选中的歌词行（按文档顺序）
player.setOnSelectionFinishedListener(new PlayerView.OnSelectionFinishedListener() {
    @Override public void onSelectionFinished(List<LyricLine> selectedLines) {
        for (LyricLine l : selectedLines) {
            String text = PlayerView.lineText(l);   // 该行纯文本
        }
    }
});
```

长按歌词行进入**多选模式**（每行前出现复选框 + 圆角背景）；点击切换勾选。
结束多选（三种方式都会回调 `OnSelectionFinishedListener` 并返回所选歌词）：

- `player.finishSelection()` —— 你自己在 UI 上放「完成」按钮时调用；
- 取消勾选最后一行 —— 自动结束，返回空列表；
- 返回键由宿主处理时调用 `player.finishSelection()`。

其他 API：`player.getSelectedLineIndices()`（选中行索引）、`player.getSelectedLines()`（选中的
`LyricLine` 列表）、`PlayerView.lineText(line)`（行纯文本）、`player.exitSelectionMode()`（取消，不回调
`OnSelectionFinishedListener`）、`player.isSelectionMode()`。

---

## 4. PlayerView 配置项

### 4.1 字段（可读写；改完建议调对应 setter）

| 字段 | 默认 | 说明 |
|---|---|---|
| `enableBlur` | true | 非焦点行模糊 |
| `enableScale` | true | 非焦点行缩放（0.97 / 背景 0.75） |
| `hidePassedLines` | false | 隐藏已播放行 |
| `enableSpring` | true | 弹簧滚动/缩放 |
| `wordFadeWidth` | 0.5 | 逐词遮罩渐变宽度（Android 建议 1.0） |
| `alwaysPostpositionBackground` | false | 背景人声行永远后置 |
| `showTranslation` | true | 显示翻译副行 |
| `showRomanization` | true | 显示音译副行 |
| `enableArcLayout` | false | 弧形（扇形）排列 |
| `arcAngleDeg` | 6.0 | 弧形每行最大旋转角 0~75° |
| `fontScale` | 1.0 | 字号倍率 0.5~2.5 |
| `boldText` | false | 粗体 |
| `enableTextGlow` | false | 文字边缘辉光 |
| `textGlowStrength` | 0.6 | 辉光强度 0.05~1 |
| `textColor` | 0xffffffff | 文字颜色（RGB） |
| `enableLongPressSelection` | true | 长按进入多选 |
| `enableSungScale` | true | 正在播放的行里已唱（已扫光）内容轻微放大 |
| `sungScaleAmount` | 0.04 | 已唱内容放大倍率 0~0.3（0.04 = +4%） |

### 4.2 Setter / Getter 一览

```java
player.setEnableBlur(boolean);      player.setEnableScale(boolean);
player.setHidePassedLines(boolean); player.setEnableSpring(boolean);
player.setAlwaysPostpositionBackground(boolean);
player.setWordFadeWidth(0.5);

player.setShowTranslation(boolean);   player.isShowingTranslation();
player.setShowRomanization(boolean);  player.isShowingRomanization();

player.setEnableArcLayout(boolean);   player.isArcLayoutEnabled();
player.setArcAngleDeg(75);            player.getArcAngleDeg();

player.setFontScale(1.2);             player.getFontScale();
player.setBoldText(true);             player.isBoldText();
player.setFontFamily("serif");        player.getFontFamily(); // ""=默认/"serif"/"monospace"/...

player.setEnableTextGlow(true);       player.isTextGlowEnabled();
player.setTextGlowStrength(0.8);      player.getTextGlowStrength();

player.setTextColor(0xffffcc00);      player.getTextColor();

player.setEnableLongPressSelection(true); player.isLongPressSelectionEnabled();

player.setEnableSungScale(true);      player.isSungScaleEnabled();
player.setSungScaleAmount(0.06);      player.getSungScaleAmount();

player.getLineCount();  player.isNonDynamic();  player.hasDuetLine();
player.getCurrentTime(); player.isInInterlude(); player.isPlaying();
player.getSelectedLineIndices(); player.isSelectionMode(); player.exitSelectionMode();
```

---

## 5. 歌词数据

### 5.1 解析字符串

```java
List<LyricLine> yrc = LyricParser.parseYrc(yrcString); // [start,dur](start,dur,0)word...
List<LyricLine> lrc = LyricParser.parseLrc(lrcString); // [mm:ss.xx]line
LyricParser.attachTranslations(lines, tlyricString);   // 按最近时间匹配
LyricParser.attachRomanizations(lines, romalrcString); // 按最近时间匹配
```

### 5.2 手工构造

```java
LyricLine line = new LyricLine();
line.startTime = 1000; line.endTime = 4000;
line.words.add(new LyricLine.Word("Hello", 1000, 1500));
line.words.add(new LyricLine.Word(" world", 1500, 3000));
line.translatedLyric = "你好世界";   // 可选
line.romanLyric = "he llo";         // 可选
line.isBG = false;                  // 可选：背景人声行
line.isDuet = false;                // 可选：对唱（右对齐）
lines.add(line);
```

### 5.3 网易云歌词 API（在 demo 里，不在库里）

`amll_demo_app/src/com/demo/amll/NetEaseApi.java` + `Json.java`（同样零依赖）：
- `NetEaseApi.search(keyword, limit)`
- `NetEaseApi.lyric(id)` → `yrc / lrc / tlyric / ytlrc / romalrc`
- `NetEaseApi.songUrl(id)`

要一起用就把这两个文件拷走。

---

## 6. CoverBackgroundView（封面 mesh 渐变背景）

上游 `MeshGradientRenderer` 的原生移植：封面 32×32 预处理 → 5×5 控制点双三次 Hermite 网格
→ 逐帧旋转 UV → 暗角。

```java
CoverBackgroundView bg = new CoverBackgroundView(context);
container.addView(bg);                       // 记得放在 PlayerView 下面

new Thread(() -> {
    Bitmap bmp = CoverBackgroundView.downloadCover(coverUrl);  // 已含 32x32 预处理
    runOnUiThread(() -> bg.setCover(bmp));
}).start();

// 或已有 Bitmap：bg.setCover(CoverBackgroundView.processCover(src));

bg.resume(); bg.pause();      // 跟随播放状态
bg.setFlowSpeed(1f);          // 流动速度
```

### 自定义

```java
bg.setBrightness(1.2f);        // 0.1~2.5
bg.setSaturation(1.5f);        // 0~3
bg.setVignette(1.0f);          // 0~1.5
bg.setTint(0xff64b5f6, 0.4f);  // 着色 (color, amount 0~1)

int[] palette = bg.palette(4); // 封面取 4 个主色（带对比度兜底），可给文字色用
```

叠放：`FrameLayout` 里 `CoverBackgroundView` 在下，`PlayerView` 要 `setBackgroundColor(Color.TRANSPARENT)`。

---

## 7. 已实现效果（对应上游特性）

- 逐词遮罩扫光（逐词关键帧，对应 `animator-web.ts`）
- 亮/暗交叉淡入（0.2 静息 → 1/0.4 渐变，300ms / 450ms）
- 强调(emphasize)逐字发光/缩放/位移 + float 上浮（32 帧关键帧）
- 背景人声行（bgSlideY 弹簧、0.8 缩放、0.4 透明度）
- 翻译 / 音译副行（逐字扫光，与主行同步）
- 间奏三点动画（InterludeDots）
- 弹簧滚动（SpringPolicy 按行间隔动态调参）
- 模糊、缩放、隐藏已播、点击 seek、长按多选（圆角背景 + 复选框）
- 正在播放行的已唱内容轻微放大（`enableSungScale` / `sungScaleAmount`，默认 +4%）
- 弧形排列 + 角度调节、字号/粗体/字体、文字颜色/辉光、封面取色
- Cover mesh 渐变背景（流动 + 暗角 + 亮度/饱和/暗角/着色可调）

## 8. 注意事项 / 已知近似

- 帧循环由 `PlayerView` 自己用 `postOnAnimation` 驱动（16ms），
  你只需在播放时每帧调 `setCurrentTime(pos, false)`。
- 文字 blur 用 `BlurMaskFilter` 近似 CSS `filter: blur()`。
- 亮/暗两层用 `p·gradient + (1-p)·0.2` 的 alpha 混合近似上游 plus-lighter 双层合成。
- 副行逐字扫光按整行时长线性推进（数据源只有行级时间）；主行逐词用真实逐词时间。
- 背景 mesh 用 CPU 预光栅化 UV 图每帧采样 32×32 纹理（≈37500 像素/帧）代替 WebGL，
  比 GPU 慢但零依赖。

## 9. Demo

`amll_demo_app/` 是完整 demo（网易云搜索 → 播放页），演示了本库所有开关与调节项，
可当真实用法参考。
