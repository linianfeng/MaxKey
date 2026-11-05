package org.dromara.maxkey.persistence.service;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.dromara.maxkey.entity.PasswordState;
/** 浏览器与 ERP 桥接共享的密码状态规则，展示天数不参与授权。 */
public final class PasswordStateEvaluator {
    private PasswordStateEvaluator() { }
    /**
     * 以精确时刻评估密码，不在迁移、登录或重试时刷新时间。
     * @param expirationDays 周期天数，0 表示关闭周期。
     * @param changedAt 已核实的改密 UTC 时刻。
     * @param timeKnown 是否已核实时间来源。
     * @param setType 现有 MaxKey 强制改密标记，0 为正常。
     * @param now 本次判定 UTC 时刻。
     * @return 结构化限制状态。
     */
    public static PasswordState evaluate(int expirationDays, Instant changedAt, boolean timeKnown, int setType, Instant now) {
        if (expirationDays < 0 || now == null) throw new IllegalArgumentException("无效密码策略");
        Instant expires = changedAt == null || expirationDays == 0 ? null : changedAt.plus(expirationDays, ChronoUnit.DAYS);
        String state = setType == 2 ? "RESET_CHANGE_REQUIRED" : setType != 0 ? "INITIAL_CHANGE_REQUIRED"
                : !timeKnown || changedAt == null ? "TIME_UNKNOWN"
                : expires != null && !now.isBefore(expires) ? "EXPIRED" : "NORMAL";
        return new PasswordState(state, timeKnown ? changedAt : null, expires, timeKnown,expirationDays,"password-state-v2-days-"+expirationDays,state);
    }
}
