# =============================================================================
# Move-out (batch 38: notice, approval, settlement bill, deposit refunds, Force Vacate)
# and room change (batch 39) - live API test (PowerShell 5.1+)
#
# Needs the backend running from backend\ with APP_ENV=local and
# AUTH_ENFORCED=true (or unset). OTP codes are read from backend\logs\rent-erp.log,
# where the local OTP sender writes them.
#
# Run from the repository root:
#   powershell -ExecutionPolicy Bypass -File docs\api-tests\MoveOut\moveout_test.ps1
# Uses fresh random phone numbers, so it can be re-run without resetting the DB.
# =============================================================================
param(
    [string]$BaseUrl = 'http://localhost:8080/api/v1',
    [string]$LogFile = (Join-Path $PSScriptRoot '..\..\..\backend\logs\rent-erp.log')
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$client = New-Object System.Net.Http.HttpClient
$script:pass = 0
$script:fail = 0

function Call([string]$method, [string]$path, $body = $null, [string]$token = $null, [string]$raw = $null) {
    $req = New-Object System.Net.Http.HttpRequestMessage ([System.Net.Http.HttpMethod]::new($method)), ($BaseUrl + $path)
    if ($token) { $req.Headers.Authorization = New-Object System.Net.Http.Headers.AuthenticationHeaderValue('Bearer', $token) }
    if ($raw) {
        $req.Content = New-Object System.Net.Http.StringContent($raw, [System.Text.Encoding]::UTF8, 'application/json')
    } elseif ($body -ne $null) {
        $json = $body | ConvertTo-Json -Depth 6 -Compress
        $req.Content = New-Object System.Net.Http.StringContent($json, [System.Text.Encoding]::UTF8, 'application/json')
    }
    $res = $null
    $why = ''
    try { $res = $client.SendAsync($req).Result } catch { $e = $_.Exception; while ($e.InnerException) { $e = $e.InnerException }; $why = $e.Message }
    if ($res -eq $null) { throw ('No response from ' + $BaseUrl + ' (' + $why + '). Start the backend in its own window (cd backend; mvn spring-boot:run), wait for "Started RentErpApplication", then run this script in a second window.') }
    $text = $res.Content.ReadAsStringAsync().Result
    $parsed = $null
    if ($text) { try { $parsed = $text | ConvertFrom-Json } catch { } }
    return [pscustomobject]@{ Status = [int]$res.StatusCode; Body = $parsed; Raw = $text }
}

function Check([string]$name, $res, [int]$expected, [string]$code = $null) {
    $ok = ($res.Status -eq $expected)
    if ($ok -and $code) { $ok = ($res.Body.code -eq $code) }
    if ($ok) { $script:pass++; Write-Host ('PASS  ' + $name) -ForegroundColor Green }
    else {
        $script:fail++
        Write-Host ('FAIL  ' + $name + '  (expected ' + $expected + ' ' + $code + ', got ' + $res.Status + ' ' + $res.Body.code + ')') -ForegroundColor Red
        if ($res.Raw) { Write-Host ('      ' + $res.Raw) }
    }
}

# A check on a value rather than a response.
function Assert([string]$name, [bool]$condition, [string]$detail = '') {
    if ($condition) { $script:pass++; Write-Host ('PASS  ' + $name) -ForegroundColor Green }
    else { $script:fail++; Write-Host ('FAIL  ' + $name + '  ' + $detail) -ForegroundColor Red }
}

function NewPhone { return '98' + (Get-Random -Minimum 10000000 -Maximum 99999999) }

function OtpFromLog([string]$phone, [string]$purpose) {
    Start-Sleep -Milliseconds 400
    $pattern = 'DEV OTP for ' + $phone + ' \(' + $purpose + '\): (\d{6})'
    $hit = Select-String -Path $LogFile -Pattern $pattern | Select-Object -Last 1
    if (-not $hit) { throw ('No OTP for ' + $phone + ' in ' + $LogFile + ' - is APP_ENV=local?') }
    return $hit.Matches[0].Groups[1].Value
}

function Register([string]$phone, [string]$email, [string]$role) {
    $c = Call POST '/auth/otp/request' @{ phone = $phone; purpose = 'SIGNUP' }
    $code = OtpFromLog $phone 'SIGNUP'
    $v = Call POST '/auth/otp/verify' @{ verificationId = $c.Body.data.verificationId; code = $code }
    return Call POST '/auth/register' @{ name = 'Test ' + $role; phone = $phone; email = $email; password = 'rentlo123';
        role = $role; preferredLanguage = 'en'; verificationToken = $v.Body.data.verificationToken }
}

if (-not (Test-Path $LogFile)) { throw ('Log file not found: ' + $LogFile) }
$run = Get-Random -Minimum 100000 -Maximum 999999
# Wait for the backend (it can take a minute after 'mvn spring-boot:run').
$healthUrl = ($BaseUrl -replace '/api/v1$', '') + '/actuator/health'
$up = $false
for ($t = 0; $t -lt 45 -and -not $up; $t++) {
    try { $h = $client.GetAsync($healthUrl).Result; if ($h -and [int]$h.StatusCode -eq 200) { $up = $true } } catch { }
    if (-not $up) { if ($t -eq 0) { Write-Host 'Waiting for the backend at' $healthUrl '...' }; Start-Sleep -Seconds 2 }
}
if (-not $up) { throw ('The backend is not answering at ' + $healthUrl + ' after 90 seconds. Start it in its own window (cd backend; mvn spring-boot:run) and keep that window open.') }
Write-Host ('Run ' + $run + ' against ' + $BaseUrl)

function Upload([byte[]]$bytes, [string]$name, [string]$purpose, [string]$propertyId, [string]$token, [string]$part = 'file') {
    $url = $BaseUrl + '/files?purpose=' + $purpose
    if ($propertyId) { $url += '&propertyId=' + $propertyId }
    $req = New-Object System.Net.Http.HttpRequestMessage ([System.Net.Http.HttpMethod]::Post), $url
    if ($token) { $req.Headers.Authorization = New-Object System.Net.Http.Headers.AuthenticationHeaderValue('Bearer', $token) }
    $form = New-Object System.Net.Http.MultipartFormDataContent
    $content = New-Object System.Net.Http.ByteArrayContent(,$bytes)
    $content.Headers.ContentType = [System.Net.Http.Headers.MediaTypeHeaderValue]::Parse('application/octet-stream')
    $form.Add($content, $part, $name)
    $req.Content = $form
    $res = $null
    $why = ''
    try { $res = $client.SendAsync($req).Result } catch { $e = $_.Exception; while ($e.InnerException) { $e = $e.InnerException }; $why = $e.Message }
    if ($res -eq $null) { throw ('No response from ' + $BaseUrl + ' (' + $why + '). Start the backend in its own window (cd backend; mvn spring-boot:run), wait for "Started RentErpApplication", then run this script in a second window.') }
    $text = $res.Content.ReadAsStringAsync().Result
    $parsed = $null
    if ($text) { try { $parsed = $text | ConvertFrom-Json } catch { } }
    return [pscustomobject]@{ Status = [int]$res.StatusCode; Body = $parsed; Raw = $text }
}

function CallKey([string]$path, $body, [string]$token, [string]$key) {
    $req = New-Object System.Net.Http.HttpRequestMessage ([System.Net.Http.HttpMethod]::Post), ($BaseUrl + $path)
    $req.Headers.Authorization = New-Object System.Net.Http.Headers.AuthenticationHeaderValue('Bearer', $token)
    $req.Headers.Add('Idempotency-Key', $key)
    $req.Content = New-Object System.Net.Http.StringContent(($body | ConvertTo-Json -Depth 6), [System.Text.Encoding]::UTF8, 'application/json')
    $res = $client.SendAsync($req).Result
    $text = $res.Content.ReadAsStringAsync().Result
    $parsed = $null
    if ($text) { try { $parsed = $text | ConvertFrom-Json } catch { } }
    return [pscustomobject]@{ Status = [int]$res.StatusCode; Body = $parsed; Raw = $text }
}
function BillNow([string]$id, [string]$token) { return (Call GET ('/tenant-bills/' + $id) $null $token).Body.data }
$png = New-Object byte[] 512
$sig = 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
for ($i = 0; $i -lt 8; $i++) { $png[$i] = [byte]$sig[$i] }

# --- Setup: C in 101 (Rs 10000, deposit 15000), D in 102 (Rs 8000, no deposit); May billed --
$regA = Register (NewPhone) ('oa' + $run + '@test.np') 'LANDLORD'
$regB = Register (NewPhone) ('ob' + $run + '@test.np') 'LANDLORD'
$regC = Register (NewPhone) ('oc' + $run + '@test.np') 'TENANT'
$regD = Register (NewPhone) ('od' + $run + '@test.np') 'TENANT'
$A = $regA.Body.data.accessToken; $B = $regB.Body.data.accessToken; $C = $regC.Body.data.accessToken; $D = $regD.Body.data.accessToken
$prop = (Call POST '/properties' @{ name = 'Move ' + $run; city = 'Dharan'; electricityBillingMode = 'FIXED_PER_TENANT' } $A).Body.data
$floorId = (Call POST '/floors' @{ propertyId = $prop.id; name = 'Ground'; floorNumber = 0 } $A).Body.data.id
$r101 = (Call POST '/rooms' @{ floorId = $floorId; name = '101' } $A).Body.data.id
$r102 = (Call POST '/rooms' @{ floorId = $floorId; name = '102' } $A).Body.data.id
function JoinRoom([string]$tok, [string]$roomId, [int]$rent) {
    $jrq = (Call POST ('/join/' + $prop.joinCode) @{ } $tok).Body.data
    $mid = (Call POST ('/join-requests/' + $jrq.id + '/accept') @{ startedAtBs = '2082-04-01' } $A).Body.data.id
    Call POST ('/memberships/' + $mid + '/room-assignments') @{ roomId = $roomId; effectiveFromBs = '2082-04-01'; monthlyRent = $rent } $A | Out-Null
    return $mid
}
$mC = JoinRoom $C $r101 10000
$mD = JoinRoom $D $r102 8000
Check 'setup: C deposit Rs 15000' (Call POST ('/memberships/' + $mC + '/deposit') @{ amount = 15000; currency = 'NPR'; receivedAtBs = '2082-04-01' } $A) 201
$runId = (CallKey ('/properties/' + $prop.id + '/billing-runs') @{ billingMonthBs = '2082-05'; periodStartBs = '2082-05-01'; periodEndBs = '2082-05-29'; generatedAtBs = '2082-05-29'; electricityFixedAmount = 500 } $A ([guid]::NewGuid().ToString())).Body.data.id
Check 'setup: May bills sent' (Call POST ('/billing-runs/' + $runId + '/confirm') @{ } $A) 200
$mayBills = @((Call GET ('/billing-runs/' + $runId + '/bills') $null $A).Body.data)
$billC = ($mayBills | Where-Object { $_.membershipId -eq $mC }).id
$billD = ($mayBills | Where-Object { $_.membershipId -eq $mD }).id
$today = (Call GET '/dashboard' $null $A).Body.data.todayBs
Assert 'setup: bills Rs 10500 and Rs 8500' (((BillNow $billC $A).totalDue -eq 10500) -and ((BillNow $billD $A).totalDue -eq 8500))

# --- Notice ----------------------------------------------------------------------------
$n = Call POST ('/memberships/' + $mC + '/move-out') @{ plannedMoveOutBs = $today; reason = 'Moving to Pokhara' } $C
Check 'tenant gives notice' $n 201
Assert 'by the tenant, short notice (under 30 days)' ($n.Body.data.requestedByTenant -and $n.Body.data.shortNotice -and ($n.Body.data.status -eq 'NOTICE_GIVEN')) $n.Raw
Check 'second open notice -> 409' (Call POST ('/memberships/' + $mC + '/move-out') @{ plannedMoveOutBs = $today } $C) 409 'MOVE_OUT_PENDING'
Check 'other owner cannot give notice -> 403' (Call POST ('/memberships/' + $mD + '/move-out') @{ plannedMoveOutBs = $today } $B) 403 'FORBIDDEN'
Check 'other tenant cannot give notice for C -> 403' (Call POST ('/memberships/' + $mC + '/move-out') @{ plannedMoveOutBs = $today } $D) 403 'FORBIDDEN'
Check 'date in the past -> 400' (Call POST ('/memberships/' + $mD + '/move-out') @{ plannedMoveOutBs = '2080-01-01' } $D) 400 'DATE_IN_PAST'
$pv = (Call GET ('/memberships/' + $mC + '/move-out') $null $A).Body.data
Assert 'owner preview: owes 10500, deposit 15000' (($pv.previewOutstanding -eq 10500) -and ($pv.previewDeposit -eq 15000) -and ($pv.tenantName -eq 'Test TENANT') -and ($pv.rooms -eq '101')) ($pv | ConvertTo-Json)
Check 'tenant withdraws the notice' (Call POST ('/move-outs/' + $n.Body.data.id + '/cancel') @{ } $C) 200
$n2 = Call POST ('/memberships/' + $mC + '/move-out') @{ plannedMoveOutBs = $today } $C
Check 'tenant gives notice again' $n2 201
$moC = $n2.Body.data.id

# --- Batch 38: owner approves C's request (Path A: before this month ends) ---------------
Check 'tenant cannot approve -> 403' (Call POST ('/move-outs/' + $moC + '/approve') @{ } $C) 403 'FORBIDDEN'
$ap = Call POST ('/move-outs/' + $moC + '/approve') @{ } $A
Check 'owner approves C' $ap 200
Assert 'approved on Path A' (($ap.Body.data.status -eq 'APPROVED' -or $ap.Body.data.status -eq 'VACATED') -and ($ap.Body.data.path -eq 'A')) $ap.Raw

# --- Settlement guards --------------------------------------------------------------------
Check 'tenant cannot generate the settlement -> 403' (Call POST ('/move-outs/' + $moC + '/settlement/generate') @{ } $C) 403 'FORBIDDEN'
Check 'other owner cannot open the settlement -> 403' (Call GET ('/move-outs/' + $moC + '/settlement') $null $B) 403 'FORBIDDEN'
$proof = (Upload $png 'r.png' 'PAYMENT_PROOF' $prop.id $C).Body.data.id
$pp = (CallKey ('/tenant-bills/' + $billC + '/payment-proofs') @{ amount = 500; method = 'WALLET'; paidAtBs = $today; proofFileId = $proof } $C ([guid]::NewGuid().ToString())).Body.data
Check 'a waiting payment blocks the settlement bill -> 409' (Call POST ('/move-outs/' + $moC + '/settlement/generate') @{ } $A) 409 'PENDING_PAYMENTS'
Call POST ('/payments/' + $pp.id + '/reject') @{ reason = 'Not received' } $A | Out-Null

# --- Settlement bill: made once, sent once (CR-13); the deposit never pays it (CR-15) -------
Check 'owner adds a damage charge' (Call POST ('/move-outs/' + $moC + '/settlement/charges') @{ description = 'Broken window'; amount = 1000 } $A) 200
$st = (Call GET ('/move-outs/' + $moC + '/settlement') $null $A).Body.data
Assert 'settlement open, no meters (fixed electricity), carries the May bill' ($st.open -and (-not $st.subMetered) -and ($st.preview.carried -eq 10500)) ($st | ConvertTo-Json -Depth 5)
$g = Call POST ('/move-outs/' + $moC + '/settlement/generate') @{ } $A
Check 'owner makes the settlement bill (draft)' $g 200
Assert 'draft settlement bill' ($g.Body.data.bill.status -eq 'DRAFT') $g.Raw
$cf = Call POST ('/move-outs/' + $moC + '/settlement/confirm') @{ } $A
Check 'owner sends the settlement bill' $cf 200
$sb = $cf.Body.data.bill
Assert 'settlement bill issued and still owed (the deposit did not pay it)' (($sb.status -eq 'ISSUED') -and ($sb.balanceDue -gt 0)) $cf.Raw
Check 'sending again -> 409' (Call POST ('/move-outs/' + $moC + '/settlement/confirm') @{ } $A) 409
Assert 'May bill carried into the settlement bill' ((BillNow $billC $A).balanceDue -eq 0)
Assert 'deposit still held' ((Call GET ('/memberships/' + $mC + '/deposit') $null $A).Body.data.status -ne 'REFUNDED_PARTIAL')

# --- Deposit refund: owner starts, tenant approves or rejects (CR-24 / CR-28) ---------------
$dr = (Call GET ('/memberships/' + $mC + '/deposit-refunds') $null $A).Body.data
Assert 'refund can start, Rs 15000 refundable' ($dr.canStart -and ($dr.refundable -ge 15000)) ($dr | ConvertTo-Json -Depth 4)
Check 'tenant cannot start a refund -> 403' (Call POST ('/memberships/' + $mC + '/deposit-refunds') @{ amount = 100; method = 'CASH' } $C) 403 'FORBIDDEN'
$r1 = (Call POST ('/memberships/' + $mC + '/deposit-refunds') @{ amount = 5000; method = 'CASH'; note = 'Part one' } $A).Body.data
$rid = ($r1.refunds | Where-Object { $_.status -eq 'PENDING' }).id
Assert 'refund pending' ($rid -ne $null) ($r1 | ConvertTo-Json -Depth 4)
Check 'a second pending refund -> 409' (Call POST ('/memberships/' + $mC + '/deposit-refunds') @{ amount = 100; method = 'CASH' } $A) 409
Check 'owner cannot approve for the tenant -> 403' (Call POST ('/deposit-refunds/' + $rid + '/approve') @{ } $A) 403 'FORBIDDEN'
Check 'tenant approves the refund' (Call POST ('/deposit-refunds/' + $rid + '/approve') @{ } $C) 200
$r2 = (Call POST ('/memberships/' + $mC + '/deposit-refunds') @{ amount = 2000; method = 'BANK' } $A).Body.data
$rid2 = ($r2.refunds | Where-Object { $_.status -eq 'PENDING' }).id
Check 'tenant rejects the second refund' (Call POST ('/deposit-refunds/' + $rid2 + '/reject') @{ reason = 'Not received' } $C) 200
$dr2 = (Call GET ('/memberships/' + $mC + '/deposit-refunds') $null $C).Body.data
Assert 'Rs 5000 refunded, the rejected one kept in history' (($dr2.refunded -eq 5000) -and (@($dr2.refunds | Where-Object { $_.status -eq 'REJECTED' }).Count -eq 1)) ($dr2 | ConvertTo-Json -Depth 4)

# --- Batch 39: room change (CR-45, CR-46) -----------------------------------------------------
$r103 = (Call POST '/rooms' @{ floorId = $floorId; name = '103' } $A).Body.data.id
Check 'tenant cannot change rooms -> 403' (Call POST ('/memberships/' + $mD + '/room-changes') @{ removeRoomIds = @($r102); addRoomIds = @($r103); effectiveDateBs = $today } $D) 403 'FORBIDDEN'
Check 'removing the only room -> 400' (Call POST ('/memberships/' + $mD + '/room-changes') @{ removeRoomIds = @($r102); addRoomIds = @(); effectiveDateBs = $today } $A) 400 'KEEP_ONE_ROOM'
$rc = Call POST ('/memberships/' + $mD + '/room-changes') @{ removeRoomIds = @($r102); addRoomIds = @($r103); effectiveDateBs = $today } $A
Check 'owner moves D from 102 to 103' $rc 200
Assert 'rent kept, no meters to read (fixed electricity)' (($rc.Body.data.newRent -eq 8000) -and (@($rc.Body.data.meters).Count -eq 0) -and ($rc.Body.data.added[0].name -eq '103')) $rc.Raw
Assert 'tenant sees the room change' (@((Call GET ('/memberships/' + $mD + '/room-changes') $null $D).Body.data).Count -eq 1)
Check 'other owner cannot see it -> 403' (Call GET ('/memberships/' + $mD + '/room-changes') $null $B) 403 'FORBIDDEN'

# --- Force Vacate D (CR-47) -------------------------------------------------------------------
Check 'force vacate needs a reason -> 400' (Call POST ('/memberships/' + $mD + '/force-vacate') @{ vacateBs = $today } $A) 400
$fv = Call POST ('/memberships/' + $mD + '/force-vacate') @{ vacateBs = $today; reason = 'Rent unpaid' } $A
Check 'owner force-vacates D' $fv 201
Assert 'Force Vacate on Path A' (($fv.Body.data.kind -eq 'FORCE_VACATE') -and ($fv.Body.data.path -eq 'A')) $fv.Raw
Assert 'owner list shows the move-outs' (@((Call GET ('/properties/' + $prop.id + '/move-outs') $null $A).Body.data).Count -ge 2)

Write-Host ''
Write-Host ('Passed: ' + $script:pass + '   Failed: ' + $script:fail)
if ($script:fail -gt 0) { exit 1 }
