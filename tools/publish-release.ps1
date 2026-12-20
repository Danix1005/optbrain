# Публікує нову версію додатка в GitHub Releases. Звідти її підхоплює кнопка «Оновлення» в додатку.
#
# 1. Збільште appVersionCode і appVersionName у gradle.properties.
# 2. Закомітьте зміни.
# 3. .\tools\publish-release.ps1 -Notes "Що змінилось"
param([Parameter(Mandatory = $true)][string]$Notes)

# Не "Stop": Windows PowerShell 5.1 тоді вважає помилкою будь-який вивід git і gradle у stderr.
# Тому кожну програму перевіряємо за кодом завершення.
$ErrorActionPreference = "Continue"
Set-Location (Split-Path $PSScriptRoot) -ErrorAction Stop

function Read-Prop($name) {
    $line = Get-Content gradle.properties | Where-Object { $_ -match "^$name=" } | Select-Object -First 1
    if (-not $line) { throw "У gradle.properties немає $name" }
    return $line.Split("=", 2)[1].Trim()
}

$version = Read-Prop "appVersionName"
$tag = "v$version"
if (-not (Test-Path keystore.properties) -or -not (Test-Path release.jks)) {
    throw "Немає ключа підпису (release.jks, keystore.properties). Без нього оновлення не встановиться поверх наявної версії."
}
if (git status --porcelain) { throw "Є незакомічені зміни. Спершу закомітьте їх, щоб реліз відповідав коміту." }

gh release view $tag *> $null
if ($LASTEXITCODE -eq 0) { throw "Реліз $tag уже існує. Збільште appVersionCode та appVersionName у gradle.properties." }

$env:JAVA_HOME = Join-Path $PWD ".toolchain\jdk"
.\gradlew.bat testDebugUnitTest assembleRelease
if ($LASTEXITCODE -ne 0) { throw "Збірка або тести не пройшли" }

New-Item -ItemType Directory -Force dist | Out-Null
$apk = "dist\OptZamovlennya-$version.apk"
Copy-Item app\build\outputs\apk\release\app-release.apk $apk -Force -ErrorAction Stop

git push origin HEAD
if ($LASTEXITCODE -ne 0) { throw "Не вдалося надіслати коміт на GitHub" }

# Текст через файл: так кирилиця точно дійде до GitHub без пошкоджень.
$notesFile = Join-Path $env:TEMP "optbrain-release-notes.md"
[IO.File]::WriteAllText($notesFile, $Notes, (New-Object Text.UTF8Encoding $false))
gh release create $tag $apk --title $tag --notes-file $notesFile --target (git rev-parse HEAD)
if ($LASTEXITCODE -ne 0) { throw "Не вдалося створити реліз" }
Remove-Item $notesFile
Write-Host "Опубліковано $tag. Додатки побачать оновлення під час наступного запуску."
