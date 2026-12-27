# 咔嚓仔 ZZZCam 📸

> 觉得FES的相机画质差？

## 有什么好玩的

| 功能 | 说明 |
| --- | --- |
| 🎞️ 滤镜 | **原色 / ACROS 黑白 / VELVIA 浓郁 / ASTIA 柔和 / 经典负片 NC / 怀旧负片 NN**。GPU 渲染，每帧全分辨率零延迟，滑动取景不掉帧 |
| 🏷️ 贴纸 | 37 张绝区零梗贴纸，编辑方式完全忠诚于游戏。数量不够是懒得抠了。 |
| 🖼️ 边框 | 22 款贴图边框，取景时框外实时压暗 |
| 🌙 算法 | 自动请求系统相机的智能扩展模式（不支持则降级 HDR），和滤镜同时生效，无需手动切换 |

## 项目结构

```
app/src/main/java/com/zzzcam/app/
├── MainActivity.kt              # 相机主界面：分层预览、创意菜单（滤镜/边框/贴纸）、
│                                #   贴纸编辑态、出图烙印流水线（滤镜→裁剪→贴纸→边框）
├── camera/
│   ├── CameraController.kt      # CameraX 相机生命周期、拍照、厂商扩展算法接入
│   └── LutEffect.kt             # GPU 滤镜：GL 着色器逐帧实时套 cube LUT
├── filter/
│   ├── Filter.kt                # 滤镜列表（原色 + 5 款）
│   └── CubeLut.kt               # cube LUT 文件解析
├── frame/
│   └── Frame.kt                 # 边框列表（22 款）
├── sticker/
│   ├── Sticker.kt               # 贴纸素材库（37 张）
│   └── StickerTouchListener.kt  # 贴纸手势：单指拖动 / 双指缩放旋转
└── ui/
    └── FrameDimView.kt          # 边框框外压暗层
```

素材都在 `res/` 里：`assets/luts/` 是内置 LUT，`drawable-nodpi/` 是边框、贴纸和图标。

`luts/` 是仓库根目录下的 LUT 工作目录（HaldCLUT → cube 转换脚本、素材缩略图生成脚本、素材许可）。

## 滤镜 LUT 的来源和许可

LUT 内置在 `app/src/main/assets/luts/`，均来自开源社区（详见 `luts/LICENSE.md`）：

| 滤镜 | 来源 | 许可 |
| --- | --- | --- |
| ACROS | [sguyader/FilmSim](https://github.com/sguyader/FilmSim) | CC0（可商用） |
| VELVIA / ASTIA / NC / NN | [abpy/FujifilmCameraProfiles](https://github.com/abpy/FujifilmCameraProfiles) | **CC BY-NC-SA 4.0（禁止商用）** |

## 怎么构建

JDK 17 + Android SDK（platform 36），然后：

```bash
./gradlew assembleDebug    # 出包在 app/build/outputs/apk/debug/
```

## License

代码仅供学习交流，同人爱好作品，

LUT 素材许可见 `luts/LICENSE.md`。
