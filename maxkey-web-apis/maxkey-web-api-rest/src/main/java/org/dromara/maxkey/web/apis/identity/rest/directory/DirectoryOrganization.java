package org.dromara.maxkey.web.apis.identity.rest.directory;

/**
 * 外部目录组织白名单，不暴露地址等与同步无关的资料。
 * @param id 永久组织标识
 * @param instId 来源机构
 * @param parentId 父组织标识
 * @param orgCode 组织编码
 * @param orgName 组织名称
 * @param sortIndex 排序
 * @param status 来源状态，空值保留未知语义
 */
public record DirectoryOrganization(String id, String instId, String parentId, String orgCode,
        String orgName, long sortIndex, Integer status) { }
