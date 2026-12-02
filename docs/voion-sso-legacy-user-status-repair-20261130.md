# MaxKey 历史状态未初始化账号修复记录（2026-11-30）

## 现象

管理端用户列表出现 1560 个“历史状态未初始化”账号（`mxk_userinfo.status = 0`），
占全部 8226 个用户的约 19%。

## 根因

这 1560 个账号由 2026-11-09 13:31:56 创建的企业微信目录同步任务
（`syncId=4`）生成，账号创建时间为 13:32:12–13:49:38。

- `mxk_synchro_association` 中该任务没有 `status` 字段映射（0 行）。
- 旧版 `WorkweixinUsersService` 只有在字段映射包含 `status` 时才写入状态。
- 新建用户的 `UserInfo.status` 为 Java `int` 默认值 0，因此被写为未初始化。
- 2026-11-19 提交 `bee155bcf` 已改为无条件按企微成员状态映射：
  已激活映射为 `1`，禁用/退出映射为 `2`，后续同步不会复现。

同批的 `88643` 已被人工设置为活动，说明业务预期是启用这些历史账号，
而不是将其作为离职状态保留。

## 分类与处理

以 ERP `pass_hd` 中 `valid='Y'`、`delmark<>'Y'`、`custflag<>'Y'` 的在册内部账号
为权威范围，并与 2026-11-09 企微历史账号审计文件交叉核对：

| 分类 | 数量 | 处理 |
|---|---:|---|
| 用户名与 ERP 在册内部账号完全一致，企微已激活 | 1377 | 已批量更新为活动 |
| ERP 已停用或标记删除 | 165 | 不启用 |
| ERP 在册但为外部账号（`custflag=Y`） | 2 | 人工确认 |
| 仅姓名匹配 | 4 | 人工确认 |
| ERP 同名多行 | 1 | 人工确认 |
| ERP 无对应记录 | 11 | 人工确认 |

1377 个可启用账号全部满足：

- `USERNAME = EMPLOYEENUMBER`
- 有 `{bcrypt}` 密码
- `ISLOCKED=1`，未锁定
- 没有组或角色
- 企微状态为已激活

## 执行结果

2026-11-30 08:50 在事务内执行批量更新：

| 指标 | 更新前 | 更新后 |
|---|---:|---:|
| `status=0` | 1560 | 183 |
| `status=1` | 6666 | 8043 |
| 本批次标记行（`MODIFIEDBY='status-audit-20261130'`） | 0 | 1377 |

反向核对：

- 1377 个目标账号全部为 `status=1`，0 个仍为 0。
- 目标清单之外的 183 个账号保持 `status=0`。
- 没有产生 0/1 之外的状态。
- 备份表 `mxk_userinfo_status_backup_20261130` 保留 1560 行原始状态。
- auth/admin 容器未重启，登录初始化接口均返回 `code=0`。

## 回退

本次只修改 `status`、`modifieddate`、`modifiedby`，未改密码、组、角色和同步关系。
如需回退本批次：

```bash
cd /opt/voion-sso/backups/user-status-audit-20261130
docker exec -i voion-sso-mysql-1 \
  sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4' \
  < rollback-1377.sql
```

完整数据库与配置备份：
`/opt/voion-sso/backups/20261130-084925-4019881`

## 审计产物

```text
/opt/voion-sso/backups/user-status-audit-20261130/
├── legacy-user-status-audit.csv   # 1560 人逐行分类
├── execute-1377.sql               # 已执行更新脚本
├── execute-1377.log               # 执行结果
├── rollback-1377.sql              # 本批次回退脚本
├── verify-1377.sql
├── post-verify.sql
├── summary.txt
├── README.md
└── sha256sums.txt
```

## 后续事项

- 启用只恢复登录状态，不授予应用权限；1377 个账号当前均无组和角色。
- 183 个未处理账号需结合 HR/企微确认，特别是 160 个企微仍激活但 ERP 已失效的账号。
- 企业微信任务 `syncId=4` 的字段映射当前仍无 `status` 行，但新代码已不依赖该映射；
  建议后续运行同步时观察状态是否保持正确。
