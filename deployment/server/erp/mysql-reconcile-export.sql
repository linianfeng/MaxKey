-- 只读：连接正式 MaxKey 数据库，将第一个结果集导出为 UTF-8 CSV（含列名）。
-- 不查询 password、password_hash、request_digest、nonce 或服务密钥。
SELECT source_id, source_row_id, LOWER(account_id) AS account_id,
       user_id, username, LOWER(operation_id) AS operation_id, phase
FROM mxk_voion_migration
ORDER BY source_id, source_row_id;

SELECT m.source_id, m.source_row_id, 'TARGET_IDENTITY_CONFLICT' AS issue
FROM mxk_voion_migration m
LEFT JOIN mxk_userinfo u ON u.id=m.user_id
WHERE u.id IS NULL OR u.instid<>m.inst_id OR u.username<>m.username OR u.createdby<>'VOION_ERP';

SELECT source_id, phase, COUNT(*) AS total
FROM mxk_voion_migration GROUP BY source_id, phase;
