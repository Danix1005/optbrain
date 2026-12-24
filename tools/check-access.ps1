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
# З параметром -SaveOrders перед перевіркою зберігає в .local список замовлень за 90 днів і картку клієнта за 30 днів, як їх віддає API,
# та перевіряє файл Excel. Це теж зразки для розробки з вашими справжніми даними, у git вони не потрапляють.
#
# З параметром -TestCart перевіряє кошик: додає 1 шт. товару, дивиться, чи видно його в новому сеансі,
# 10 хвилин записує кожну зміну кошика й забирає товар назад.
# Замовлень не створює. Відповіді Brain про цей товар зберігає в .local\cart-check.json, теж для розробки.
#
# Параметр -Password потрібен лише для автоматичних тестів; у звичайному запуску його не вказуйте.
param(
    [string]$Login = "",
    [string]$Api = "https://api.brain.com.ua",
    [SecureString]$Password,
    [switch]$SaveReport,
    [switch]$SaveOrders,
    [switch]$TestCart,
    [string]$Code = "",
    [int]$PauseSeconds = 600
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

if ($TestCart) { Write-Host "Перевірка кошика Brain ($Api). Додам 1 шт. товару й заберу назад. Замовлень не створюю." }
else { Write-Host "Перевірка доступу до API Brain ($Api). Нічого не змінюється." }
if (-not $Login) { $Login = Read-Host "Логін порталу" }
if (-not $Password) { $Password = Read-Host "Пароль порталу" -AsSecureString }
$auth = Invoke-Brain POST "auth" @{ login = $Login.Trim(); password = (Get-Md5Hex (ConvertFrom-Secret $Password)) }
Write-Host ("Вхід: {0}" -f (Format-Result $auth))
if ("$($auth.status)" -ne "1") { exit 1 }

$sid = $auth.result

if ($TestCart) {
    if (-not $PSBoundParameters.ContainsKey("Code")) { $Code = Read-Host "Код товару, який зникав із кошика (Enter - узяти будь-який)" }
    $log = [ordered]@{}
    function Add-Log([string]$name, $r) { $log[$name] = $r; Write-Host ("  {0,-34} {1}" -f $name, (Format-Result $r)) }
    # У відповіді кошика шукаємо лише наш товар: решта кошика ні на екран, ні у файл не потрапляє.
    function Find-InCart([string]$name, [string]$session) {
        $r = Invoke-Brain GET "order/$session" $null
        $row = @($r.result) | Where-Object { "$($_.productID)" -eq $id } | Select-Object -First 1
        $log[$name] = [ordered]@{ status = $r.status; error_code = $r.error_code; positions = @($r.result | Where-Object { $_ }).Count; ours = $row }
        Write-Host ("  {0,-34} {1}" -f $name, $(if ("$($r.status)" -ne "1") { Format-Result $r } elseif ($row) { "є, $($row.quantity) шт." } else { "немає" }))
        return [bool]$row
    }
    $product = if ($Code.Trim()) { Invoke-Brain GET "product/product_code/$($Code.Trim().ToUpper())/$sid" $null }
        else { $l = Invoke-Brain GET "products/1/$sid`?limit=30" $null
            if ("$($l.status)" -eq "1") { [pscustomobject]@{ status = 1; result = @($l.result.list | Where-Object { [double]$_.price -gt 0 })[0] } } else { $l } }
    if ("$($product.status)" -ne "1" -or -not $product.result) { Write-Host "Товар не знайдено: $(Format-Result $product)"; $null = Invoke-Brain POST "logout/$sid" @{}; exit 1 }
    $id = "$($product.result.productID)"
    $keep = "productID", "product_code", "price", "price_uah", "is_archive", "stocks", "stocks_expected", "available", "self_delivery", "reservation_limit", "quantity_package_sale"
    $log["product"] = $product.result | Select-Object $keep
    Write-Host "Товар $($product.result.product_code)"
    if (Find-InCart "До перевірки" $sid) {
        Write-Host "Цей товар уже у вашому кошику, тож нічого не змінюю. Візьміть інший код."; $null = Invoke-Brain POST "logout/$sid" @{}; exit 1
    }
    $dir = Join-Path (Split-Path $PSScriptRoot) ".local"
    New-Item -ItemType Directory -Force $dir | Out-Null
    $file = Join-Path $dir "cart-check.json"
    if (Test-Path $file) { Remove-Item $file }
    function Save-Log { [IO.File]::WriteAllText($file, ($log | ConvertTo-Json -Depth 8), (New-Object Text.UTF8Encoding $false)) }
    $sid2 = $null
    try {
        Add-Log "Додати 1 шт." (Invoke-Brain POST "order/$sid" @{ data = "[{`"productID`":`"$id`",`"quantity`":`"1`"}]" })
        $null = Find-InCart "Той самий сеанс" $sid
        $auth2 = Invoke-Brain POST "auth" @{ login = $Login.Trim(); password = (Get-Md5Hex (ConvertFrom-Secret $Password)) }
        $sid2 = $auth2.result
        $log["sameSid"] = ($sid2 -eq $sid)
        $null = Find-InCart "Новий вхід" $sid2
        $null = Find-InCart "Перший сеанс після нового входу" $sid
        $stocks = Invoke-Brain GET "stocks/$sid2" $null
        Add-Log "Склади" $stocks
        if ("$($stocks.status)" -eq "1") {
            $ids = (@($stocks.result) | ForEach-Object { $_.stockID }) -join ","
            $time = Invoke-Brain GET "delivery_time/$id/$ids/$sid2" $null
            Add-Log "Термін доставки" $time
            # Помилка 26 на весь перелік: питаємо по одному складу, щоб побачити, які Brain приймає.
            if ("$($time.error_code)" -eq "26") {
                $each = [ordered]@{}
                foreach ($st in @($stocks.result) | Select-Object -First 12) { $each["$($st.stockID)"] = Invoke-Brain GET "delivery_time/$id/$($st.stockID)/$sid2" $null }
                $log["Термін по складах"] = $each
                Write-Host ("  {0,-34} {1}" -f "Термін по одному складу", "відповіли $(@($each.Values | Where-Object { "$($_.status)" -eq "1" }).Count) з $($each.Count)")
            }
        }
        Save-Log
        Write-Host ""
        # Чи є наявність у списку товарів, а не лише в картці товару.
        $list = Invoke-Brain GET "products/$($product.result.categoryID)/$sid2`?limit=5" $null
        $log["Список"] = @($list.result.list | Select-Object -First 5 | Select-Object $keep)
        Save-Log
        Write-Host "Товар лежить у кошику. Стежу $([int]($PauseSeconds / 60)) хв, потім заберу його сам. Вікно не закривайте."
        Write-Host "Відкрийте за цей час сторінку сайту Brain: буде видно, чи зникне товар."
        # Стежимо за кошиком і записуємо кожну зміну з часом. Файл cart-cmd.txt зі словом add або del повторює дію з цим самим товаром.
        $changes = New-Object Collections.ArrayList
        $log["Зміни"] = $changes
        $cmd = Join-Path $dir "cart-cmd.txt"
        if (Test-Path $cmd) { Remove-Item $cmd }
        function Add-Change([string]$text) { $null = $changes.Add("$((Get-Date).ToString('HH:mm:ss')) $text"); Write-Host "  $($changes[-1])"; Save-Log }
        $was = ""; $end = (Get-Date).AddSeconds($PauseSeconds)
        while ((Get-Date) -lt $end) {
            if (Test-Path $cmd) {
                $do = "$(Get-Content $cmd -TotalCount 1)".Trim(); Remove-Item $cmd
                if ($do -eq "add") { $done = Invoke-Brain POST "order/$sid" @{ data = "[{`"productID`":`"$id`",`"quantity`":`"1`"}]" }; Add-Change "додаю знову: $(Format-Result $done)" }
                elseif ($do -eq "del") { $done = Invoke-Brain POST "order/delete/$sid" @{ data = "[{`"productID`":`"$id`"}]" }; Add-Change "видаляю: $(Format-Result $done)" }
                elseif ($do -eq "stop") { break }
            }
            $r = Invoke-Brain GET "order/$sid" $null
            $rows = @($r.result | Where-Object { $_ })
            $now = if ("$($r.status)" -ne "1") { Format-Result $r } else { "позицій: $($rows.Count), цей товар: $(if ($rows | Where-Object { "$($_.productID)" -eq $id }) { 'є' } else { 'немає' })" }
            if ($now -ne $was) { Add-Change $now; $was = $now }
            Start-Sleep -Seconds 3
        }
    } finally {
        foreach ($s in @($sid, $sid2) | Where-Object { $_ } | Select-Object -Unique) {
            $null = Invoke-Brain POST "order/delete/$s" @{ data = "[{`"productID`":`"$id`"}]" }
            $left = Find-InCart "Після видалення" $s
            if ($left) { Write-Host "Увага: товар $($product.result.product_code) лишився в кошику. Видаліть його на сайті або в додатку." }
            $null = Invoke-Brain POST "logout/$s" @{}
        }
        Save-Log
    }
    Write-Host "ГОТОВО. Пароля в результаті немає."
    exit 0
}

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

if ($SaveOrders) {
    $dir = Join-Path (Split-Path $PSScriptRoot) ".local"
    New-Item -ItemType Directory -Force $dir | Out-Null
    # Байти відповіді без змін. На екран виводимо лише розмір і код помилки.
    function Get-Raw([string]$Path) {
        Start-Sleep -Milliseconds 400
        try { return ,(Invoke-WebRequest -UseBasicParsing -Uri "$Api/$Path" -TimeoutSec 180).RawContentStream.ToArray() }
        catch { Write-Host "  Не вдалося: $($_.Exception.Message)"; return ,([byte[]]@()) }
    }
    function Save-Raw([string]$Name, [string]$Path, [string]$FileName) {
        $bytes = Get-Raw $Path
        $text = [Text.Encoding]::UTF8.GetString($bytes)
        if ($text -match '"error_code"\s*:\s*"?(\d+)') { Write-Host ("  {0,-29} Brain відповів помилкою {1}" -f $Name, $Matches[1]); return }
        if ($bytes.Length) { [IO.File]::WriteAllBytes((Join-Path $dir $FileName), $bytes); Write-Host ("  {0,-29} збережено {1} байтів" -f $Name, $bytes.Length) }
    }
    $now = (Get-Date).ToString("dd.MM.yyyy")
    $d90 = (Get-Date).AddDays(-89).ToString("dd.MM.yyyy"); $d30 = (Get-Date).AddDays(-29).ToString("dd.MM.yyyy")
    Save-Raw "Зразок замовлень" "orders/$sid`?date_start=$d90&date_finish=$now&limit=100&offset=0" "orders-api.json"
    Save-Raw "Зразок картки клієнта" "report/client_card/$sid`?date_from=$d30&date_to=$now" "client-card-api.json"
    $xls = Get-Raw "report/postal_declarations/$sid`?date_from=$d30&date_to=$now&file_type=xls"
    $head = [BitConverter]::ToString($xls, 0, [Math]::Min(4, $xls.Length))
    $kind = switch -Regex ($head) { "^D0-CF" { "файл xls" } "^50-4B" { "файл xlsx" } "^7B" { "відповідь JSON: " + ([Text.Encoding]::UTF8.GetString($xls, 0, [Math]::Min(120, $xls.Length))) } "^$" { "порожньо" } default { "інший вміст, починається з $head" } }
    Write-Host ("  {0,-29} {1}, {2} байтів" -f "Excel поштових декларацій", $kind, $xls.Length)
    Write-Host ""
}

$to = (Get-Date).ToString("dd.MM.yyyy"); $from = (Get-Date).AddDays(-30).ToString("dd.MM.yyyy")
$period = "date_start=$from&date_finish=$to"
$years = "date_start=$((Get-Date).AddDays(-729).ToString('dd.MM.yyyy'))&date_finish=$to"
# Два слова окремо, так їх шукає додаток. Записів має бути не більше, ніж за одним словом; якщо стільки, як в усьому каталозі, Brain такого пошуку не розуміє.
$words = [Uri]::EscapeDataString('{"and":["ssd","kingston"]}')
$checks = [ordered]@{
    "Замовлення за 30 днів"        = "orders/$sid`?limit=1&$period"
    "Замовлення без фільтрів"      = "orders/$sid"
    "  чернетки"                   = "orders/$sid`?type=new&limit=1&$period"
    "  рахунки"                    = "orders/$sid`?type=invoice&limit=1&$period"
    "  сформовані рахунки"         = "orders/$sid`?type=quotation&limit=1&$period"
    "  бронь"                      = "orders/$sid`?type=reserved&limit=1&$period"
    "  відвантаження"              = "orders/$sid`?type=ordered&limit=1&$period"
    "  відвантаження, передоплата" = "orders/$sid`?type=prepaid&limit=1&$period"
    "Замовлення за два роки"       = "orders/$sid`?limit=1&$years"
    "Звіт: картка клієнта"         = "report/client_card/$sid"
    "Звіт: поштові декларації"     = "report/postal_declarations/$sid"
    "Звіт: резерви"                = "report/reserves/$sid"
    "Звіт: замовлення, логістика"  = "report/order_report_logistics/$sid"
    "Звіт: залишки відвантажень"   = "report/shipment_balance_short/$sid"
    "Звіт: безготівка"             = "report/payments/$sid"
    "Кошик"                        = "order/$sid"
    "Каталог"                      = "categories/$sid"
    "Товари"                       = "products/1/$sid`?limit=1"
    "  пошук за словом"            = "products/1/$sid`?limit=1&search=ssd"
    "  пошук за двома словами"     = "products/1/$sid`?limit=1&lang=ua&search=$words"
    "  пошук за фразою"            = "products/1/$sid`?limit=1&search=ssd%20kingston"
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
