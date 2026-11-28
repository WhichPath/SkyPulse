# SkyPulse Weather - 项目记忆

## 构建环境
- **JAVA_HOME**: `C:\Program Files\Android\Android Studio\jbr`
- **Gradle Wrapper**: `gradlew.bat` (Gradle 8.13)
- **compileSdk / targetSdk**: 35
- **minSdk**: 34
- **Java Version**: 17

## 签名信息 (Release)
- **Keystore 文件**: `app/release-keystore.jks`（**不入库**，`.gitignore` 已忽略 `*.jks`）
- **Key Alias**: `weather-app`（默认值，可用 `RELEASE_KEY_ALIAS` 覆盖）
- **口令来源**: 仅从 `local.properties` / 环境变量读取（`RELEASE_STORE_FILE` / `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_PASSWORD`），**严禁写入仓库或文档**
- **构建行为**: 口令缺失时 `assembleRelease` 直接失败，绝不产出未签名 APK
- **更新注意**: 换 key 必须同步本地 `local.properties` 并重新构建，否则覆盖安装会因签名不一致失败

## QWeather (和风天气)
- **天气数据源**: 使用 QWeather API 提供天气/预警/空气质量/分钟降水数据
- **认证方式**: JWT (Ed25519 签名)，比 API Key 更安全
- **免费额度**: 每月 50,000 次请求（天气和基础服务）
- **API 配置位置（v4.1.1 起完全运行时解析，彻底零内置密钥）**: 
  1. **运行时专享**：用户在设置页「和风天气 API」分区填写，存于 `QWeatherCredentialStore`（应用私有 SharedPreferences，不随构建产物分发）；
  2. **本地密钥生成**：App 本地自动生成 RFC 8410 标准 Ed25519 密钥对，支持在设置页一键复制标准 X.509 SPKI 公钥与核对 SHA-256 指纹，方便上传至和风控制台；
  3. **沙盒安全防丢**：凭据仅保存在应用私有内部存储与专属外部沙盒 `getExternalFilesDir("credentials")`，严禁在手机根目录产生孤立文件；应用覆盖安装升级自动完整保留；
  4. **编译期零密钥**：`build.gradle.kts` 与编译产物彻底清除 `QWEATHER_*` 注入，包体绝对零密钥。
- **JWT 生成**: App 运行时使用 BouncyCastle (Ed25519) 在本地签名生成 JWT，私钥由用户保管
- **依赖库**: `org.bouncycastle:bcprov-jdk18on` (Ed25519 签名支持 minSdk 26；ProGuard 与打包已裁剪排除无关加密套件与 pqc 资源)

### API Host 规范（v4.1.2 血泪教训，严禁重犯）
- **API Host 是开发者账号级随机分配的专属地址**，形如 `xxxxxx.xx.qweatherapi.com`，且**属于身份认证的一部分**，无法由 Project ID 推导，只能从控制台 [设置页](https://console.qweather.com/setting) 复制；
- **官方不存在任何通用/开发域名**：旧公共域名 `api.qweather.com`(2026-06-01 停服)、`devapi.qweather.com`(2026-01-01 停服)、`geoapi.qweather.com`(2026-06-01 停服) 已全部陆续停服；
- **兜底常量只能放显眼占位串**：`QWeatherCredentials.DEFAULT_API_HOST` 保留 `REPLACE_WITH_YOUR_API_HOST` 占位（开发者替换为真实 Host），并在 `isApiHostUsable()` 中拦截——**严禁臆造任何 `*.qweatherapi.com` 之外的域名作为默认值**，v4.1.1 事故即源于臆造出并不存在的 `devapi.qweatherapi.com`；
- **存储层双重兜底**：启动时 `dropInvalidApiHostEntry()` 清除历史遗留的无效 Host，沙盒恢复时 `restoredApiHostOrDefault()` 拒绝带病恢复。

### v7 端点现状（停服公告 2026-07-31）
- **仅 `/v7/grid-weather/*` 与 `/v7/weather/*` 于 2027-08-01 停服**，本项目全部天气接口早已迁移至 v1（`/weather/v1/current|daily|hourly`、`/weatheralert/v1/*`、`/airquality/v1/*`、`/geo/v2/*`）；
- **保留的 v7 端点**：`/v7/minutely/5m`（和风至今未提供分钟级降水 v1 版本，官方文档当前仍为该路径），**不在停服范围内，无需迁移**；
- **天文类 v7 端点（v1.0.7 新增，非核心增强）**：`/v7/astronomy/solar-elevation-angle`（太阳高度角/方位角）与 `/v7/astronomy/moon`（月升月落 + 逐小时月相 `illumination`），用于给玻璃高光提供真实光照数据。二者**不在停服名单内**，但属于"锦上添花"：
  - 调用失败、超时、返回非数值（和风把数值当**字符串**返回，错误时也可能是字符串）时**一律不抛错**，直接置空该字段；
  - UI 侧回落到本地 NOAA 太阳位置算法 + Meeus 月历算法（`ui/glass/SkyPosition.kt`），**功能不依赖这两个端点**；
  - 这两个端点**不记 DataIssue**（本地可兜底，不打扰用户）。

### v1 字段层陷阱（v4.1.3 修正）
- **`wind.scale`（蒲福风级）位于 `wind` 内、与 `speed` 同级**，**不是** `wind.speed.scale`。曾建错层级导致该字段永远解析不到，现已修正并全链路启用：`QWeatherMapper` → `Wind.scale` / `HourlyWind.scale` → `WeatherUtils.windLevelLabel(scale, speed)`（官方优先、本地换算兜底），实况卡与逐小时行均已接入；
- **`metadata.attributions` 是强制展示项**：和风《注明来源》要求使用预警/空气质量的产品**完整展示且不得修改**其内容；预警响应里该数组可能同时包含 URL 与自然语言声明。已由 `AttributionNote` 组件逐条原样渲染（预警详情页底部 + 空气质量卡片底部），禁止截断/改写；
- **astro 扩展字段已全量建模并投入使用**：日出日落卡新增「正午/子夜/天亮(民用晨光)/天黑(民用暮光)」，月出月落卡新增「月上中天/月下中天」。

### 逐小时预报渲染规范（240h 窗口化）
- **数据请求**：主界面 `hours=240`（10 天拉满）；Widget/同步链路仍用 `72`（只需覆盖昨日窗口，省流量）；
- **严禁整条长 Canvas 一次性构建**：240 × 64dp = 15,360dp 宽，必须**窗口化**——`HourlyTemperatureChart` 仅构建视口 ±2 格缓冲范围内的元素，Canvas 用 `translate` 把内容坐标系映射到窗口画布坐标系（步长恒为全局 `HOUR_WIDTH`，不得按窗口缩放）；
- **快速滑动降级**：滚动速度 > 2200px/s 视为快速滑动，Canvas 只画曲线骨架、各行渲染 `HourlyCellPlaceholder` 占位，停止 ~140ms 后恢复完整渲染；
- **回到现在**：滑出 72h 后在卡片标题下方浮出按钮，点击 `animateScrollTo(0)`；时间轴在每天 0 点切换为「明天/后天/M月d日」标记。

## UI 架构与设计规范

### 1. 苹果连续平滑圆角（Continuous Corner / Squircle）
- **架构级统一**：全项目严禁硬编码普通 `RoundedCornerShape`（曲率突变会导致机械生硬感），统一收敛至 `SkyPulseDesignSystem.Shapes` 与 `ContinuousCornerShape`；
- **数学模型**：采用 Apple 工业级超椭圆公式（Lamé Superellipse）：$|x/a|^n + |y/b|^n = 1$（采用苹果黄金指数 $n = 4.2$）；
- **覆盖范围**：不仅首页卡片，搜索页城市列表框、对话框、设置页、底部面板与所有裁剪组件全量使用超椭圆圆角；
- **M3 主题联动**：`SkyPulseShapes` (MaterialTheme) 深度集成连续圆角，基础 M3 组件自动继承。

### 2. 首页六项实时气象指标卡片尺寸与留白
- **比例优化**：空气质量下方的 6 个实时信息块（紫外线、湿球黑球温度、湿度、风向/风速、气压、能见度）采用 `aspectRatio(1.22f)`；
- **消除空旷**：摒弃传统 1:1 正方形造成的上下大面积无意义留白，内边距规范为 `start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp`，保持垂直与水平留白视觉均衡适中。

### 3. 全局屏幕空间统一光场（Unified Light Field）
- **物理光源**：屏幕空间全局虚拟光源锚定在左上方（$X \approx 28\% W, Y = -380\text{dp}$）；
- **视差衰减**：各卡片依据在视口中的绝对坐标同心发散受光，上下深度随列表垂直滑动动态演变高光聚散度与轮廓微光。

### 4. 统一液态玻璃框架（v1.0.5）
- **唯一入口**：所有玻璃面板统一使用 `Modifier.liquidGlass(...)`（`ui/components/LiquidGlass.kt`）；
  主页用 `GlassCard`，次级页用 `secondaryGlassSurface`，弹窗用 `floatingGlassSurface`，
  引导页直接用 `liquidGlass`。**严禁再为单个面板手写材质 / blur / AGSL。**
- **背景源**：页面背景层必须加 `Modifier.layerBackdrop(backdrop)`，并通过
  `LocalGlassBackdrop` 下发给内容；背景层与内容层分离，玻璃只采样实时背景，
  不采样自身内容。
- **库来源**：`app/src/main/java/com/kyant/backdrop/` 是 Kyant0/AndroidLiquidGlass
  （Backdrop，Apache-2.0）的 Android-only vendored 子集。上游 2.x 依赖 Kotlin 2.4/Compose 1.12，
  本项目 Kotlin 2.0/Compose 1.7，故 vendored 并做了兼容适配；升级前先验证构建。
- **形状**：玻璃统一用 `RoundedCornerShape`，与 Backdrop 的 rounded-rect SDF 一致；
  不要再把超椭圆 Shape 传给 lens（会因 SDF 不匹配产生缺角/黑角）。
- **表面色**：v1.0.5 默认**不铺白色罩色**（Clear 玻璃），可读性由背景模糊、边缘高光、
  内外阴影提供；如果后续确实需要压暗/提亮，使用中性 dim 或自适应亮度，不要回退成
  大面积白罩。`onDrawSurface` 若启用，必须与背景层一样被 clip 到面板形状。
- **动态高光**：`LocalGlassLight` / `rememberGlassLight(...)` 计算高光轴向、颜色与强度；
  详见下方「玻璃物理光照模型」。新增玻璃面板只要走 `liquidGlass` 就自动继承，
  不要单独写死高光角度。
- **材质参数收口（v1.0.7）**：模糊半径、雾化浓度、折射厚度、高光宽度/衰减
  **全部收敛到 `ui/glass/GlassStyle.kt`**（`GlassStyles.Surface / Secondary /
  Floating / Onboarding / OnboardingAction`），`Modifier.liquidGlass` 通过
  `LocalGlassStyle` 取值，**调用点不得再硬编码 blur/tint/refraction**；
  要调参只改 `GlassStyle` 一处，全站生效。
- **边缘存在感（v1.0.9 收敛为「薄片」观感）**：玻璃的「边缘」是 **4 层叠加**——
  ①折射带（`refractionHeight`/`refractionAmount`）②高光描边（`Highlight`）
  ③内投影（厚玻璃感的大头）④外投影。v1.0.9 起：
  - 折射带宽砍半（14→7dp）、高光变细变柔且只留在迎光角
    （`highlightAlphaScale` 1→0.62、`highlightWidth` 1→0.5dp、
    `highlightFalloff` 1.2→1.9、`highlightBlurRadius` 0.5→1.2dp）；
  - **内/外投影此前硬编码在 `LiquidGlass.kt`，现已一并收口进 `GlassStyle`**
    （`shadowRadius/OffsetY/Alpha*`、`innerShadowRadius/OffsetY/Alpha*`）——
    「改一处全站生效」对阴影两项此前并不成立，现已补齐；
  - 省电/无背景源的降级路径那条 1dp 白描边也**跟随 `highlightAlphaScale`**，
    避免降级时反而比玻璃态更扎眼；
  - ⚠️ **描边宽度会被 ×2 放大**：vendored `HighlightModifier` 里
    `strokeWidth = ceil(width.toPx()) * 2f`。420dpi 屏上 1dp → 2.625px → ceil 3
    → **实际 6px**；且有量化台阶（0.5dp→4px，0.25dp→2px，0→关闭）。调参按倍数换算。
  - ⚠️ **折射带剖面写死在 shader 里**：`RoundedRectRefractionShaderString` 的
    `circleMap(x)=1-sqrt(1-x²)` 是圆弧剖面，**没有参数能改成直线（斜切面）**；
    真要做斜切面必须改 vendored shader（`circleMap` 换恒等映射）。
    `Lens.kt` 只支持 `CornerBasedShape`，换形状会抛 `throwUnsupportedSDFException`。
- **关键坑（严禁重犯）**：
  1. `drawBackdrop` 为了采样模糊/折射，会把背景层向四周扩 `padding`；
     **必须把该背景层 clip 到面板形状再合成**，否则后绘制的面板会用扩边背景
     覆盖前一个面板的内容（v1.0.5 修过）。
  2. vendored `Lens.kt` 在 `onAttach()` 时 `size` 尚未就绪，必须先判 `size.isSpecified` 再应用；
     否则会抛 `Size is unspecified` 崩溃。
  3. 不要在 Compose 1.7 下恢复 `DrawBackdropNode` 的 `placeWithLayer`/LayoutModifier 方案；
     会触发 `LayoutNode should be attached to an owner`。
  4. 抬高 `blurRadius` 会同步抬高 Backdrop 的 `padding`（离屏层按面板 + 2×radius 记录），
     面板越多、radius 越大，显存与合成开销线性上涨；**模糊半径不要超过 25dp**。
- **验证方式**：临时在背景层画高对比网格，滚动页面确认网格在面板内外保持同一屏幕位置
  （背景不随面板粘滞），并检查四角无黑洞、相邻面板内容不被覆盖；验证后删除网格。

### 4.1 玻璃物理光照模型（v1.0.7，双光源 + 色温科学）
- **定位**：`ui/glass/` 下四个文件构成完整光源体系，**UI 层只消费结果，不自己算光**：
  - `BlackbodyColor.kt`：色温/光谱 → sRGB。口径 = Planck 定律 + CIE 1931 2° 标准观察者
    （Wyman et al. 2013 多瓣高斯拟合）+ CIELAB 色域映射 + sRGB/IEC 61966-2-1。
  - `SkyPosition.kt`：天体位置。太阳 = NOAA Solar Position；月亮 = Meeus 简化月历
    （含被照亮比例）。另含日出日落/各晨昏时刻/月升月落求解。
  - `GlassLighting.kt`：照度 → 感知强度（对数压缩）+ 屏幕空间三维投影。
  - `GlassStyle.kt`：材质 token（见上）。
- **双光源**：太阳与月亮可**同时存在**，各自有独立的角度、颜色与强度；
  vendored 的 `HighlightStyle.Default` 已扩展 `intensity` 与 `secondary`，
  AGSL shader 支持两条光轴（`DefaultHighlightShaderString`，缓存 key 改为 `DefaultDual`）。
- **强度口径（重要）**：太阳与月亮真实照度相差约 5.5 个数量级
  （正午直射日光 ≈ 1.2×10⁵ lux，满月中天 ≈ 0.25 lux，比值 ≈ 1/380 000）。
  直接渲染会让月亮高光彻底消失，故用**对数感知压缩**映射到 0..1，
  满月约为太阳的 30%。**严禁改成线性映射**。
- **色温依据**：
  - 太阳：有效温度 5778 K（IAU 2015）；经大气消光（Rayleigh + Ångström 气溶胶 +
    Kasten-Young 空气质量数）后，正午约 5100 K、地平线附近降到约 1250 K（深橙红）。
  - 月亮：其光谱几乎等同于阳光（月球反照率 0.136，近中性灰），光度学色温约 4100 K；
    夜间"看起来偏冷"是 **Purkinje 效应**（暗视觉蓝移）。本项目按**外观色温 9000 K**
    渲染（与 v1.0.5 夜间高光色 #D6E4FF 实测 9060 K 一致）。
- **屏幕空间投影**：把 (高度角, 方位角) 做三维投影（东向分量 → 屏幕 x，天顶分量 → 屏幕 y），
  因此**日出时高光在右缘、正午在上缘、日落在左缘**。纯屏幕自参考，
  **不依赖罗盘/重力传感器**（全项目零传感器 API）。
- **多城市各自成场**：城市分页里每页用**自己的经纬度与天文数据**计算光源，
  切换城市时高光方向/强度随地点变化；整屏共用一个 `rememberNowMillis()` 心跳，
  **不要每页各起一个定时器**。
- **无光源即无高光**：太阳月亮都不在地平线以上时，`Highlight` 返回 null，
  面板**完全不绘制边缘高光**（黑夜不该有反光）。
  但"完全没有数据源"（首次启动/引导页/缓存空）要回退到默认日光，
  避免玻璃变成死板方块——两者必须区分（见 `GlassLight.kt` 的 `defaultDaylight()`）。
- **数据来源优先级**：和风天文接口 → 本地 NOAA/Meeus → astro 时刻弧线 → 默认日光。
  接口返回的是**字符串数字**，必须用 `toDoubleOrNull()` 严格解析，
  解析失败即视为该来源不可用（`QWeatherMapper.mapAstronomy`）。
- **回归测试**：`app/src/test/java/com/ridgecast/weather/ui/glass/GlassLightingTest.kt`
  与 `ui/components/GlassLightStateTest.kt` 固化了上述物理口径，改动前先跑。

### 5. 按钮组排版规范（v4.1.2 修复「重新生成」按钮重绘换行）
- **同排按钮一律等分宽度**：按钮放入 `Row` 时每个按钮必须带 `modifier = Modifier.weight(1f)`，父 `Row` 必须 `fillMaxWidth()`；
- **按钮文字单行省略**：`Text` 必须设 `maxLines = 1` + `softWrap = false` + `overflow = TextOverflow.Ellipsis`，**严禁让按钮文案换行撑高**；
- **状态切换文案不得改变宽度**：文案由「复制公钥」变为「已复制 ✓」这类变长时，因为等分宽度才不会引发兄弟按钮重新测量与抖动；
- **加载态用显式参数**：`GlassActionButton(loading = true)`，**严禁用 `text == "xxx"` 这类字符串比较来判断是否展示 loading**。

### 6. 天气族归类（单一事实来源，严禁各处另写关键词链）
- **唯一入口**：`util/WeatherFamily.kt` 的 `classifyWeather(skycon)` 把和风 skycon 归类到 `WeatherFamily`（Clear / PartlyCloudy / Cloudy / Thunder / Rain / Snow / Sleet / Hail / Haze / Wind / Unknown）；
- **消费方**：背景渐变（`WeatherUtils.getWeatherGradient`）、玻璃卡片配色（`getWeatherTheme` 的 `isPrecipitating`）、粒子特效（`WeatherEffectOverlay.effectTypeOf`）、城市卡片色（`CityListRow.getCityCardGradient`）、逐时图表色与降水概率（`HourlyForecast`）；
- **血泪事故**：`THUNDER_SHOWER` / `SLEET` / `HAIL` 不含任何旧关键词（RAIN/STORM/SNOW/CLOUDY/CLEAR/HAZE/WIND），曾全部落进 `else -> 晴天蓝`，出现「闪电配晴空」；同时 `THUNDER_SHOWER` 被判为非降水而套用浅色玻璃。**新增 skycon 或新增判定时只改 `classifyWeather` 一处**；
- **判定顺序即优先级**：`THUNDER` 最先（否则被当成普通降水）→ `SLEET`/`HAIL` 独立 → `PARTLY_CLOUDY` 先于 `CLOUDY`（前者含子串）→ `SNOW`/`RAIN` 先于裸 `STORM`；
- **族 → 调色板映射**（`ui/theme/Color.kt`，每组 5 色）：Clear/Unknown→晴、PartlyCloudy→多云、Cloudy→阴、**Thunder→雷暴（独立配色，比普通雨更暗更沉）**、Rain/Hail→雨、Snow/Sleet→雪、Haze→霾雾尘、Wind→大风。

### 7. 天空渐变锚点（唯一口径）
- **`SkyGradientStops`（`util/WeatherUtils.kt`）是全项目唯一锚点**：非等距 `0 / 0.40 / 0.65 / 0.85 / 1.0`，天顶色占上 40%；
- **所有天空渐变必须走 `skyGradientColorStops(colors)`**（主屏 `WeatherBackground`、次级页 `weatherPageBackground`、root 层 `screenBackgroundBrush`），**严禁直接用 `Brush.verticalGradient(colors = ...)` 的默认等距停靠**——两套锚点并存会让「天顶压深」的设计口径失效；
- `skyGradientColorStops` 在颜色数与锚点数不一致时退回等距分布（直接 zip 会静默截断并把后面的颜色挤在同一个锚点上）。

## 离线逆地理编码 (Offline Geocoding)
- **定位与编码方案**: 采用全离线两阶段空间查询体系（阶段一：天地图 2,900 个法定区县多边形射线法命中；阶段二：民政部 2026 最新 39,188 个乡镇街道驻地最近邻匹配）
- **数据管线位置**: `data/geocoding/`（全流程构建脚本 `build_offline_geodata.py`、区县边界 `counties_2026.geojson`、乡镇标准字典 `townships_2026.json`）
- **拓扑特性**: 包含对两江新区（500157）与加格达奇区（232761）执行硬外壳差集剪裁后的 100% 紧密填充无缝多边形
- **设计规范**: 详见 `docs/OFFLINE_GEOCODING_SPECIFICATION.md` 与 `data/geocoding/README.md`

## AMAP (高德地图)
- **定位服务**: 历史版本曾使用 AMAP Location SDK 与 Web API 进行定位与逆地理编码；现已由本地全离线逆地理编码体系取代，无需外部网络请求与 API Key。

## 数据完整性校验层与示例数据 (v1.0.7)
- **校验器**：`util/WeatherDataValidator.kt`，按统一口径检查一份 `WeatherResponse` 是否字段齐全，
  逐项给出路径（如 `daily.astro[3].sunrise`），并区分**必填缺失**与**可选缺失**（如天文快照）。
- **日志开关**：**默认关闭**（`WeatherDataValidator.logEnabled = false`，零 IO）。
  打开后每次刷新与每次生成示例数据都会写文件日志（TAG = `DataValidator`），
  全部齐全则打印「数据完整（已校验 N 项）」，有缺失则打印缺失清单。
- **示例数据**：`data/mock/MockWeatherData.kt`，字段与真实和风接口**完全同构**
  （实况/分钟级/24h 逐时/10 天逐日/预警/天文快照），可直接当作"接口返回"喂给校验器。
- **位置口径**：联合国大会 2018 年以 164 票通过决议，推荐用 **Equal Earth**
  （EPSG:8857，等积投影，Europe-Africa centred）替代墨卡托作为官方世界地图。
  该地图中央经线为 0°，图幅几何中心 = **赤道 × 本初子午线 = 北纬 0°、东经 0°**，
  落在**几内亚湾海域**（非洲西岸外海），故示例城市名为「几内亚湾」。
  气候按赤道热带海洋性（Af）编写：全年 24~30℃、湿度 > 60%、午后对流雷阵雨、
  西南季风、紫外线全年极强。
- **一致性保障**：`app/src/test/java/com/ridgecast/weather/data/mock/MockWeatherDataTest.kt`
  断言示例数据**零缺失**。真实接口字段升级 → 校验器同步升级 → 该测试立刻指出
  示例数据缺了什么，**不需要人工逐字段核对**。

### 示例数据铁律：只给「原始观测量」，派生量一律由 App 自算
- **空气质量：实况 + 逐小时（已接入），逐日不接**。
  - 端点：`/airquality/v1/current`（实况）、`/airquality/v1/hourly`（未来 24h，逐时 AQI 行用）；
    **逐日 `/airquality/v1/daily` 不接**（展示价值低，多一次请求）；
  - **中国区空气质量预报不提供污染物详细数据**（和风官方《中国空气质量说明》），
    逐时响应只有 `indexes`（`cn-mee-1h` / `cn-mee`），没有 `pollutants`；
    因此 `QWeatherMapper.mapAirHourly` 必须双路：
    ① 有分项浓度 → 本地 US EPA 自算；② 无分项浓度 → 回退官方 `indexes[].aqi`。
    **严禁**只判断 `pollutants` 是否为空就返回 null，否则国内用户只会看到一条空行；
  - 官方逐时端点的 `indexes` 在多数地区没有 us-epa，因此有分项浓度时仍由
    **分项浓度本地自算**（`AqiCalculator`）——与实况同一套算法；
  - 模型 `HourlyAirQuality` 存分项浓度（可选）+ 官方逐时 AQI（可选），
    逐时 AQI 由 `HourlyAirQuality.resolvedHourlyAqi()` 统一口径产出；
  - **中国 AQI → 美国 AQI**：`util/ChinaAqiConverter.kt` 是唯一换算入口。
    已知 `indexes[].primaryPollutant.code` 时，按中国标准反推该污染物浓度，
    再走 `AqiCalculator` 的美标公式；无首要污染物（IAQI<50 时官方为空）时，
    对六种污染物分别换算后取中位数。**严禁**用单一 AQI→AQI 拟合曲线：
    同一中国 AQI 在不同首要污染物下的美国 AQI 区间可能非常宽
    （例如中国 AQI 100：PM10 约 98，PM2.5 约 165，O3 约 190）；
  - 两种来源都没有时，逐时 AQI 行**整行不渲染**（不能留下空白行）；
  - 逐时端点失败**不记 DataIssue**（该行有则显示无则不显示，报错会每次刷新弹提示）；
  - 计费：空气质量属「天气和基础服务」，与天气预报同一阶梯，**每月 5 万次内 0 元**；
- **AQI / AQHI / 分项 IAQI 全部由 App 自算**：
  - `AqiCalculator`（US EPA）+ `AqhiCalculator`（香港 EPD）是唯一算法；
  - 统一取值口径在 `util/AqiCalculator.kt` / `util/AqhiCalculator.kt` 的扩展函数
    `AirQuality.resolvedAqi()` / `resolvedAqhi()` / `resolvedCategory()` / `resolvedPrimaryPollutant()`：
    **接口给了就用接口的，没给就按分项浓度自算**，UI 一律走这几个函数；
  - 示例数据**只给六项分项浓度**（PM2.5/PM10/O3/SO2/NO2/CO + 单位），
    **不预置** `aqi` / `*Iaqi` / `description`——否则会出现「浓度和 AQI 对不上」；
- **分钟级降水必须是真数据**：下雨时给 5 分钟累计降水（对流单体：中间强两端弱），
  不下雨时全 0；
  **必须与逐时降水量自洽**：同一小时内 12 个 5 分钟累计之和 = 该小时的降水量（mm），
  否则图上强度会和逐小时预报对不上；
- **分钟级 summary 是自然语言描述**（和风 /v7/minutely/5m 的 `summary` 口径，
  官方示例「95分钟后雨就停了」），**不是「有降水/无降水」这种标签**：
  有雨时按数据推导「X分钟后开始有雨，Y分钟后雨就停了」，无雨时「未来两小时无降水」；
- **分钟级降水的面板归属（生产 UI 规则）**：
  - **有降水** → 只显示「分钟级降水」卡片，**卡片头部用 API 返回的描述**
    （`minutely.description`），**不再另外渲染一条描述面板**（同一句话说两遍）；
  - **无降水**（或用户在设置里关掉了分钟级卡片）→ 只显示 API 返回的文字描述面板；
  - 即：`forecast_keypoint` 面板与分钟级卡片**互斥**，由 `showMinutely` 二选一；
- **标题必须描述正在展示的那份数据**：展示示例数据时标题是「几内亚湾」（`MockWeatherData.DEFAULT_CITY_NAME`），
  展示真实数据时才用城市名；`WeatherUiState.Success.isSampleData` 标记当前是否示例数据。
  **严禁**在 UI 层把地名改写成「北京市」或过滤掉「Mountain View / 美国」这类真实地名。

## 版本管理
- **版本号位置**: `app/build.gradle.kts` 中的 `versionCode` 和 `versionName`
- **版本号升级**: 发版时 patch +1、versionCode +1，无需单独的 bump 脚本。当小版本号（patch）超过 100 之后自动进位并迭代一次中版本号（minor），例如：`3.0.100` 之后的下一个版本就是 `3.1.0`。
- **当前发布状态（v1.0.5 / 2026-10-19）**: 全 UI 切换至统一 Backdrop 液态玻璃框架（主页、设置、城市管理、预警详情、引导页、浮动弹窗）；Clear 玻璃无白罩，太阳/月亮轨迹驱动动态高光，阴影收敛；修复扩边背景覆盖相邻面板、直角白遮罩、黑角与背景采样粘滞。正式 APK 经本地签名后附带于 GitHub Release（v1.0.5）分发。
- **当前发布状态（v1.0.7 / 2026-10-20）**: 玻璃材质参数收口到 `GlassStyle`；折射参数对齐上游 Backdrop 官方口径（`blur 4dp`、amount = 2 × height、height 收敛到最小圆角半径内）；高光升级为**太阳 + 月亮双光源**（物理高度角/方位角 → 屏幕空间三维投影，CIE 统一口径色温）；多城市按各自经纬度各成一场；接入和风天文接口（带本地 NOAA/Meeus 兜底）；新增数据完整性校验层与重做后的示例数据（世界地图中心点·几内亚湾）。正式 APK 经本地签名后附带于 GitHub Release（v1.0.7）分发。
- **当前发布状态（v1.0.8 / 2026-10-20）**:
  - **背景色错配修复**：`THUNDER_SHOWER` / `SLEET` / `HAIL` 过去不匹配任何关键词而落进「晴天蓝」，
    出现「闪电配晴空」；新增 `WeatherFamily` 单一归类入口 + 雷暴专属配色；
  - **天空渐变锚点统一**：全站改用非等距 `SkyGradientStops`（天顶占 40%），消除「两套锚点并存」；
  - **示例数据重构**：只给原始观测量，派生量一律 App 自算（AQI/AQHI/IAQI）；
    地点标题与展示数据一致（几内亚湾）；分钟级降水与逐时降水量自洽、summary 改为官方自然语言口径；
  - **接入和风逐小时空气质量** `/airquality/v1/hourly`：恢复首页逐时 AQI 行 + 设置页开关，
    AQI 由本地 EPA 算法自算（官方逐时无 us-epa 指数）；逐日空气质量不接。
- **当前发布状态（v1.0.9 / 2026-10-20，本地已构建待测试）**:
  - **玻璃边缘存在感收敛为「薄片」观感**：折射带宽砍半、高光变细变柔且只留迎光角、
    内投影收小（厚玻璃感的大头）；内/外投影参数一并收口进 `GlassStyle`，
    补齐此前「改一处全站生效」对阴影两项的缺口；省电降级路径的描边同步跟随高光增益。
- **当前发布状态（v1.0.10 / 2026-11-07，本地已构建待测试）**:
  - **逐时 AQI 中国区空行修复**：和风中国区空气质量预报不返回 `pollutants`，
    仅返回 `indexes`（`cn-mee-1h` / `cn-mee`）；`mapAirHourly` 增加官方指数回退，
    无任何数据时整行隐藏，不再留下空行；
  - **WBGT 指标卡边缘对齐**：点击水波纹改为玻璃之上的独立 `RoundedCornerShape`
    覆盖层，不再用 `ContinuousCornerShape` 包住整张玻璃卡；玻璃外投影/高光完整，
    绿色底色与玻璃 SDF 对齐，修复四角被多切、底部灰影外露的错位。
- **当前发布状态（v1.0.11 / 2026-11-07，本地已构建待测试）**:
  - **中国 AQI → 美国 AQI 换算**：新增 `ChinaAqiConverter`，按首要污染物反推浓度后
    走 US EPA 公式；无首要污染物时取六污染物中位数，避免单一拟合曲线在
    PM10/O3 等不同污染类型下产生大幅偏差。
- **当前发布状态（v1.0.14 / 2026-11-28）**:
  - **香港 EPD AQHI 同步 2025-03-22 最新标准**：全量更新 `%AR` 分级阈值（1–10+：`1.87 / 3.73 / 5.60 / 7.46 / 9.33 / 11.20 / 12.81 / 14.94 / 17.08 / 19.21`），与已更新的 2025 版 $\beta$ 系数对齐；统一气体浓度默认按 `μg/m³` 处理，仅显式 `"ppb"` 时折算；
  - **美国 EPA AQI 同步 40 CFR Part 58 Appendix G（2024-05-06 最新标准）**：修正 PM2.5 Hazardous 断点（`225.5–325.4 → 301–500`）并合并各污染物 `301–500` 单段；修复直接传入小数 `ppb`/`ppm` 时可能落入断点缝隙的问题；全链路兼容 Unicode Micro Sign `µg/m³`（`U+00B5`）；
  - 含 v1.0.10–v1.0.13 本地演进：逐时 AQI 中国区回退与 `ChinaAqiConverter` 换算、WBGT 卡片圆角对齐、定位/组件/小组件与通知模块模块化重构。正式 APK 经本地签名后附带于 GitHub Release（v1.0.14）分发。

## 发版与构建规则
- **本地编译优先**: 以后所有 Release 版本采用本地优先编译验证（`./gradlew assembleRelease`），不再推送到 GitHub Actions 远程编译；
- **GitHub 只提交代码，不编译（v4.1.2 起）**: 仓库不再保留任何 CI 编译工作流（`.github/workflows/build.yml` 已删除），push 仅用于同步源码，任何 APK 一律由本地编译产出；
- **编译产物归档**: 本地编译成功后，将 `app/build/outputs/apk/release/app-release.apk` 复制重命名为工作区根目录的 `ridgecast-v<versionName>.apk`；
- **包体安全性**: 由于已彻底清除编译期密钥注入，发布包不包含任何敏感信息，但仍保持私下分发规范；
- **同步推送到 GitHub Release（v1.0.2 起确立标准流程）**: 每次版本更新在本地构建验证通过后，**必须同步推送到 GitHub Release**：
  1. 提交代码并推送至 `origin main`；
  2. 创建对应版本 tag 并推送：`git tag v<versionName> && git push origin v<versionName>`；
  3. 通过 `gh release create v<versionName> ridgecast-v<versionName>.apk --title "RidgeCast (脊线天气) v<versionName>" --notes "..."` 将本地归档产物同步上传至 GitHub Release。Release notes 须包含变更说明并声明 key-free 与本地构建来源。上传前确保通过安全审计。

## Git 操作规范
- **git操作**: 除非用户主动要求提交/推送（必须每次对话明确提出发版-不能根据上下文内容自己推测），否则不要提交/推送代码到远程仓库
- **提交信息**: git commit message 不得添加 Co-Authored-By 行或其他 AI 协作者标记
- **提交语言**: 所有 Git 提交描述（commit message）必须使用英文


## 包体命名
- **APK 命名**: `ridgecast-v<versionName>.apk`
- 下载到工作区的 APK 必须使用该格式
- **APK 清理**: 每次构建成功并生成新的 APK 后，清理根目录中旧的 `ridgecast-v*.apk` 包，仅保留最新构建产物；除非用户明确要求保留历史 APK

## 参考素材与逆向分析 (ref/)
- **目录约定**：所有用于学习/对照的外部素材统一放在仓库根目录 `ref/` 下；APK 放在 `ref/apks/`，其他反编译产物、外部代码样本、设计参考等也放在 `ref/` 下（可按类型再分子目录）。
- **不纳入版本控制**：`ref/` 已加入 `.gitignore`（`/ref/`），严禁提交 APK、反编译产物或大体积二进制到仓库；只提交分析结论与必要的小体量文档。
- **APK 逆向分析**：使用已安装的 `reverse-engineer-anything` skill（来源 https://github.com/morluto/rea）分析 APK 时，APK 留在 `ref/apks/`，解码/反编译产物优先输出到 `/tmp` 或 `ref/decoded/` 等本地目录，不要写入 `app/` 源码树。
- **分析边界**：仅在用户明确要求时执行 APK/外部代码分析；分析结论应聚焦与本项目 UI/功能相关的可复用实现细节，避免把外部素材的版权代码直接复制进本项目。

## 编码规范
- **所有源码文件统一使用 UTF-8 编码（无 BOM）**
- 涵盖文件类型：`*.kt`、`*.java`、`*.xml`、`*.gradle`、`*.kts`、`*.properties`、`*.md`、`*.json`、`*.pro`
- AI 工具执行命令时必须确保不破坏文件编码，避免使用可能导致 GBK/GB2312 混入的写入方式
- 如需写入文件内容，始终指定 UTF-8 编码
