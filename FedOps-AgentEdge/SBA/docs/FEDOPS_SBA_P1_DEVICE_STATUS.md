# FedOps SBA P1：Device 状态审计与最小接入

本轮完成 Android 的兼容状态接入与隔离候选契约，**没有完成真实设备注册或 Server Device Online 验收**。已审计源码没有可直接复用的账户绑定 Device Registration/Presence API，当前工具也没有发现连接的手机。未部署 Backend、未修改数据库、未发布任何 Release/ArtifactSet/Snapshot。

## 1. 根因与审计范围

Android 分支：`fedops-ondevice-unification`，HEAD：`24ace8eff5a5755e6492871d6bd0edf45f0d94cb`。工作区包含 P0 和其他既有修改；没有 reset、clean、提交、Push、Merge。三个本轮修改的既有文件已原样备份到 `/tmp/fedops-p1-audit/original/`。

审计来源：

- SBA 当前源码。
- `/mnt/e/MERL-ICML2024/FedOps-Platform-local-cross-runtime`：Web Backend、Server Manager、数据库模型与 Device Delivery 契约。
- `/mnt/e/MERL-ICML2024/FedOps-Platform-artifact-integration`、`/mnt/e/MERL-ICML2024/FedOps-Web` 的 Web 路由/模型对照。
- `/mnt/e/MERL-ICML2024/FedOps-AgentStudio-android-artifacts` 的 Studio UI、API 与契约。
- `/mnt/e/MERL-ICML2024/fedops-p1-audit/P1-STATUS.md` 是此前其他工作的历史审计，仅作为上下文，不当作本轮运行证据，也不覆盖用户已确认的 ArtifactSet published 结果。

真实来源如下：

1. `FedOpsAccountViewModel` 完成 Login → Auth Check → My Tasks，没有设备注册调用。认证成功只能证明账户 Session。
2. Android 的 `federated/fedops/FedOpsClientManager` 是 Task 训练生命周期管理器；`FederatedLearningViewModel.startFederatedTraining()` 才创建它。它循环调用旧 Server Manager 的 `RegisterFLTask`，并非登录后通用设备注册。
3. 该 FL 路径仍选择 `FedOpsEnvironment.LOCAL_USB`，Server Manager 是 `http://127.0.0.1:28000`，默认设备值为 `android-client` / `android-device`。所以已验证的 Wi-Fi Web 登录不会自动产生旧 FL 客户端记录。多台手机也不能把这个相同常量当作独立设备身份。本轮遵守边界，未改动 FL、Flower 或 Campaign。
4. `engine/FedOpsClientManager` 也由 EngineService 的已有训练操作启动，使用旧 FL 接口，不属于 Account 登录后的注册流程。
5. Server Manager `services/server/server_manager/app.py` 的 `FL_task_list` 是进程内列表，按 `(FL_task_ID, Device_mac)` 更新；没有认证账户绑定。`Device_online` 接受客户端提交的布尔值，`last_request_time` 记录服务器收到旧 FL 通信的时间；后台按约 300 秒过期清理，不能视为新的可信、账户绑定 Presence 契约。
6. Studio `apps/studio-web/src/features/workspace/AndroidArtifactsPanel.tsx` 的 Device Delivery 区域直接渲染固定文字 **Device not certified**，Publish Device Release 按钮被禁用。它没有订阅 Android 登录或设备在线 API。单纯注册设备也不应把这里变为 Certified。
7. Android 原 `DeviceModelsScreen` 只读取 Artifact Manifest、发起 capability resolve、下载并校验本地文件；没有 Device 注册/在线状态 ViewModel。`DeviceCapabilities.declaration()` 的 `runtimeProviders` 默认空，不会因 ORT 库存在而声明完整训练支持。

## 2. 状态字段与权威来源

| 状态 | 实际字段/来源 | 含义与限制 |
|---|---|---|
| Account Authenticated | `/fedops/api/auth/check` 的用户身份；Android `FedOpsSessionState.LoggedIn` | 正式账户认证；不是注册或认证设备 |
| Device Registered | 审计的 Web Backend 没有账户绑定通用设备表/路由 | 显示 Unavailable，不冒充未注册，也不猜测已有设备记录 |
| 旧 FL Client Registered | Server Manager `FL_task_list`，键为 Task + Device_mac | 内存中的 Task 客户端记录；不是正式设备身份凭证 |
| 旧 FL Online / Last Seen | `Device_online`、`last_request_time`；`GetAvailableClients`、`GetTaskSummary` | 布尔值由客户端声明；不复用为通用设备可信 Presence |
| Platform/Studio 设备计数 | `services/web/server/src/lib/taskActivity.js` 从 Server Manager summary 生成 `participants.registeredDevices/onlineDevices` | 旧 FL 聚合，不是账户登录设备列表 |
| Task Participation Authorized | `fl.task_participant` 的 `(taskId,userId)` 唯一索引及 `status`；owner/admin 权限另行判定 | 人/账户的 Task 权限，不等于设备注册 |
| Artifact Download Authorized | `deviceArtifacts.ctrl.js:selectedRelease` 和每次文件 GET 的权限检查 | Cookie + owner/approved participation + 当前 Published Task Release/绑定 ArtifactSet |
| ArtifactSet Published | `fl.platform_artifact_set.status`、Registry readback/文件完整性 | 用户已确认 published；不代表特定手机安装、在线或执行认证 |
| Model Installed | Android `PublishedDeviceReleaseRepository.active()`，本地指针、installed-manifest、文件大小/SHA-256 | 本地文件完整性；不是 ORT Session/Checkpoint/Tensor Roundtrip 认证 |
| Runtime Capabilities | Android API、ABI；本机 ORT environment/version、Training API 可用性观察 | 库/适配器可用性，不提升为每个模型的执行证明 |
| Runtime / Device Execution Certified | Studio provenance/Device verification 标志与相应执行证据；当前 UI 无手机认证查询契约 | 本轮不写 true，不修改已有认证/审批/Publication |
| Device Release Published | Studio 明确禁用该操作；Task Release、ArtifactSet 发表各有独立状态 | 本轮不创建或发布 Device Release，不由登录/安装推断 |
| 新 UI 最近通信 | 本机记录最近成功 Auth Check 的时间 | 是本地观察时间，明确与 Server Last Seen 区分 |

数据库对应关系来自源码模型，不是本轮 Mongo 实例记录查询；没有直接读写设备状态或伪造记录。已部署 Main/Local 版本是否另有未提供的设备 API，还需正式契约或经过授权的部署证据确认，不能从源码审计推断所有部署都相同。

## 3. 现有 API 清单

Web 路由均相对于当前 Server Profile，统一 `/fedops/api`：

| API | 用途 | 本轮处理 |
|---|---|---|
| `POST /auth/login`、`GET /auth/check`、`POST /auth/logout` | 账户 Session | P0 登录核心源码未修改；新状态观察器仅复用 Auth Check |
| `GET /tasks?scope=owned` | 当前 Android My Tasks 调用 | 原 Repository 保留 |
| `POST /tasks/id/{taskId}/participants`、`DELETE /tasks/id/{taskId}/participants/me` | 请求/离开账户参与 | 没有为设备注册而调用，也不绕过审批 |
| `GET /tasks/{title}/participants`、`PATCH /tasks/{title}/participants/{participantId}` | 管理 Task 参与者 | owner 权限，不能作为设备注册接口 |
| `GET /tasks/{title}/activity`、`GET /tasks/public/{handle}/{slug}/activity` | Task 活动和旧 FL 客户端聚合 | 不当作手机账户 Presence |
| `GET /server-control/clients/{taskId}` | Web 代理旧 Server Manager 客户端列表 | 管理路由的 Task owner/admin guard；不用于普通设备注册 |
| `GET /task-releases/tasks/{taskId}/participation-manifest` | 现有授权 Task 详情 | 保留 |
| `GET /task-releases/tasks/{taskId}/device-artifacts?platform=android` | 当前 Android 发布制品发现 | 保留，同一 Web Client/Cookie |
| `POST /task-releases/tasks/{taskId}/device-artifacts/resolve` | 对已实现能力声明做兼容解析 | 不持久注册设备；不从远程 Manifest 复制能力 |
| `GET /task-releases/tasks/{taskId}/device-artifacts/{artifactSetId}/files/{fileId}` | 正式鉴权下载 | 每次重新鉴权、校验大小/SHA |
| `GET /task-releases/tasks/{taskId}/device-delivery/v1/manifest?platform=android` | cross-runtime 源码中的版本化 Participant Delivery 契约 | 后续下载接入位置；其他审计分支未必有此路由，必须核实部署 |
| 通用 Device Registration / account-bound Device Presence | 审计源码中无可复用路由 | 本轮不探测猜测的 `/devices`，不提交注册或在线布尔值 |

旧 Server Manager 独立地址接口（不在 Web Session 业务中复用）：

- `PUT /FLSe/RegisterFLTask`：Task + Device_mac 注册/心跳。
- `GET /FLSe/info/{taskId}/{deviceMac}`：旧 FL 状态。
- `GET /FLSe/GetAvailableClients/{taskId}`、`GET /FLSe/GetTaskSummary/{taskId}`：旧客户端列表/统计。

这些调用的 Task 通常是 runtimeKey/title，不可与 Mongo Task ID、账户 ID、新安装身份互换。Web realtime SSE 自身的 heartbeat 也不是 Android Device Presence。

## 4. 本轮最小修改

既有文件，仅三处：

- `MainActivity.kt`：持有 DeviceStatusViewModel；观察现有账户状态；将 Activity 前后台变化传入状态观察器；Device Models 子树按 Server/Account scope + Task 重新创建，取消旧页面协程。
- `ui/screens/federated/DeviceModelsScreen.kt`：显示 Device Status、认证、注册不可用原因、Last Seen 不可用、最近 Auth Check、能力和模型状态；切换上下文时隔离展示；Manifest 刷新前清除旧显示。
- `federated/device/PublishedDeviceReleaseRepository.kt`：仅增加可选安装 scope，UI 安装路径为 `fedops/published-device-releases/sessions/{scopeHash}/{taskId}/…`。下载协议、权限、文件校验和原子安装不改。旧目录/文件保留；来源不明的旧 cache 不自动标成当前服务器/账户已安装。原 Runtime 的 DeviceReleaseLocator 路径不改。

新增生产代码：

- `federated/device/status/DeviceInstallationIdentity.kt`：在 Android `noBackupFilesDir/fedops-device` 持久保存一次随机安装 UUID；跨 Task、账户和连接方式不重复生成。并发文件锁；损坏身份不静默覆盖。不是认证凭证，不上传、不打印；不读取 Android ID、MAC、IMEI、健康数据。重装/清除 App 数据会形成新的安装身份；不承诺恢复已删除身份。
- `federated/device/status/DeviceStatusCoordinator.kt`：统一连接状态与请求世代隔离，拒绝旧响应/旧 401 覆盖新账户；没有注册写接口。
- `viewmodel/DeviceStatusViewModel.kt`：观察现有 Auth Gate/Server Profile，监听网络和 Activity 前后台；前台每 60 秒尝试正式 Auth Check，使用 P0 的超时策略；401 交回现有 Account Auth Check。后台取消检查，不创建持续在线承诺。
- `ui/screens/federated/DeviceStatusCard.kt`：只显示实际证据和未满足原因。

未修改 `FedOpsLoginScreen`、`FedOpsAccountViewModel`、Web Auth/Client/Server Profile、网络/TLS/USB Host 适配、DeviceCapabilities 既有声明、FL/ORT Training/Flower/Campaign/Registry/Snapshot/Publication。

## 5. 统一状态设计

七个连接状态已定义：Disconnected / Connecting / Authenticated / Registered / Online / Offline / Error。

当前无已审核 Registration/Presence 契约，生产观察器**只产生 Disconnected、Connecting、Authenticated、Error**。Registered/Online/Offline 保留给未来有服务端权威证据的 adapter，不能由网络可用、ABI、库加载或登录成功产生。

- 登录成功：现有 Auth Check 成功后，观察器开始对同一个 Web Client 检查；成功显示 Authenticated 和本地最近通信时间。
- 重复相同账户状态、Task 切换：不生成新身份，不重复发注册请求；注册请求数量始终为零，因为没有该契约。
- Server / URL / Account 切换：清空旧活跃 scope、通信时间和模型展示；取消旧请求；安装 cache 按 scopeHash 隔离。scopeHash 含 serverId、canonicalBaseUrl、accountUserId，不包含密码/Cookie。
- Logout / 401：移除 scope；过期状态交回现有 Account Auth Gate。旧账户 401 不影响新账户。
- 网络断开：Disconnected；网络可用性不是 Online。网络恢复/回到前台后重新 Auth Check。服务器不可用、TLS、超时：Error，保留明确标注为历史观察的最近成功时间。
- App 后台：Disconnected，停止有效网络检查，不称服务端 Offline，也不承诺后台在线；60 秒 timer 在后台只检查本地门禁，不发网络请求。
- Local Wi-Fi、Main HTTPS、Debug USB：全部复用 `FedOpsWebClientProvider.apiClient` 和同一状态逻辑；P1 业务无 USB 分支。Debug USB 仍由 P0 `-PfedopsDebugUsb=true` 显式开启。
- Local/USB URL 不同，展示/cache scope 彼此隔离，但安装身份 UUID 相同。未来注册必须使用服务端稳定 serverInstanceId 识别同一 Backend 的不同入口，不能仅凭 IP 或用户填写的名字合并身份。

## 6. 隔离候选契约：未实现、未部署

见 `docs/candidates/device-registration-v1.openapi.yaml`，已通过 YAML 语法读取，未加入 Android 路由选择或任何 Backend 服务。候选路径不是现有 API，不得据此声称注册已完成。

候选最小设计：

1. 显式、鉴权的版本能力发现，返回服务端稳定 serverInstanceId。
2. 当前账户/安装/服务端/公钥绑定的短期一次性 challenge。
3. 查询当前账户的安装注册；首次使用通过幂等 PUT 注册，唯一键为 `(serverInstanceId, authenticatedAccountId, installationId)`，重复请求复用 server deviceId；Task 不参与注册唯一键。
4. 账户来自既有 Session，Android Keystore 公钥及签名证明安装密钥持有。知道 UUID/Android ID 不能接管记录；已有 key 不接受无授权覆盖；注册权限不足返回 403。
5. 仅声明 Android API、ABI、ORT 版本和适配器/API 可用性；没有 Serial/MAC/健康数据；声明不提升为执行认证。
6. Presence 是独立、可选提案：服务器记录接收时间、签发有期限租约并判断状态；Logout/会话撤销使相应租约失效。没有租约 API 时保持本轮的 Authenticated/最近通信展示。

后续必须先审核契约、实现账户/安装密钥绑定、幂等并发、多设备隔离、403、重放、注销和租约过期测试，再由人工确认 Backend 部署。不能部署到 Main 后再验证安全条件。本轮没有请求部署或更改 Mongo。

## 7. 构建与测试证据

使用现有 Windows JBR 21.0.11、Android SDK、Gradle Wrapper 构建原 SBA `app`，applicationId `com.example.llamacppondevice`。

```powershell
$env:JAVA_HOME = 'C:\Users\49080\.jdks\jbr-21.0.11'
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest --console=plain
```

最终日志：`p1-gradle-verification.log`，**BUILD SUCCESSFUL in 20s**。

- 66 Kotlin/JVM tests：0 failures，0 errors，0 skipped。
- 新增 15 个 JVM 测试：身份持久化/并发/损坏保护、多安装独立身份；Local/Main/USB 共用观察协议；重复状态去重；账户/Server/URL scope 隔离；断网恢复/前后台；Cookie 401；403/404/500、超时/TLS 失败；Logout、旧响应和旧 401 隔离；两设备观察器隔离。
- 新增 2 个 Instrumentation 测试已编译：认证 UI 不冒充 Registered/Online/Certified、真实 Android no-backup 安装身份重读。**未执行**，不能当作真机 PASS。
- 原 51 个测试同时通过，包含已有 HTTP socket、Cookie 隔离、TLS 拒绝、登录后 Auth Check 等回归；这些不是正式账户或真实设备注册测试。
- 当前 Debug BuildConfig `FEDOPS_DEBUG_USB=false`，交付的是正常 Main/local APK。
- 初次编译发现 ORT `getVersion` 为实例方法，已按缓存的 ORT 1.19.2 sources 修正为本机 environment 观察；不改依赖或训练实现。

## 8. 本轮真实环境观察与尚未满足的验收

- 用户已确认此前 **Local Wi-Fi 无 USB 登录成功**，本轮保留该既有结果。
- 本轮两次 Windows `adb devices -l` 和一次 `adb mdns services` 均未发现设备。没有安装覆盖现有手机 App、操作账号或读取其 Cookie/健康数据。
- 当前 Windows WLAN 仍为 `192.168.31.176`。本轮对 `http://192.168.31.176:30081/fedops/api/auth/check` 的 Windows 只读探测返回空响应（curl HTTP 000）。这是本轮时点可达性观察，不能替代或否定用户此前成功的手机登录；未自动修改 Gateway、端口或防火墙。
- Main HTTPS `/fedops/api/auth/check` 本轮未登录检查返回 401，使用正常 TLS 验证；不是 Main 登录、设备注册或 Online PASS。
- 没有通过有身份的 Main/Local Session 核实服务端实际设备记录；没有 Debug USB 真机/ADB Reverse 验证。

| 验收项 | 结果 |
|---|---|
| 新 APK Local 真机设备查询/注册/同步 | 未执行；没有 ADB 设备，且缺已审核正式注册 API |
| Main 真机注册、账户/服务器隔离 | 未执行；不能用 Profile 单测代替 |
| Debug USB 真机应急 | 未执行；共用业务逻辑已有单测，不是实机证据 |
| 真机断网恢复、后台、Cookie 失效、Task/Account 切换 | 测试代码覆盖观察器；新 APK 真机未执行 |
| 重复注册、多台手机注册、注册权限 403 | 缺正式 API，不做伪造请求；仅验证本地身份/状态隔离，Backend 候选仍待实现测试 |
| Server Device Online / Certified | 未通过，也没有将状态设置为通过 |

可继续真机验收的条件：可见并授权的 ADB/无线 ADB 设备、正常的当前 Local Gateway、由用户在设备上保留或重新建立真实账户 Session；正式 Device Registration/Presence 契约需要先审定并人工部署。随后应分别验证真实服务端记录、去重、多设备、账户/Server 切换、403、Logout/租约过期；不得仅核对 App 文案。

## 9. 后续 Participant Delivery 接入位置

优先复用 `PublishedDeviceReleaseRepository` 与 `FedOpsWebClientProvider.apiClient`。版本化 Manifest 的现有 cross-runtime 契约位于 Platform `contracts/platform-artifacts/device-delivery-v1.md`，Android 接入点是 Repository 的发现/解析方法，不是登录模块、旧 FL RegisterFLTask 或新设备状态观察器。

必须核实具体部署和 ArtifactSet schema/kind：审计的 legacy `deviceArtifacts.ctrl.js:selectedArtifact` 仍查询 Ready set，版本化 builder 也有 Snapshot-v2/schema/runtime 的门禁；用户新 Published ORT Training ArtifactSet 不可仅凭 published 标志就推断当前 legacy Android Manifest/模型 Runtime 已兼容。此问题与注册、Presence、执行认证独立，本轮不修改发表/绑定/下载协议来绕过门禁。

继续保持 TaskId + ReleaseId + ModelVersionId + ArtifactSetId + Manifest SHA 的完整匹配、当前账户参与授权、每文件重新鉴权、相对当前 Profile 的 URL、文件大小/SHA 校验和原子安装。运行认证必须另有 ABI/ORT Session/Checkpoint/Tensor Roundtrip 等实际执行证据。

## 10. 交付产物

- `app/build/outputs/apk/debug/app-debug.apk`：208,987,176 bytes
  - SHA-256：`7895e97dc951d21b11c2262fd5af25b7b1fcdc5c49f53164201a351e64edcfaf`

- `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`：2,209,153 bytes
  - SHA-256：`d982d7b86c0793055b77610ec4602c81e752cd2a7e8cb9ae267bd6b3859a9706`

新增测试源码分别位于 `app/src/test/java/com/example/llamacppondevice/federated/device/status/` 和 `app/src/androidTest/java/com/example/llamacppondevice/federated/device/status/`。所有本轮生产代码、候选契约和报告均在 SBA 工作区内；外部工程仅只读审计。
