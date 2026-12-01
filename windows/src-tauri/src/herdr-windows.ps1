$ProgressPreference = 'SilentlyContinue'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$farport_mux = Get-Command herdr.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source
if (-not $farport_mux -and $env:LOCALAPPDATA) {
    $farport_candidate = Join-Path $env:LOCALAPPDATA 'Programs\Herdr\bin\herdr.exe'
    if (Test-Path -LiteralPath $farport_candidate -PathType Leaf) { $farport_mux = $farport_candidate }
}
if (-not $farport_mux) {
    [Console]::Error.WriteLine('Farport: herdr.exe not found in PATH or %LOCALAPPDATA%\Programs\Herdr\bin.')
    exit 127
}
$global:farport_code = 0
function farport_herdr {
    $farport_all = @(& $farport_mux @args 2>&1)
    $global:farport_code = $LASTEXITCODE
    $farport_err = @($farport_all | Where-Object { $_ -is [System.Management.Automation.ErrorRecord] } | ForEach-Object { $_.Exception.Message })
    $farport_out = @($farport_all | Where-Object { $_ -isnot [System.Management.Automation.ErrorRecord] })
    if ($farport_out.Count) { [Console]::Out.Write(($farport_out -join "`n") + "`n") }
    if ($farport_err.Count) { [Console]::Error.Write(($farport_err -join "`n") + "`n") }
}
