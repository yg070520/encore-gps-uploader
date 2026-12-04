# CarTracker 验证版

用来验证车机上的: 开机自启、前台服务保活、休眠唤醒、GPS 更新频率、高德广播内容。
GPS 数据同时通过 UDP 组播和 MQTT 上报，并写入本地日志。

## 数据上报
- UDP 组播: `239.1.1.1:5007`
- MQTT: `tcp://i.jatus.top:7904`，主题 `gpscsv`
- MQTT 车况: 同一连接，主题 `carinfo`，每 5 秒一条 JSON（见下）
- MQTT 和 UDP 使用完全相同的 GPS 文本内容
- MQTT 用户名和密码由 GitHub Actions Secrets `MQTT_USERNAME`、`MQTT_PASSWORD` 注入，不写入仓库

## 车况上报（carinfo）

接收 CarProbe 广播 `com.carprobe.CAN_DATA`，缓存后每 5 秒发一次：

```json
{"ts":1764732000000,"oilAge":19,"voltage":12.0,"fuel":16,"waterTemp":22,"range":0,"mcuBattery":11.64,"ageSec":1,"stale":false}
```

| 字段 | 含义 |
| --- | --- |
| `oilAge` | 机油寿命 %（CAN `0x4A/04` 的 b[4]） |
| `voltage` | 电压 V（b[6..7] × 0.1） |
| `fuel` | 剩余油量 L（b[5]） |
| `waterTemp` | 水温 ℃（b[3] - 40） |
| `range` | 续航 km（`0x4A/02`） |
| `mcuBattery` | 车机 MCU 自己测的电压，仅作参考 |
| `ageSec` / `stale` | 距上次收到车况的秒数；超过 30 秒标记 `stale=true` |

主题可用 `MQTT_CARINFO_TOPIC` 覆盖，默认 `carinfo`。
数据来源是 CarProbe 的 Frida 脚本，需保证 CarProbe 的采集脚本在运行。
## 构建
推到 GitHub,Actions 里 "Build APK" 跑完后在 Artifacts 下载 `CarTracker-debug`,装到车机。

## 版本号与应用内升级
- 版本名由 CI 从标签生成: 推 `v0.3` 这样的标签 → `versionName=v0.3`;推 main 分支 → `versionName=main-<sha>`
- `versionCode` 统一用构建日期(如 `26120400`),保证新构建总能覆盖旧版本安装
- 每次发布用固定签名密钥(`KEYSTORE_BASE64`/`STORE_PASSWORD`/`KEY_ALIAS`/`KEY_PASSWORD` Secrets),
  否则签名变化会导致无法覆盖安装
- 打 tag 会自动创建 GitHub Release,附件名 `cartracker-<tag>.apk`
- App 启动时请求 `https://api.github.com/repos/yg070520/encore-gps-uploader/releases/latest`,
  标签版本比当前 `versionName` 大就弹升级提示;点「立即更新」在应用内下载并直接拉起安装器
- 升级判断会读 Release 里的第一个 `.apk` 附件,所以附件名不影响升级

## 日志位置
`/sdcard/Android/data/com.example.cartracker/files/`
- `events.log`  事件: PROCESS_START / BOOT_RECEIVER / SERVICE_* / WATCHDOG / BCAST / AMAP / HEARTBEAT / GPS
- `gps.csv`     轨迹: 含 fix 间隔 dt_ms、卫星数、是否 mock

events.log 每行方括号里:
- `pid`    进程号,变了说明进程重建过
- `up`     开机以来秒数(含休眠),归零 = 真正重启
- `awake`  不含休眠的秒数,`up - awake` ≈ 休眠时长

## 建议测试顺序
1. 打开 app,授予定位权限,点"电池白名单"并在车机系统设置里允许自启动/后台运行。
2. 在开阔处看 HEARTBEAT 的 fixes_last_min,正常约 60,即 1Hz。
3. 熄火 → 等 10 分钟 → 点火。看: up 是否归零、有无 BOOT_RECEIVER、PID 是否变化、HEARTBEAT 中间断了多久、点火后多久恢复 fix。
4. 熄火 8 小时后再点火,重复上面的观察。
5. 点火/熄火时留意 BCAST 行,里面出现的 ACC 类 action 就是你车机真实的 action,可以写进正式版。
6. 开高德导航,看有没有 AMAP 行,以及 extras 里有哪些字段。

## v0.2 新增: 验证"进程被杀后能不能自己起来"
- 新增 `amap.log`: 高德广播完整内容(按 KEY_TYPE 每类 5 秒一条,不截断)。
- 每次 SERVICE_START 带 reason: button / activity / permission / boot:* / watchdog / trigger:* / STICKY-RESTART(null intent)。
- Manifest 静态触发器 TriggerReceiver: CONNECTIVITY_CHANGE、POWER_CONNECTED/DISCONNECTED、USER_PRESENT、TIME_SET、猜测的 ACC 广播。
  (targetSdk 降到 23 才能静态收到这些隐式广播,属实验设置。)
- Watchdog 改为每 60 秒一次的**非唤醒**闹钟,休眠中不唤醒车机,醒来后补发;日志里的 late 是迟到秒数。
- HEARTBEAT 增加 amap_msgs;检测到休眠会记一行 SLEPT。

### 关键测试(全程不要碰 app)
1. 打开 app 一次,确认服务在跑,然后退到桌面(不要划掉)。
2. 熄火,等 5 分钟以上,再点火。**不要打开 app**。
3. 点火后等 3 分钟,取日志。看 events.log 里 PROCESS_START 之后的第一批行:
   - `TRIGGER action=...`            → 该广播能拉起进程
   - `WATCHDOG fired late=...`      → 闹钟能拉起进程
   - `SERVICE_START reason=STICKY-RESTART` → 系统按 START_STICKY 重启
   - `BOOT_RECEIVER`                → 车机其实是冷启动
   - 什么都没有                      → 进程被清理后没有任何路径能自启(多半是被 force-stop 或自启动被拦)
