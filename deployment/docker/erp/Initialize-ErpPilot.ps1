<#
.SYNOPSIS
创建本地隔离库，并只读复制指定试点账号。不会在来源服务器执行 DDL 或 DML。
#>
[CmdletBinding()]
param(
    [string]$SourceServer,
    [string]$SourceDatabase = 'ERPDATANEW',
    [string]$SourceUser,
    [SecureString]$SourcePassword,
    [string]$PilotUser = '50125'
)
$ErrorActionPreference = 'Stop'
$dockerDirectory = Split-Path $PSScriptRoot
$localPassword = ([IO.File]::ReadAllText((Join-Path $dockerDirectory '.env.erp.local')) -split "`n" |
    Where-Object { $_.StartsWith('ERP_SQL_PASSWORD=') } | Select-Object -First 1).Substring(17).Trim()
$localConnectionString = "Server=127.0.0.1,11433;User ID=sa;Password=$localPassword;Encrypt=True;TrustServerCertificate=True;Connect Timeout=5;"

function Invoke-LocalScript {
    <# 执行仅属于本地 SQL Server 容器的安装脚本。 #>
    param([string]$File, [string]$Database)
    $connection = [System.Data.SqlClient.SqlConnection]::new($localConnectionString + "Initial Catalog=$Database")
    try {
        $connection.Open()
        foreach ($batch in ([IO.File]::ReadAllText($File) -split '(?m)^GO\s*\r?$')) {
            if (-not [string]::IsNullOrWhiteSpace($batch)) {
                $command = $connection.CreateCommand()
                $command.CommandText = $batch
                [void]$command.ExecuteNonQuery()
            }
        }
    } finally { $connection.Dispose() }
}

Invoke-LocalScript (Join-Path $PSScriptRoot 'sqlserver-fixture.sql') 'master'
Invoke-LocalScript (Join-Path $PSScriptRoot 'sqlserver-migration.sql') 'ERPDATANEW_LOCAL'

if ($SourceServer) {
    if (-not $SourceUser -or -not $SourcePassword) { throw 'Source credentials are required for the read-only import.' }
    $sourceBuilder = [System.Data.SqlClient.SqlConnectionStringBuilder]::new()
    $sourceBuilder.set_DataSource($SourceServer)
    $sourceBuilder.set_InitialCatalog($SourceDatabase)
    $sourceBuilder.set_UserID($SourceUser)
    $sourceBuilder.set_Password([Net.NetworkCredential]::new('', $SourcePassword).Password)
    $sourceBuilder.set_Encrypt($true)
    $sourceBuilder.set_TrustServerCertificate($true)
    $sourceBuilder.set_ApplicationName('VoionMaxKeyReadOnlyPilotImport')
    $sourceBuilder.set_ApplicationIntent([System.Data.SqlClient.ApplicationIntent]::ReadOnly)
    $source = [System.Data.SqlClient.SqlConnection]::new($sourceBuilder.ConnectionString)
    $target = [System.Data.SqlClient.SqlConnection]::new($localConnectionString + 'Initial Catalog=ERPDATANEW_LOCAL')
    try {
        $source.Open()
        $read = $source.CreateCommand()
        # 精确账号查询；不因工号重复而读取、复制其他账号。
        $read.CommandText = 'SELECT autokey,user_name,idno,name_desc,valid,delmark,custflag,companyid,pwd,email,mobile,user_group,lastupdate FROM dbo.pass_hd WHERE user_name=@user'
        [void]$read.Parameters.Add('@user', [System.Data.SqlDbType]::VarChar, 20)
        $read.Parameters['@user'].Value = $PilotUser
        $reader = $read.ExecuteReader()
        $account = [System.Data.DataTable]::new()
        $account.Load($reader)
        $reader.Dispose()
        if ($account.Rows.Count -ne 1) { throw 'The source pilot account is missing or ambiguous.' }
        $target.Open()
        $exists = $target.CreateCommand()
        $exists.CommandText = 'SELECT COUNT(*) FROM dbo.pass_hd WHERE user_name=@user'
        [void]$exists.Parameters.Add('@user', [System.Data.SqlDbType]::VarChar, 20)
        $exists.Parameters['@user'].Value = $PilotUser
        if ([int]$exists.ExecuteScalar() -ne 0) { throw 'The local pilot already exists; refusing to overwrite it.' }
        $insert = $target.CreateCommand()
        $columns = @($account.Columns | ForEach-Object ColumnName)
        $insert.CommandText = 'INSERT INTO dbo.pass_hd (' + ($columns -join ',') + ') VALUES (' + (($columns | ForEach-Object { '@' + $_ }) -join ',') + ')'
        foreach ($column in $columns) { [void]$insert.Parameters.AddWithValue('@' + $column, $account.Rows[0][$column]) }
        [void]$insert.ExecuteNonQuery()
        $read.CommandText = 'SELECT user_name,ip_address,fail_count,is_locked,lock_time,unlock_time,last_fail_time,updated_date FROM dbo.sys_account_lockout WHERE user_name=@user'
        $locksReader = $read.ExecuteReader()
        $locks = [System.Data.DataTable]::new()
        $locks.Load($locksReader)
        foreach ($row in $locks.Rows) {
            $lockInsert = $target.CreateCommand()
            $lockColumns = @($locks.Columns | ForEach-Object ColumnName)
            $lockInsert.CommandText = 'INSERT INTO dbo.sys_account_lockout (' + ($lockColumns -join ',') + ') VALUES (' + (($lockColumns | ForEach-Object { '@' + $_ }) -join ',') + ')'
            foreach ($column in $lockColumns) { [void]$lockInsert.Parameters.AddWithValue('@' + $column, $row[$column]) }
            [void]$lockInsert.ExecuteNonQuery()
        }
        Write-Output 'Pilot account copied to the isolated local database. No source writes were performed.'
    } finally {
        $source.Dispose()
        $target.Dispose()
        $sourceBuilder.set_Password('')
        if ($account) { $account.Clear() }
    }
}

Get-Content -Raw (Join-Path $PSScriptRoot 'mysql-migration.sql') |
    docker exec -i maxkey-mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -D maxkey'
if ($LASTEXITCODE -ne 0) { throw 'MaxKey migration schema installation failed.' }
Write-Output 'Local migration schemas are ready.'
