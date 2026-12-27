# LUT 来源与许可

App 内置滤镜（assets/luts/）使用的 3D LUT 来源：

| 文件 | 胶片模拟 | 来源 | 许可 |
|---|---|---|---|
| fuji_ACROS.cube | ACROS（黑白） | sguyader/FilmSim（HaldCLUT 转换） | CC0（可商用） |
| fuji_VELVIA.cube | VELVIA | abpy/FujifilmCameraProfiles | CC BY-NC-SA 4.0（禁商用） |
| fuji_ASTIA.cube | ASTIA | abpy/FujifilmCameraProfiles | CC BY-NC-SA 4.0（禁商用） |
| fuji_CLASSIC_NEG.cube | 经典负片 NC | abpy/FujifilmCameraProfiles | CC BY-NC-SA 4.0（禁商用） |
| fuji_NOSTALGIC_NEG.cube | 怀旧负片 NN | abpy/FujifilmCameraProfiles | CC BY-NC-SA 4.0（禁商用） |

注意事项：
- CC BY-NC-SA 4.0：可修改、分发、创作衍生品，但必须署名、以相同许可共享、**不得用于商业用途**。
- 使用 abpy LUT 拍摄产生的**照片本身**不受该许可约束（仓库原文：photographs produced with these profiles are entirely your own work）。
- 如未来 App 需商业化，需替换为 CC0/开源许可 LUT（如 t3mujinpack 等价风格）。

hald2cube.py：HaldCLUT PNG/TIFF → 32 级 .cube 转换脚本。
