<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/AICL_logo_dark_theme_512_transparent.png">
    <img src="docs/brand/AICL_logo_light_theme_512_transparent.png" alt="AICL Logo" width="160" />
  </picture>
</p>

# Alice In Cradle Launcher

又名：AICL、AliceInCradle手机启动器、AIC启动器、AliceInCradle启动器等

一个面向《Alice In Cradle》此游戏的跨平台启动器，纯Kotlin编写。

简单原理：Box64 --翻译→ Wine64 --调用与传入参数→ DXVK+硬件驱动 → 实现安卓端运行AIC


（截图一 截图二 截图三）



## 功能



（目前还在做，你不急我急，你急我不急）




## 下载与安装

### 方案一 直接下载＆安装预编译版本

直接在仓库的Releases页面获取最新构建的 `AICL.apk`并安装。

### 方案二 本地编译
贡献者测试代码或愿意折腾的用户，可使用 Android SDK / Gradle 构建，没搭环境请自行搭建，这里不出教程：
   ```bash
   git clone https://github.com/hazure/AliceInCradleLauncher.git && cd AliceInCradleLauncher/client/android && ./gradlew assembleDebug && cd app/build/outputs/apk/debug && if [ -f app-debug.apk ]; then echo "Done!"; else echo "Failed"; exit 1; fi
   ```

## 免责声明

本软件（AliceInCradle Launcher，简称 AICL）采用 MIT 许可证开源。本软件为第三方开源项目，与《Alice In Cradle》游戏官方及原作者（下称“官方”）无任何关联。《Alice In Cradle》包含**限制级内容**，在下载、安装或使用本软件前，请仔细阅读以下条款：

> AICL仅为在 Android 设备上运行《Alice In Cradle》提供技术辅助，不包含游戏本体或任何受版权保护的游戏资产，也不提供、不鼓励任何绕过游戏官方验证、检测或限制的方法。用户应自行确认其使用方式符合游戏官方服务条款；因使用非官方支持环境（包括但不限于各类兼容层、虚拟机或模拟器环境）产生的任何后果，均由用户自行承担！

0. **严禁未成年人使用**：
 本软件仅面向已满18周岁的成年用户。
 鉴于《Alice In Cradle》游戏本身包含成人内容及社区争议，我们坚决禁止未成年人使用本软件。
 （贴吧截图）
 若未成年人坚持私自使用，
 后果由未成年人及未成年人监护人自负；
 后果由未成年人及未成年人监护人自负；
 后果由未成年人及未成年人监护人自负！
 重要的话已说三遍，如你未满**18周岁**，请立即停止使用并删除本软件、移除对本项目Star、彻底清理本地AICL相关痕迹。
 **我们不面向于未成年人，若出事本项目概不负责！**
1. **学习交流性质**：本项目仅供技术学习与交流使用，严禁用于任何商业用途、倒卖或非法途径。下载后请在 24 小时内自行删除。
2. **无官方关联**：本软件不包含游戏本体。本项目绝不接受任何与游戏本体相关的 Issue 反馈(涉及启动器的可以提)。请勿就本软件的使用问题骚扰官方/原作者，容易加速本项目的停更甚至删库，更严重的则是封禁Owner Github账号或官方/原作者找了咋们国内的律师什么的...请各位珍惜此项目。
3. **使用风险自担**：您明确知晓并同意，使用本软件的风险由您自行承担。本软件按“现状”提供，不附带任何明示或暗示的担保。因使用本软件（包括但不限于容器配置、Mod 加载、文件操作）导致的设备损坏、数据丢失或游戏崩溃，本项目开发组不承担任何责任。
4. **用户行为约束**：严禁利用本软件从事任何违反法律法规或侵犯他人权益的行为。因用户违规行为引发的任何纠纷或损失，由用户自行承担。
5. **条款接受**：您下载、安装或使用本软件，即视为您已阅读、理解并同意本免责声明的全部内容。

如您不同意上述全部其一或者全部条款，请立即停止使用并删除本软件，本项目不会收集用户信息，请放心。



## 致谢 / Credits

### 代码贡献者
[@Hazure](https://github.com/hazure)

### 美术及UI视觉设计贡献者
[@CircuitDG](https://github.com/CircuitDG)