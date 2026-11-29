package org.dromara.maxkey.web.apis.identity.rest.directory;

/**
 * 用户的行政组织任职，不能解释为业务授权。
 * @param organizationId 永久组织标识
 * @param primary 是否主任职
 */
public record DirectoryMembership(String organizationId, boolean primary) { }
