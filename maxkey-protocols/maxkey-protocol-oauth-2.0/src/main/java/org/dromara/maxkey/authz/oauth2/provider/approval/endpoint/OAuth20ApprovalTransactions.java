package org.dromara.maxkey.authz.oauth2.provider.approval.endpoint;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

import org.dromara.maxkey.authz.oauth2.provider.AuthorizationRequest;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.dromara.maxkey.persistence.cache.MomentaryService;
import org.springframework.stereotype.Component;

/**
 * 管理短期授权事务。应用授权属于原登录会话，企微重登只能在同一浏览器、
 * 同一机构和同一用户下重新发起授权。
 */
@Component
public class OAuth20ApprovalTransactions {
    /** 在同一个 Servlet 请求内将票据交给确认页。 */
    public static final String REQUEST_ATTRIBUTE = "maxkey.oauth20.approvalTicket";
    /** 事务过期、已消费或不属于当前会话时的统一提示。 */
    public static final String EXPIRED_MESSAGE = "授权请求已失效，请返回应用重新发起登录。";
    private static final String CACHE_NAME = "oauth20ApprovalTransaction";

    private final MomentaryService cache;

    /** 使用现有短期缓存保存授权事务。 */
    public OAuth20ApprovalTransactions(MomentaryService cache) {
        this.cache = cache;
    }

    /** 保存已经通过客户端、回调地址和权限范围校验的请求。 */
    public String create(AuthorizationRequest request, UserInfo user, String browserSession, String authorizeUrl) {
        String ticket = UUID.randomUUID().toString();
        cache.put(ticket, CACHE_NAME, new Transaction(
                request, user.getId(), user.getInstId(), user.getSessionId(), browserSession, authorizeUrl));
        return ticket;
    }

    /** 读取仍属于当前会话和浏览器的授权详情。 */
    public AuthorizationRequest get(String ticket, UserInfo user, String browserSession) {
        Transaction transaction = find(ticket, user, browserSession);
        return transaction != null && transaction.sessionId().equals(user.getSessionId())
                ? transaction.request() : null;
    }

    /** 仅让当前会话消费自己的事务，避免重试和并发提交重复签发授权码。 */
    public AuthorizationRequest submit(String ticket, UserInfo user, String browserSession) {
        return get(ticket, user, browserSession) == null
                ? null : requestOf((Transaction) cache.remove(ticket, CACHE_NAME));
    }

    /** 同一浏览器的同一用户重登后，消费旧事务并返回原始授权入口重新校验。 */
    public String resume(String ticket, UserInfo user, String browserSession) {
        Transaction transaction = find(ticket, user, browserSession);
        if (transaction == null || transaction.sessionId().equals(user.getSessionId())) {
            return null;
        }
        Transaction consumed = (Transaction) cache.remove(ticket, CACHE_NAME);
        return consumed == null ? null : consumed.authorizeUrl();
    }

    private Transaction find(String ticket, UserInfo user, String browserSession) {
        if (ticket == null || ticket.length() != 36 || user == null || user.getId() == null
                || user.getSessionId() == null || browserSession == null) {
            return null;
        }
        Transaction transaction = (Transaction) cache.get(ticket, CACHE_NAME);
        return transaction != null && transaction.userId().equals(user.getId())
                && Objects.equals(transaction.instId(), user.getInstId())
                && transaction.browserSession().equals(browserSession) ? transaction : null;
    }

    private static AuthorizationRequest requestOf(Transaction transaction) {
        return transaction == null ? null : transaction.request();
    }

    private record Transaction(AuthorizationRequest request, String userId, String instId,
            String sessionId, String browserSession, String authorizeUrl) implements Serializable {
        private static final long serialVersionUID = 1L;
    }
}
