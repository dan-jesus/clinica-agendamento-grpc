# Executar a partir de qualquer pasta. Sem -Push, apenas build local.
param(
    [string]$ProjectId = 'sistemas-distribuidos-ufg',
    [string]$Region = 'us-central1',
    [string]$Repository = 'clinica',
    [string]$Tag,
    [switch]$Push
)
$ErrorActionPreference = 'Stop'
function Run-Native([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program falhou (exit $LASTEXITCODE)." }
}
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    Run-Native 'docker' @('info','--format','{{.OSType}}')
    if (-not $Tag) {
        $Tag = (git rev-parse --short=12 HEAD).Trim()
        if ($LASTEXITCODE -ne 0 -or -not $Tag) { throw 'Nao foi possivel identificar o commit Git.' }
    }
    if ($Push) {
        $changes = @(git status --porcelain)
        if ($LASTEXITCODE -ne 0 -or $changes.Count -gt 0) { throw 'Commitar as alteracoes antes de publicar imagens rastreaveis.' }
        Run-Native 'gcloud.cmd' @('artifacts','repositories','describe',$Repository,"--location=$Region","--project=$ProjectId")
        Run-Native 'gcloud.cmd' @('auth','configure-docker',"$Region-docker.pkg.dev",'--quiet')
    }
    $prefix = "$Region-docker.pkg.dev/$ProjectId/$Repository"
    $services = @('paciente-service','agenda-service','api-gateway','frontend')
    $images = @()
    foreach ($service in $services) {
        $image = "$prefix/${service}:$Tag"
        Run-Native 'docker' @('build','--platform','linux/amd64','-f',"$service/Dockerfile",'-t',$image,'.')
        $images += $image
    }
    foreach ($image in $images) {
        Run-Native 'docker' @('image','inspect','--format','{{.Os}}/{{.Architecture}} {{.Size}} bytes {{index .RepoTags 0}}',$image)
    }
    if ($Push) {
        foreach ($image in $images) { Run-Native 'docker' @('push',$image) }
        Write-Host "Imagens publicadas (tag $Tag):"
    } else { Write-Host 'Imagens locais (ainda nao publicadas):' }
    $images | ForEach-Object { Write-Host $_ }
} finally { Pop-Location }
