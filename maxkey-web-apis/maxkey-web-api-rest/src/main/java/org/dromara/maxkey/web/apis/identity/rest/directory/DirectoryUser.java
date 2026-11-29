package org.dromara.maxkey.web.apis.identity.rest.directory;

import java.util.List;

/**
 * 用户目录白名单；严禁增加密码、可逆凭据、MFA 或管理员授权字段。
 * @param id 永久用户标识
 * @param instId 来源机构
 * @param username 登录账号
 * @param displayName 姓名
 * @param mobile 手机
 * @param email 邮箱
 * @param employeeNumber 工号
 * @param status 账号状态
 * @param userState 人员状态
 * @param modifiedDate UTC 修改时间
 * @param organizations 完整主任职及兼职，空数组表示已确认无任职
 */
public record DirectoryUser(String id, String instId, String username, String displayName, String mobile,
        String email, String employeeNumber, Integer status, String userState, String modifiedDate,
        List<DirectoryMembership> organizations) { }
