package io.github.escosis.hwtfaceswap.protocol;

/**
 * 传输层失败后的有界恢复节奏。数值不是自创的，而是照抄腕连
 * {@code com.watch.assistant.bridge.w0.l0(String,u0)} 的恢复调度：
 *
 * <pre>
 *   attempts+=1;
 *   if(!reconnected && attempts==1) postDelayed(恢复, 800ms);   // "Watch service busy. Retrying..."
 *   else if(!reconnected && attempts==2) postDelayed(恢复, 1200ms); // "Watch service busy. Reconnecting..."
 *   else 终止："Watch service rejected the operation after reconnect (100004)."
 * </pre>
 *
 * 也就是说原厂只给两次机会：第一次 800 ms、第二次 1200 ms，第三次直接放弃并明确报错，
 * 绝不会无限重连。本类保持同样的次数与间隔。
 *
 * 与腕连的唯一映射差异：腕连第一次是"同一会话内重试"，因为他们面对的是 100004（服务忙，
 * 链路仍在）；我们面对的是 RFCOMM 读失败（链路已断，同会话重试无意义），所以两次机会
 * 都落到"重建通道"上，次数和间隔仍与腕连一致。
 *
 * 纯策略：不引用 Android，不发送任何报文。
 */
public final class ConnectionRecovery {
    /** 与腕连 attempts==1 的 postDelayed 相同。 */
    public static final long FIRST_DELAY_MS = 800L;
    /** 与腕连 attempts==2 的 postDelayed 相同。 */
    public static final long SECOND_DELAY_MS = 1200L;
    /** 腕连第三次不再调度，直接报"after reconnect"失败；我们也只给两次。 */
    public static final int MAX_ATTEMPTS = 2;

    private ConnectionRecovery() {}

    /** attempt 从 1 开始；越界钳到最后一档，绝不返回 0 造成忙等。 */
    public static long delayMs(int attempt) {
        if (attempt <= 1) return FIRST_DELAY_MS;
        return SECOND_DELAY_MS;
    }

    public static int maxAttempts() { return MAX_ATTEMPTS; }

    /** 是否值得自动重建：仅传输/超时层失败，且这些失败重试不会改变设备侧的安全状态。 */
    public static boolean retryable(String code) {
        if (code == null) return false;
        String c = code.trim();
        if (c.isEmpty()) return false;
        if (c.startsWith("BLUETOOTH_PERMISSION_REQUIRED")) return false;
        if (c.startsWith("BLUETOOTH_DISABLED")) return false;
        if (c.startsWith("DEVICE_ADDRESS_INVALID")) return false;
        if (c.startsWith("HUAWEI_INTERNAL_ID_")) return false;
        if (c.startsWith("SYSTEM_PAIRING_REJECTED")) return false;
        if (c.startsWith("SYSTEM_PAIRING_NOT_STARTED")) return false;
        if (c.startsWith("ISO_PEER_ERROR")) return false;
        if (c.startsWith("PEER_REJECTED")) return false;
        // 不确定的文件结果必须由用户重新核对，不能靠自动重建把它变成"看起来成功"。
        if (c.startsWith("WATCHFACE_OPERATION_UNCERTAIN_RECONNECT")) return false;
        if (c.startsWith("RECONNECT_AFTER_UNCERTAIN_FILE_RESULT")) return false;
        if (c.startsWith("RFCOMM_")) return true;
        if (c.startsWith("CONNECTION_STAGE_TIMEOUT_LEGACY_GATT_")) return false;
        if (c.startsWith("CONNECTION_STAGE_TIMEOUT_")) return true;
        return false;
    }

    /** 把原始失败串归一成稳定原因，便于日志统计与界面文案。 */
    public static String cause(String code) {
        if (code == null) return "UNKNOWN";
        String c = code.trim();
        if (c.startsWith("RFCOMM_READ_FAILED")) return "LINK_READ_FAILED";
        if (c.startsWith("RFCOMM_EOF")) return "LINK_STREAM_ENDED";
        if (c.startsWith("RFCOMM_WRITE_FAILED")) return "LINK_WRITE_FAILED";
        if (c.startsWith("RFCOMM_CONNECT_FAILED")) return "LINK_OPEN_FAILED";
        if (c.startsWith("CONNECTION_STAGE_TIMEOUT_")) return "STAGE_TIMEOUT";
        if (c.startsWith("BLUETOOTH_DISABLED")) return "BLUETOOTH_DISABLED";
        if (c.startsWith("BLUETOOTH_PERMISSION_REQUIRED")) return "PERMISSION_REQUIRED";
        if (c.startsWith("SYSTEM_PAIRING_REJECTED")) return "PAIRING_REJECTED";
        return "OTHER";
    }

    /** 界面上直接可读的失败说明；不承诺任何未经验证的设备行为。 */
    public static String describe(String code) {
        String c = code == null ? "" : code.trim();
        String cause = cause(c);
        if (c.equals("GATT_TIMEOUT_CONNECT")) return "BLE 连接未在 20 秒内建立。请确认手表可连接，并退出其他占用连接的应用。";
        if (c.equals("GATT_TIMEOUT_SERVICES")) return "BLE 已连接，但未收到服务发现结果。请保存日志后重试。";
        if (c.equals("GATT_TIMEOUT_CCCD")) return "BLE 服务已找到，但未收到通知订阅确认。尚未开始手表认证，请保存日志。";
        if (c.equals("GATT_CONNECTION_CLOSED")) return "BLE 连接被关闭或系统返回连接错误。具体状态码见诊断日志。";
        if ("LINK_READ_FAILED".equals(cause) || "LINK_STREAM_ENDED".equals(cause))
            return "通讯通道读取中断或数据流结束，具体原因尚未确认。符合条件时最多自动恢复两次；若仍失败，请保存日志后再连接。";
        if ("LINK_OPEN_FAILED".equals(cause))
            return "通讯通道未能建立，不能据此判断手表主动拒绝。符合条件时按800/1200毫秒最多恢复两次；仍失败请保留日志。";
        if ("LINK_WRITE_FAILED".equals(cause))
            return "写入通讯通道失败，具体原因尚未确认。符合条件时可有界恢复；请核对日志与当前连接状态。";
        if (c.startsWith("CONNECTION_STAGE_TIMEOUT_LEGACY_GATT_"))
            return "旧式 BLE 认证或绑定查询未在期限内收到回复。未更改配对或绑定，请保存连接日志。";
        if ("STAGE_TIMEOUT".equals(cause))
            return "当前阶段未在期限内完成，腕镜已中止本次会话。请保存日志，核对停在哪个阶段。";
        if ("BLUETOOTH_DISABLED".equals(cause)) return "手机蓝牙已关闭，请打开蓝牙后重连。";
        if ("PERMISSION_REQUIRED".equals(cause)) return "缺少附近设备权限，无法建立通讯通道。";
        if ("PAIRING_REJECTED".equals(cause)) return "系统配对被拒绝或取消，请在手机和手表上重新配对。";
        if (c.startsWith("WATCHFACE_OPERATION_UNCERTAIN_RECONNECT"))
            return "上一次表盘操作的结果无法确认，请重新连接后先刷新列表再操作。";
        if (c.equals("LIST_QUERY_TIMEOUT"))
            return "未收到本次表盘列表回复。请重新连接后刷新；这不表示手表没有表盘。";
        if (c.equals("LEGACY_GATT_LINK_UNSUPPORTED"))
            return "已通过 BLE 收到链路参数，但该旧式认证参数组合尚未支持。请保存连接日志，不需要重新配对经典蓝牙。";
        if (c.startsWith("LEGACY_GATT_VERSION_UNSUPPORTED_"))
            return "手表报告的旧式 BLE 认证版本尚未支持（" + c.substring("LEGACY_GATT_VERSION_UNSUPPORTED_".length()) + "）。";
        if (c.equals("LEGACY_GATT_AUTH_REJECTED") || c.startsWith("LEGACY_GATT_PROOF_"))
            return "未能验证旧式 BLE 的手表应答。腕镜已停止连接，没有更改配对或绑定。";
        if (c.equals("LEGACY_GATT_BIND_REQUIRED"))
            return "手表报告需要建立协议绑定，腕镜将尝试写入绑定密钥；若手表弹窗，请确认后稍候。";
        if (c.equals("LEGACY_GATT_BIND_RESUME_UNVERIFIED"))
            return "手表报告存在可接续的协议绑定，腕镜将尝试重新写入绑定密钥；若手表弹窗，请确认后稍候。";
        if (c.equals("LEGACY_GATT_BIND_OWNER_UNCONFIRMED"))
            return "手表未确认已有绑定归属，腕镜将按需要写入绑定密钥；若手表弹窗，请确认后稍候。";
        if (c.equals("LEGACY_GATT_BIND_WRITE_REJECTED"))
            return "手表拒绝了旧式 BLE 绑定密钥写入。请确认手表弹窗中选择了接受，并保存日志后重试。";
        if (c.equals("LEGACY_GATT_BIND_KEY_NOT_STORED"))
            return "绑定密钥未能保存到本机，连接已停止，请重试。";
        if (c.equals("LEGACY_GATT_BIND_REJECTED") || c.equals("LEGACY_GATT_BIND_REPLY_INVALID"))
            return "已验证手表应答，但未能读取有效的旧式 BLE 绑定状态。未更改绑定，请保存连接日志。";
        if (c.equals("LEGACY_GATT_APP_ENVELOPE_UNSUPPORTED"))
            return "手表使用了尚未确认的旧式 BLE 应用封装。腕镜未切换认证或降低校验。";
        if (c.startsWith("LEGACY_BR_SECURE_BOND_REQUIRED"))
            return "此旧式连接需要已完成系统配对的安全经典蓝牙通道。请先确认蓝牙配对。";
        if (c.startsWith("LEGACY_NORMAL_AUTH_UNSUPPORTED") || c.startsWith("LEGACY_BR_LINK_UNSUPPORTED"))
            return "手表报告的旧式链路参数不在当前支持范围内。腕镜未尝试其他认证方式。";
        if (c.startsWith("LEGACY_BR_VERSION_UNSUPPORTED_"))
            return "手表报告的旧式认证版本尚不支持（" + c.substring("LEGACY_BR_VERSION_UNSUPPORTED_".length()) + "）。";
        if (c.startsWith("LEGACY_BR_STATUS_"))
            return "手表未返回受支持的旧式连接状态，认证没有开始。请保存连接日志。";
        if (c.startsWith("LEGACY_BR_AUTH_REJECTED") || c.startsWith("LEGACY_BR_PROOF_"))
            return "手表拒绝了旧式认证，或认证证明无法验证。腕镜已停止连接，没有更改配对。";
        if (c.startsWith("LEGACY_BR_APP_ENVELOPE_UNSUPPORTED"))
            return "手表使用了当前不支持的旧式应用加密封装。腕镜没有切换封装或重试操作。";
        if (c.startsWith("AUTH_TYPE_UNSUPPORTED"))
            return "该手表选择的认证类型不受支持，连接已在认证阶段停止。";
        return c.isEmpty() ? "连接未完成" : "连接未完成：" + c;
    }
}