package org.dromara.maxkey.entity;
import java.time.Instant;
/**
 * 不依赖浏览器会话的密码状态，只承载元数据。
 * @param state NORMAL、EXPIRED 或必须改密的明确原因。
 * @param passwordChangedAtUtc 已核实的真实改密时刻，未知为 null。
 * @param expiresAtUtc 到期时刻；关闭周期时为 null。
 * @param timeKnown 时间是否可核实。
 * @param expirationDays 权威密码周期天数。
 * @param policyVersion 本状态规则与周期的版本。
 * @param reason 限制原因码。
 */
public record PasswordState(String state, @com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) Instant passwordChangedAtUtc, @com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) Instant expiresAtUtc, boolean timeKnown, int expirationDays, String policyVersion, String reason) {
    /** 原操作回执只有改密时刻，不携带登录授权。 */
    public PasswordState(String state,Instant changed,Instant expires,boolean known) {this(state,changed,expires,known,0,"receipt-v2",state);}
    /** 只有普通状态允许创建业务会话。 */
    public boolean requiresChange() { return !"NORMAL".equals(state); }
}
