# 小米 17 Pro Max 适配说明

本文记录 Photon Camera 针对 **Xiaomi 17 Pro Max（2509FPN0BC / popsicle）** 的适配结论与实现方式，全部数据来自真机 Camera2 实测（Android 17 / SDK 37）。

## 1. 真机相机能力（实测）

| Camera ID | 角色 | 物理焦距 | 传感器尺寸(mm) | 等效焦距 | 光圈 | 最大输出 |
| --- | --- | --- | --- | --- | --- | --- |
| 0 | 逻辑后摄（0.7x–10x 连续变焦，physical=[2,3,4]） | 6.62 | 9.994 × 7.496 | ≈ 23 mm | f/1.67 | 4096×3072 |
| 1 | 前摄 | 3.10 | 5.014 × 3.760 | ≈ 21 mm | f/2.20 | 4096×3072 |
| 2 | 后摄主摄 | 6.62 | 9.994 × 7.496 | ≈ 23 mm | f/1.67 | 4096×3072 RAW/JPEG |
| 3 | 后摄超广角 | 2.57 | 5.014 × 3.760 | ≈ 17.7 mm（≈0.77x） | f/2.40 | 4096×3072 RAW/JPEG |
| 4 | 后摄 5x 潜望长焦 | 21.77 | 6.554 × 4.915 | ≈ 115 mm（5.0x） | f/2.60 | 4096×3072 RAW/JPEG |
| 5 / 6 | 主摄影子设备（与 2 同参数，系统相机独占） | 6.62 | 同上 | ≈ 23 mm | f/1.67 | 4096×3072 |

关键结论：

- 公开 cameraIdList 只有 0 和 1，但 2/3/4/5/6 都可以直接用 openCamera 打开（属隐藏物理相机），因此 Photon 可以按镜头直连，拿到最好的画质与最可控的变焦链。
- SENSOR_INFO_PIXEL_ARRAY_SIZE 对所有镜头都是 4096×3072；**HAL 不向第三方暴露 8192×6144 的 RAW 流**（实测 RAW 8192×6144 会 CONFIGURE_FAILED）。
- 8192×6144 的 **JPEG** 流可以被配置，但产出体积仅约 0.9 MB（12.6MP 上采样），属伪高像素，不采用。
- 可用的厂商会话参数键（部分）：org.codeaurora.qcamera3.sessionParameters.EnableInsensorZoom、EnableSnapshotOnlyInsensorZoom、EnableMFNR、HDRMode、EnableHDRDCGMode、ExtendedMaxZoom、com.xiaomi.sessionparams.*。

## 2. Photon 侧适配（本仓库改动）

### 2.1 随包设备配置

app/src/main/assets/device_configurations/xiaomi_17_pro_max.json，首次启动由 BuiltInDeviceConfigurationMigration 自动应用一次：

- preferred_main_camera_id = "2"：主摄固定为物理主摄。
- custom_lens_ids = ["2","3","4"]：显式收录主摄 / 超广 / 5x 潜望。
- lens_id_blacklist = ["0","5","6"]：屏蔽逻辑相机 0（与 2 重复）和主摄影子设备 5/6，避免同焦距重复镜头。
- hdr_plus_frame_count = 12：HDR+ 堆栈帧数。
- isz_lens_configs：主摄 2x（46 mm）与长焦 2x（230 mm / 10x）两枚 ISZ 虚拟镜头，绑定 insensor_zoom 厂商参数，实现无损变焦档位。

### 2.2 ISZ 会话参数

org.codeaurora.qcamera3.sessionParameters.EnableInsensorZoom 是高通平台的**会话参数**，写在拍摄请求上会被 HAL 拒绝。
Camera2Controller.FORCED_VENDOR_SESSION_PARAMETER_KEYS 因此把 VendorCaptureKey.INSENSOR_ZOOM 归入会话参数集合，只在建立会话时下发。

### 2.3 5000 万像素的正确实现

真机不给第三方 50MP 原生流，因此 Photon 用两条互补路径交付"5000 万像素"：

1. **RAW 超分（推荐，画质最好）**：以 4096×3072 RAW 为输入，走专业模式 + rawOutputUpscaleMode = MGC_RAISR（RAISR 固定 2x）→ 输出 **8192×6144 / 50.3 MP**。
   Photon 自己的去马赛克、降噪、锐化、DCP/LUT 全部作用在 RAW 域，细节优于系统相机的直出上采样。
   内置预设 builtin_50mp 一键进入该形态。
2. **幻影模式（系统相机 50MP 原图 + Photon 调色）**：系统相机拍真正的 50MP JPEG，Photon 在后台按 MediaStore 监听、导入、套用当前 LUT/配方。

### 2.4 幻影模式的数据安全修复

原实现默认**覆盖系统相机原图**（phantom_save_as_new 默认 false），且在源文件是 HEIC/RAW 时也会把 JPEG 字节写回原文件。
本仓库改为：

- phantom_save_as_new 默认 true；
- 只要源文件不是 JPEG（HEIC/RAW 等），强制另存新图，绝不覆盖原文件。

## 3. 徕卡影调

新增两个内置预设，均复用既有 leica_m9 LUT 与 Photon 的 ColorRecipe 引擎（不改动 RAW 管线）：

- builtin_leica_classic（徕卡经典）：轻微降饱和、压高光、抬暗部、S 形主曲线，冷调内敛。
- builtin_leica_vivid（徕卡生动）：提高对比与饱和度、加强红/蓝主色、降低暗角强度。

## 4. 已知限制

- 超广角实际等效约 17.7 mm（0.77x），以 Camera2 元数据计算为准。
- 长焦 5x 之外的高倍率全部为数字变焦，10x 档通过 ISZ 虚拟镜头取得尽可能高的细节。
- HAL 未向第三方暴露 xiaomi.scaler.availableStreamConfigurations 等厂商特性键，因此无法走厂商原生全分辨率 RAW 通道。
