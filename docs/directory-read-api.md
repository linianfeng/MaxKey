# 只读用户与组织目录接口

基线为 MaxKey 4.2.0，供平台从 MaxKey 单向拉取目录。现有用户、组织 REST API 保持原有契约。

## 部署和认证

发布 `maxkey-web-api-rest` 和 `maxkey-web-openapi` 宿主。宿主仅将下述两个端点交给 DirectoryController 的独立鉴权，其他 `/api/**` 继续经过原 RestApiPermissionAdapter。不得仅复制 REST jar 而遗漏路由注册改动。

创建独立启用应用：`status=1`、`openapiRight=read`、`instId` 为获准机构。使用 HTTPS Basic，用户名为应用 ID，密码为应用秘密；秘密可含冒号，应用 ID 不可含冒号。接口每次实时读取应用，不使用授权缓存；撤销只读权限、变更秘密或停用立即影响下次读取。无需浏览器管理会话，也不支持通过 Bearer Token 切换机构。

- `GET {OpenAPI基地址}/api/idm/Directory/Organizations/.search`
- `GET {OpenAPI基地址}/api/idm/Directory/Users/.search`

两者参数为 `instId`（必填）、`pageNumber`（从 1 开始，默认 1）、`pageSize`（1–500，默认 200）。请求机构必须严格等于应用机构；查询所有来源表都包含机构条件。

非法分页返回 HTTP 400；缺失/非法 Basic 返回 401；应用、秘密、状态、只读权限或机构不匹配返回 403。不会转发到 HTML 登录页。

## 分页和字段

沿用 `Message.ok` 包装，数据层契约版本为 1：

```json
{
  "code": 0,
  "data": {
    "schemaVersion": 1,
    "page": 1,
    "records": 1,
    "totalPage": 1,
    "rows": [{
      "id": "permanent-user-id",
      "instId": "institution-id",
      "username": "alice",
      "displayName": "示例人员",
      "mobile": null,
      "email": null,
      "employeeNumber": "E001",
      "status": 1,
      "userState": "RESIDENT",
      "modifiedDate": "2026-11-29T00:00:00Z",
      "organizations": [
        { "organizationId": "main-department-id", "primary": true },
        { "organizationId": "adjunct-department-id", "primary": false }
      ]
    }]
  }
}
```

组织行字段：`id`、`instId`、`parentId`、`orgCode`、`orgName`、`sortIndex`、`status`。用户字段如上，不含密码、密码散列、MFA、角色或权限。

主任职来自 `mxk_userinfo.departmentid`；兼职来自 `mxk_userinfo_adjunct`，一次批量查询本页用户。`organizations=[]` 表示确认无任职；字段缺失意味着契约不兼容。主次标记必须为 JSON 布尔值。悬空部门 ID 会返回给消费者识别冲突，不静默过滤为“兼职已移除”。

按永久 ID 稳定排序，页内计数、用户和任职使用同一 REPEATABLE_READ 只读事务。非空用户页三条 SQL（计数、用户页、批量任职），组织页两条 SQL。空结果 `records=0`、`totalPage=0`、`rows=[]`，最后页条数可少于 pageSize。

不同页是独立事务，**不保证整个分页过程的全局快照**。消费者必须检查页码、总数、重复 ID、空中间页及机构，并进行全量一致性核验。当前 VoionPD 连续完整读取两次并比较；遇到变化重试，不据部分结果推断删除。

## 兼容性和验证

SQL 使用 LIMIT/OFFSET，当前支持 MySQL/PostgreSQL；其他数据库须增加方言适配。运行：

```powershell
.\gradlew.bat :maxkey-web-apis:maxkey-web-api-rest:test :maxkey-webs:maxkey-web-openapi:test --console=plain
```

本机使用 Temurin 24。REST 模块有 3 个测试，覆盖真实 H2 SQL 的多页/空结果、机构隔离、白名单、批量任职和应用鉴权；OpenAPI 宿主有 1 个路由测试，验证只有两个目录端点绕过旧解析器，其他 API 仍受原拦截器保护。生产 MySQL/PostgreSQL 连接与实际应用凭据仍须部署后试点验证。

不对来源目录做任何写操作。回退消费者时撤销专用只读应用或暂停消费者即可；移除本接口不应改变旧 API 的权限与行为。
