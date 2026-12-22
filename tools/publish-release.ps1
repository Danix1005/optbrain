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

# Відбиток сертифіката, яким підписано всі випущені версії. Іншого підпису Android не прийме як оновлення.
$certificate = "7573f032ca186b7499ed520fd2c8c4013ac5361491e24046fcb043e37758680f"

function Read-Prop($name, $lines = (Get-Content gradle.properties)) {
    $line = $lines | Where-Object { $_ -match "^$name=" } | Select-Object -First 1
    if (-not $line) { throw "У gradle.properties немає $name" }
    return $line.Split("=", 2)[1].Trim()
}

$version = Read-Prop "appVersionName"
$code = [int](Read-Prop "appVersionCode")
$tag = "v$version"
if (-not (Test-Path keystore.properties) -or -not (Test-Path release.jks)) {
    throw "Немає ключа підпису (release.jks, keystore.properties). Без нього оновлення не встановиться поверх наявної версії."
}
if (git status --porcelain) { throw "Є незакомічені зміни. Спершу закомітьте їх, щоб реліз відповідав коміту." }

gh release view $tag *> $null
if ($LASTEXITCODE -eq 0) { throw "Реліз $tag уже існує. Збільште appVersionCode та appVersionName у gradle.properties." }

# Без більшого appVersionCode телефони побачили б нову версію, але не змогли б її встановити.
$last = gh release view --json tagName --jq .tagName
if ($LASTEXITCODE -eq 0 -and $last) {
    git fetch --quiet origin tag $last
    $lastCode = [int](Read-Prop "appVersionCode" (git show "${last}:gradle.properties"))
    if ($code -le $lastCode) { throw "appVersionCode має бути більшим за $lastCode (як у $last), а зараз $code." }
}

$env:JAVA_HOME = Join-Path $PWD ".toolchain\jdk"
.\gradlew.bat testDebugUnitTest assembleRelease
if ($LASTEXITCODE -ne 0) { throw "Збірка або тести не пройшли" }

# Перевіряємо сам файл, а не налаштування: чи та версія і чи той ключ.
$built = (Get-Content app\build\outputs\apk\release\output-metadata.json -Raw | ConvertFrom-Json).elements[0]
if ($built.versionName -ne $version -or $built.versionCode -ne $code) { throw "Зібрано версію $($built.versionName) ($($built.versionCode)), а очікували $version ($code)." }
$signer = Get-ChildItem .toolchain\sdk\build-tools\*\lib\apksigner.jar | Select-Object -Last 1
if (-not $signer) { throw "Немає apksigner у .toolchain\sdk\build-tools" }
$signature = (& "$env:JAVA_HOME\bin\java.exe" -jar $signer.FullName verify --print-certs app\build\outputs\apk\release\app-release.apk) -join "`n"
if ($LASTEXITCODE -ne 0) { throw "APK не підписано або підпис пошкоджено" }
if ($signature -notmatch "Signer #1 certificate SHA-256 digest: $certificate" -or $signature -match "Signer #2") {
    throw "APK підписано не тим ключем. Телефони не зможуть оновитися, тож реліз скасовано."
}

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
