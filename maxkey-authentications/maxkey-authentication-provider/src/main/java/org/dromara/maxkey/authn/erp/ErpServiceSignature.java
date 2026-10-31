package org.dromara.maxkey.authn.erp;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** ERP 内部接口的请求完整性校验；密钥不参与任何诊断输出。 */
public final class ErpServiceSignature {
    /** 工具类不允许创建实例。 */
    private ErpServiceSignature() { }

    /**
     * 对固定编码的文本生成 HMAC-SHA256。
     * @param secret 独立服务密钥。
     * @param value 时间戳、随机数和原始请求体构成的文本。
     * @return 小写十六进制签名。
     */
    public static String sign(String secret, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException ex) { throw new IllegalStateException("HMAC unavailable", ex); }
    }
}
