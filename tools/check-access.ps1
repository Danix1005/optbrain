# Перевіряє, до яких даних Brain API ваш користувач порталу має доступ.
# Лише читання: нічого не змінює в замовленнях, кошику чи акаунті.
# Пароль вводиться приховано, надсилається тільки на api.brain.com.ua (як MD5, так вимагає Brain) і ніде не зберігається.
# На екран виводяться лише коди відповідей Brain, без пароля.
#
#   powershell -ExecutionPolicy Bypass -File .\tools\check-access.ps1
#
# З параметром -SaveReport замість перевірки зберігає звіт «Замовлення (логістика)» за 90 днів у папку .local
# (вона не потрапляє в git). Це зразок для розробки; у ньому є ваші замовлення, ім'я й телефон.
#
# Параметр -Password потрібен лише для автоматичних тестів; у звичайному запуску його не вказуйте.
param(
    [string]$Login = "",
    [string]$Api = "https://api.brain.com.ua",
    [SecureString]$Password,
    [switch]$SaveReport
)

$ErrorActionPreference = "Continue"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

function ConvertFrom-Secret([SecureString]$s) {
    if (-not $s) { return "" }
    $p = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($s)
    try { return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($p) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($p) }
}

# Власна реалізація MD5: на комп'ютерах із режимом FIPS .NET відмовляється рахувати MD5, а Brain вимагає саме його.
Add-Type -TypeDefinition @"
public static class BrainMd5 {
    static readonly int[] S = {7,12,17,22,7,12,17,22,7,12,17,22,7,12,17,22,5,9,14,20,5,9,14,20,5,9,14,20,5,9,14,20,
                               4,11,16,23,4,11,16,23,4,11,16,23,4,11,16,23,6,10,15,21,6,10,15,21,6,10,15,21,6,10,15,21};
    public static string Hex(byte[] msg) {
        uint[] K = new uint[64];
        for (int i = 0; i < 64; i++) K[i] = (uint)(long)System.Math.Floor(System.Math.Abs(System.Math.Sin(i + 1)) * 4294967296.0);
        uint a0 = 0x67452301, b0 = 0xefcdab89, c0 = 0x98badcfe, d0 = 0x10325476;
        int len = msg.Length, padded = ((len + 8) / 64 + 1) * 64;
        byte[] buf = new byte[padded];
        System.Array.Copy(msg, buf, len); buf[len] = 0x80;
        ulong bits = (ulong)len * 8;
        for (int i = 0; i < 8; i++) buf[padded - 8 + i] = (byte)(bits >> (8 * i));
        for (int off = 0; off < padded; off += 64) {
            uint[] M = new uint[16];
            for (int i = 0; i < 16; i++) M[i] = System.BitConverter.ToUInt32(buf, off + i * 4);
            uint A = a0, B = b0, C = c0, D = d0;
            for (int i = 0; i < 64; i++) {
                uint F; int g;
                if (i < 16) { F = (B & C) | (~B & D); g = i; }
                else if (i < 32) { F = (D & B) | (~D & C); g = (5 * i + 1) % 16; }
                else if (i < 48) { F = B ^ C ^ D; g = (3 * i + 5) % 16; }
                else { F = C ^ (B | ~D); g = (7 * i) % 16; }
                F = F + A + K[i] + M[g]; A = D; D = C; C = B; B = B + ((F << S[i]) | (F >> (32 - S[i])));
            }
            a0 += A; b0 += B; c0 += C; d0 += D;
        }
        var sb = new System.Text.StringBuilder();
        foreach (uint v in new[] { a0, b0, c0, d0 }) foreach (byte x in System.BitConverter.GetBytes(v)) sb.Append(x.ToString("x2"));
        return sb.ToString();
    }
}
"@

function Get-Md5Hex([string]$text) { return [BrainMd5]::Hex([Text.Encoding]::UTF8.GetBytes($text)) }

function New-Failure([string]$text) { return [pscustomobject]@{ status = 0; error_code = ""; error_message = $text } }

# Повертає відповідь Brain як об'єкт зі status, error_code, error_message, result.
function Invoke-Brain([string]$Method, [string]$Path, [hashtable]$Body) {
    for ($try = 1; ; $try++) {
        Start-Sleep -Milliseconds 400 # ліміт API: не більше 3 запитів на секунду
        $http = 200
        try {
            $r = Invoke-WebRequest -UseBasicParsing -Method $Method -Uri "$Api/$Path" -Body $Body -TimeoutSec 30
            $text = [Text.Encoding]::UTF8.GetString($r.RawContentStream.ToArray())
        } catch {
            $response = $_.Exception.Response
            if (-not $response) { return New-Failure "немає зв'язку з сервером: $($_.Exception.Message)" }
            $http = [int]$response.StatusCode
            # 429: сервер відхилив запит через частоту, тож повторити безпечно.
            if ($http -eq 429 -and $try -lt 3) { Start-Sleep -Seconds (2 * $try); continue }
            $text = "$($_.ErrorDetails.Message)"
        }
        try { $json = $text | ConvertFrom-Json } catch { $json = $null }
        if ($json -and $null -ne $json.status) { return $json }
        return New-Failure "незрозуміла відповідь сервера Brain (HTTP $http)"
    }
}

function Format-Result($r) {
    switch ("$($r.status)|$($r.error_code)") {
        { $_ -like "1|*" } {
            # Лише кількість записів: самі дані на екран не виводимо.
            # Не .Count: у PowerShell він є і в звичайного рядка (HTML звіту).
            if ($r.result -is [pscustomobject] -and $r.result.PSObject.Properties["count"]) { return "OK, записів: $($r.result.PSObject.Properties["count"].Value)" }
            if ($r.result -is [array]) { return "OK, записів: $($r.result.Count)" }
            return "OK"
        }
        "0|34" { return "немає прав (помилка 34)" }
        "0|37" { return "OK (доступ є, але Brain не зміг сформувати звіт)" }
        "0|54" { return "OK (доступ є, але звіт запитували менш як 5 хвилин тому)" }
        "0|" { return "помилка: $($r.error_message)" }
        default { return "помилка $($r.error_code): $($r.error_message)" }
    }
}

Write-Host "Перевірка доступу до API Brain ($Api). Нічого не змінюється."
if (-not $Login) { $Login = Read-Host "Логін порталу" }
if (-not $Password) { $Password = Read-Host "Пароль порталу" -AsSecureString }
$auth = Invoke-Brain POST "auth" @{ login = $Login.Trim(); password = (Get-Md5Hex (ConvertFrom-Secret $Password)) }
Write-Host ("Вхід: {0}" -f (Format-Result $auth))
if ("$($auth.status)" -ne "1") { exit 1 }

$sid = $auth.result

if ($SaveReport) {
    $to = (Get-Date).ToString("dd.MM.yyyy"); $from = (Get-Date).AddDays(-90).ToString("dd.MM.yyyy")
    $dir = Join-Path (Split-Path $PSScriptRoot) ".local"
    New-Item -ItemType Directory -Force $dir | Out-Null
    $file = Join-Path $dir "order_report_logistics.json"
    for ($try = 1; ; $try++) {
        Write-Host "Завантажую звіт, це може тривати до двох хвилин..."
        try {
            $r = Invoke-WebRequest -UseBasicParsing -Uri "$Api/report/order_report_logistics/$sid`?date_from=$from&date_to=$to" -TimeoutSec 180
            $bytes = $r.RawContentStream.ToArray()
        } catch { Write-Host "Не вдалося: $($_.Exception.Message)"; break }
        $text = [Text.Encoding]::UTF8.GetString($bytes)
        if ($text -match '"error_code"\s*:\s*"?54\b' -and $try -lt 6) {
            Write-Host "Brain віддає цей звіт раз на 5 хвилин. Повторю за хвилину, вікно не закривайте."
            Start-Sleep -Seconds 60; continue
        }
        if ($text -match '"error_code"\s*:\s*"?(\d+)') { Write-Host "Brain відповів помилкою $($Matches[1])."; break }
        [IO.File]::WriteAllBytes($file, $bytes)
        Write-Host "ГОТОВО: збережено $($bytes.Length) байтів у $file"
        break
    }
    $null = Invoke-Brain POST "logout/$sid" @{}
    exit 0
}

$to = (Get-Date).ToString("dd.MM.yyyy"); $from = (Get-Date).AddDays(-30).ToString("dd.MM.yyyy")
$period = "date_start=$from&date_finish=$to"
$checks = [ordered]@{
    "Замовлення за 30 днів"        = "orders/$sid`?limit=1&$period"
    "Замовлення без фільтрів"      = "orders/$sid"
    "  чернетки"                   = "orders/$sid`?type=new&limit=1&$period"
    "  рахунки"                    = "orders/$sid`?type=invoice&limit=1&$period"
    "  бронь"                      = "orders/$sid`?type=reserved&limit=1&$period"
    "  відвантаження"              = "orders/$sid`?type=ordered&limit=1&$period"
    "  відвантаження, передоплата" = "orders/$sid`?type=prepaid&limit=1&$period"
    "Звіт: резерви"                = "report/reserves/$sid"
    "Звіт: замовлення, логістика"  = "report/order_report_logistics/$sid"
    "Звіт: залишки відвантажень"   = "report/shipment_balance_short/$sid"
    "Звіт: безготівка"             = "report/payments/$sid"
    "Кошик"                        = "order/$sid"
    "Каталог"                      = "categories/$sid"
    "Пункти видачі та доставка"    = "targets/$sid"
    "Адреси доставки"              = "addresses/$sid"
    "Контактні особи"              = "contacts/$sid"
}
$denied = @(); $failed = @(); $ordersOpen = $false
foreach ($name in $checks.Keys) {
    $r = Invoke-Brain GET $checks[$name] $null
    if ("$($r.status)" -eq "1") {
        if ($checks[$name].StartsWith("orders/")) { $ordersOpen = $true }
    } elseif ("$($r.error_code)" -eq "34") { $denied += $name.Trim()
    } elseif ("$($r.error_code)" -notin "37", "54") { $failed += $name.Trim() }
    Write-Host ("  {0,-29} {1}" -f $name, (Format-Result $r))
}
$null = Invoke-Brain POST "logout/$sid" @{}

Write-Host ""
if ($denied) {
    Write-Host "Brain не дає доступу до: $($denied -join ', ')."
    if (-not $ordersOpen) {
        Write-Host "Перевірте роль у кабінеті opt.brain.com.ua, вкладка «Користувачі»: потрібна «Адміністратор»."
        Write-Host "Якщо роль уже така, причину треба уточнити в Brain: support_b2b@brain.ua або ваш менеджер."
    }
}
if ($failed) { Write-Host "Не вдалося перевірити: $($failed -join ', '). Спробуйте ще раз." }
if (-not $denied -and -not $failed) { Write-Host "Усі перевірені розділи доступні." }
Write-Host "Brain дозволяє один тип звіту раз на 5 хвилин, тож перевірені звіти в додатку можуть бути тимчасово недоступні."
Write-Host "Пароля й самих даних у цьому результаті немає, його можна надіслати."
