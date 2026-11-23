$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
python app.py
Read-Host '程序已退出，按回车关闭'
