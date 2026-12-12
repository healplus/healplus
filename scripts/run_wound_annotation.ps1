param(
    [string]$Images = "",

    [string]$Workspace = "",

    [int]$TargetHuman = 100,

    [int]$PseudoReviewCount = 20,

    [int]$TeacherEpochs = 15,

    [int]$StudentEpochs = 15,

    [ValidateSet("auto", "cpu")]
    [string]$Device = "auto",

    [switch]$AnnotationOnly,
    [switch]$ConfirmAuthorizedData
)

if (-not $ConfirmAuthorizedData) {
    throw "Confirme a autorização para uso local com -ConfirmAuthorizedData."
}

$projectRoot = Split-Path -Parent $PSScriptRoot
if (-not $Workspace) {
    $Workspace = Join-Path $projectRoot "ml\outputs\guided_wound_workflow"
}

$jar = Join-Path $projectRoot "ml\java-training\target\heal-java-training-0.1.0-SNAPSHOT.jar"
if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) {
    throw "Compile o módulo antes de iniciar. Consulte ml/java-training/README.md."
}

$arguments = @(
    "-Dai.djl.offline=true", "-jar", $jar, "annotate-guided",
    "--workspace", $Workspace,
    "--target-human", $TargetHuman,
    "--pseudo-review-count", $PseudoReviewCount,
    "--teacher-epochs", $TeacherEpochs,
    "--student-epochs", $StudentEpochs,
    "--device", $Device,
    "--confirm-authorized-data"
)

if ($AnnotationOnly) {
    $arguments += "--annotation-only"
}
if ($Images) {
    $arguments += @("--images", $Images)
}

Push-Location $projectRoot
try {
    & java @arguments
    $workflowExitCode = $LASTEXITCODE
}
finally {
    Pop-Location
}

if ($workflowExitCode -ne 0) {
    throw "O fluxo terminou com código $workflowExitCode."
}
