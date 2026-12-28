[CmdletBinding(DefaultParameterSetName = 'Standalone')]
param(
    [Parameter(ParameterSetName = 'Standalone')][switch]$Apply,
    [Parameter(ParameterSetName = 'Schema')][switch]$CheckSchema,
    [Parameter(ParameterSetName = 'Dev')][switch]$DevDryRun
)

$ErrorActionPreference = 'Stop'
$maven = (Get-Command mvn.cmd -ErrorAction SilentlyContinue).Source
if (-not $maven) {
    $maven = Get-ChildItem -Path "$HOME\.m2\wrapper\dists" -Filter mvn.cmd -File -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match 'apache-maven-3[.].*\\bin\\mvn\.cmd$' } |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1 -ExpandProperty FullName
}
if (-not $maven) { throw 'Install Maven 3 or put mvn.cmd on PATH.' }

Push-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
try {
    if ($DevDryRun) {
        & $maven '-Dmaven.resources.skip=true' '-Dtest=GameScopeMigrationDevIT' `
            '-Dspring.profiles.active=dev' '-Dspring.config.location=file:./src/main/resources/' test
        if ($LASTEXITCODE -ne 0) { throw 'Dev dry-run failed. Check the test report.' }
        return
    }
    & $maven '-Dmaven.resources.skip=true' test-compile dependency:build-classpath '-Dmdep.outputFile=target/scope-migration.cp'
    if ($LASTEXITCODE -ne 0) { throw 'Failed to prepare the migration classpath.' }
    $cp = 'target/test-classes;target/classes;' + (Get-Content -Raw -LiteralPath target/scope-migration.cp).Trim()
    $mode = if ($CheckSchema) { '--check-schema' } elseif ($Apply) { '--apply' } else { '--dry-run' }
    & java -cp $cp com.orange.migration.GameScopeMigrationCli $mode
    if ($LASTEXITCODE -ne 0) { throw 'Migration stopped. Review the report before continuing.' }
} finally {
    Pop-Location
}
