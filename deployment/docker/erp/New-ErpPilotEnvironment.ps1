<#
.SYNOPSIS
生成只用于本地容器的随机凭据和被 Git 忽略的运行配置。
#>
[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
$dockerDirectory=Split-Path $PSScriptRoot
$environmentPath=Join-Path $dockerDirectory '.env.erp.local'
$configurationDirectory=Join-Path $dockerDirectory '.erp-local/config'
if (Test-Path $environmentPath) { throw 'Local credentials already exist; refusing to rotate an active database password.' }
[void][IO.Directory]::CreateDirectory($configurationDirectory)
$sqlPassword='Pilot_'+[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))+'a9!'
$bridgeSecret=[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$resetSecret=[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
[IO.File]::WriteAllText($environmentPath,"ERP_SQL_PASSWORD=$sqlPassword`n",[Text.UTF8Encoding]::new($false))
$properties=[IO.File]::ReadAllText((Join-Path $PSScriptRoot 'application-erp.properties.example'))
$properties=$properties.Replace('REPLACE_WITH_LOCAL_SQL_PASSWORD',$sqlPassword)
$properties=$properties.Replace('REPLACE_WITH_INDEPENDENT_32_CHARACTER_SECRET',$bridgeSecret)
$properties=$properties.Replace('REPLACE_WITH_ANOTHER_32_CHARACTER_SECRET',$resetSecret)
[IO.File]::WriteAllText((Join-Path $configurationDirectory 'application-erp.properties'),$properties,[Text.UTF8Encoding]::new($false))
Write-Output 'Created Git-ignored local credentials. No credentials were printed.'
