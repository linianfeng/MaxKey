<#
.SYNOPSIS
为真实运行的 MaxKey 和 .NET Framework 客户端执行兼容接口验收。
.DESCRIPTION
只创建专用 JIT_BRIDGE_TEST 本地账号；真实试点账号不会被修改。测试后清理该合成账号。
#>
[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$VoionCorePath)
$ErrorActionPreference='Stop'
$dockerDirectory=Split-Path $PSScriptRoot
$password=([IO.File]::ReadAllText((Join-Path $dockerDirectory '.env.erp.local')).Trim()).Substring(17)
$connection=[System.Data.SqlClient.SqlConnection]::new("Server=127.0.0.1,11433;Initial Catalog=ERPDATANEW_LOCAL;User ID=sa;Password=$password;Encrypt=True;TrustServerCertificate=True")
$name='JIT_BRIDGE_TEST'
$rowId=9100000001L
$userId=[Guid]::NewGuid().ToString()
$operation=[Guid]::NewGuid().ToString()
$account=[Guid]::NewGuid().ToString()

function Invoke-PilotMysql {
    <# SQL 文本只包含固定合成账号或新生成 GUID，不包含真实用户资料。 #>
    param([string]$Sql)
    $Sql | docker exec -i maxkey-mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -D maxkey'
    if ($LASTEXITCODE -ne 0) { throw 'Local MySQL fixture operation failed.' }
}

function Clear-BridgeFixture {
    <# 清除专用合成账号，先移除来源标记再删除来源行，遵守写保护。 #>
    $command=$connection.CreateCommand()
    $command.CommandText="DELETE FROM dbo.voion_maxkey_migration WHERE source_row_id=$rowId; DELETE FROM dbo.pass_hd WHERE autokey=$rowId"
    [void]$command.ExecuteNonQuery()
    Invoke-PilotMysql @"
DELETE o FROM mxk_voion_operation o JOIN mxk_voion_migration m ON o.user_id=m.user_id WHERE m.username='$name';
DELETE h FROM mxk_voion_password_history h JOIN mxk_voion_migration m ON h.user_id=m.user_id WHERE m.username='$name';
DELETE u FROM mxk_userinfo u JOIN mxk_voion_migration m ON u.id=m.user_id WHERE m.username='$name';
DELETE FROM mxk_voion_migration WHERE username='$name';
DELETE FROM mxk_voion_attempt WHERE username='$name';
"@
}

try {
    Add-Type -Path (Join-Path $VoionCorePath 'Libraries/Voion.Core/Common/BCrypt.cs') -CompilerOptions '/nowarn:SYSLIB0023'
    $connection.Open()
    Clear-BridgeFixture
    $hash=[Voion.Common.BCrypt]::Hash('BridgeSynthetic42!',4)
    $command=$connection.CreateCommand()
    $command.CommandText="INSERT INTO dbo.pass_hd(autokey,user_name,idno,name_desc,valid,delmark,companyid,pwd) VALUES ($rowId,'$name','BRIDGE_TEST','Synthetic bridge test','Y','N','TEST',@hash); INSERT INTO dbo.voion_maxkey_migration(source_id,source_row_id,account_id,maxkey_user_id,user_name,operation_id,migration_state) VALUES ('local-erp-pilot',$rowId,'$account','$userId','$name','$operation','COMPLETE')"
    [void]$command.Parameters.AddWithValue('@hash',$hash)
    [void]$command.ExecuteNonQuery()
    Invoke-PilotMysql @"
INSERT INTO mxk_userinfo(id,username,password,decipherable,instid,status,islocked,passwordsettype,logincount,badpasswordcount) VALUES ('$userId','$name','{bcrypt}$hash','','1',1,1,0,1,0);
INSERT INTO mxk_voion_migration(source_id,source_row_id,account_id,user_id,username,inst_id,operation_id,phase) VALUES ('local-erp-pilot',$rowId,'$account','$userId','$name','1','$operation','COMPLETE');
"@
    & (Join-Path $VoionCorePath 'Tests/Voion.MaxKey.Tests/bin/Debug/Voion.MaxKey.Tests.exe') (Join-Path $dockerDirectory '.erp-local/config/application-erp.properties') (Join-Path $dockerDirectory '.env.erp.local')
    if ($LASTEXITCODE -ne 0) { throw 'The .NET Framework contract test failed.' }
    $verify=$connection.CreateCommand()
    $verify.CommandText="SELECT pwd FROM dbo.pass_hd WHERE autokey=$rowId"
    if ([string]$verify.ExecuteScalar() -ne $hash) { throw 'A compatibility password change modified the ERP hash.' }
    Write-Output 'PASS: ERP credential field stayed unchanged.'
} finally {
    if ($connection.State -eq [System.Data.ConnectionState]::Open) { Clear-BridgeFixture }
    $connection.Dispose()
}
