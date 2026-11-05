package org.dromara.maxkey.authn.erp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** 只验证 ERP 已有密码格式；新密码始终由 MaxKey 生成 BCrypt。 */
public final class ErpPasswordVerifier {
    private static final BCryptPasswordEncoder BCRYPT = new BCryptPasswordEncoder(11);

    /** 工具类不允许创建实例。 */
    private ErpPasswordVerifier() { }

    /**
     * 校验普通用户密码，保留历史摘要的大小写比较语义，不接受超级密码。
     * @param password 用户本次输入的原始密码，保留首尾空格。
     * @param stored ERP 存储的验证哈希。
     * @return 支持的格式且凭据匹配时返回 true。
     */
    public static boolean matches(String password, String stored) {
        if (password == null || stored == null || password.isEmpty()) return false;
        if (stored.matches("\\$2[aby]\\$[0-9]{2}\\$[./A-Za-z0-9]{53}")) {
            int cost = Integer.parseInt(stored.substring(4, 6));
            // 损坏或异常成本的旧哈希不能耗尽认证线程。
            return cost >= 4 && cost <= 16 && BCRYPT.matches(password, stored);
        }
        byte[] input = password.getBytes(StandardCharsets.UTF_8);
        if (stored.matches("[0-9a-fA-F]{32}")) {
            return equalIgnoringCase(stored, HexFormat.of().formatHex(digest("MD5", input)));
        }
        if (stored.matches("[A-Za-z0-9+/]{27}=")) {
            return equalIgnoringCase(stored,
                    Base64.getEncoder().encodeToString(digest("SHA-1", digest("SHA-256", input))));
        }
        return false;
    }

    /** 检查来源历史格式是否可验证；未知格式必须阻止该批次而非默默跳过历史。 */
    public static boolean supports(String stored) {
        if(stored==null)return false;
        if(stored.matches("[0-9a-fA-F]{32}") || stored.matches("[A-Za-z0-9+/]{27}="))return true;
        if(!stored.matches("\\$2[aby]\\$[0-9]{2}\\$[./A-Za-z0-9]{53}"))return false;
        int cost=Integer.parseInt(stored.substring(4,6));return cost>=4 && cost<=16;
    }

    /** 使用固定长度字节比较，兼容 ERP 原有 OrdinalIgnoreCase 比较。 */
    private static boolean equalIgnoringCase(String a, String b) {
        return MessageDigest.isEqual(a.toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII),
                b.toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    /** 计算协议固定的摘要；算法缺失属于运行环境错误。 */
    private static byte[] digest(String algorithm, byte[] value) {
        try { return MessageDigest.getInstance(algorithm).digest(value); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("Missing digest algorithm", ex); }
    }
}
