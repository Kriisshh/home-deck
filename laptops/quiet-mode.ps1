# Home Deck quiet mode for laptops: from 22:00 to 05:30 the laptop switches to a "Home Deck Quiet"
# power plan (processor capped at 30%, no turbo boost, passive cooling so it slows down before it
# spins the fan up, screen off after a minute, never sleeps so it stays reachable). At 05:30 it goes
# back to the plan it used before. Run once as Administrator to install; it then runs itself from a
# scheduled task (at 22:00, 05:30, and at startup, which re-applies whichever mode the time calls for).
#   quiet-mode.ps1            install (or update)
#   quiet-mode.ps1 auto       pick the mode for the current time (what the task runs)
#   quiet-mode.ps1 on|off     force quiet / normal now
#   quiet-mode.ps1 uninstall  remove the task and plan, restore the normal plan
param([string]$Mode = 'install', [string]$Start = '22:00', [string]$End = '05:30')

$Dir = 'C:\ProgramData\HomeDeck'
$QuietGuid = '6f9b2c1e-4d7a-4b8e-9c3f-0a1b2c3d4e5f'
$Balanced = '381b4222-f694-41f0-9685-ff5bb260df2e'
$DayFile = "$Dir\day-plan.txt"
$Task = 'Home Deck Quiet Mode'

function Active { (powercfg /getactivescheme) -replace '.*GUID: ([0-9a-f-]+).*', '$1' }
function Log($m) { "$(Get-Date -Format s) $m" | Add-Content "$Dir\quiet-mode.log" }

function Set-Quiet {
    $now = Active
    if ($now -ne $QuietGuid) { Set-Content $DayFile $now } # remember the daytime plan
    powercfg /setactive $QuietGuid
    Log 'quiet on'
}

function Set-Normal {
    $day = if (Test-Path $DayFile) { (Get-Content $DayFile).Trim() } else { $Balanced }
    if (-not (powercfg /list | Select-String $day)) { $day = $Balanced }
    powercfg /setactive $day
    Log "quiet off ($day)"
}

function In-QuietHours {
    $t = (Get-Date).TimeOfDay
    $s = [TimeSpan]::Parse($Start); $e = [TimeSpan]::Parse($End)
    if ($s -lt $e) { $t -ge $s -and $t -lt $e } else { $t -ge $s -or $t -lt $e }
}

function Build-Plan {
    if (-not (powercfg /list | Select-String $QuietGuid)) {
        powercfg /duplicatescheme $Balanced $QuietGuid | Out-Null
    }
    powercfg /changename $QuietGuid 'Home Deck Quiet' 'Night mode: slow and silent, stays on and reachable.'
    $cpu = '54533251-82be-4824-96c1-47b60b740d00'
    foreach ($ac in '/setacvalueindex', '/setdcvalueindex') {
        powercfg $ac $QuietGuid $cpu 'bc5038f7-23e0-4960-96da-33abaf5935ec' 30   # max processor state %
        powercfg $ac $QuietGuid $cpu '893dee8e-2bef-41e0-89c6-b55d0929964c' 5    # min processor state %
        powercfg $ac $QuietGuid $cpu 'be337238-0d82-4146-a960-4f3749d470c7' 0    # turbo boost: off
        powercfg $ac $QuietGuid $cpu '94d3a615-a899-4ac5-ae2b-e4d8f634367f' 0    # cooling: passive
        powercfg $ac $QuietGuid '7516b95f-f776-4464-8c53-06167f40cc99' '3c0bc021-c8a8-4e07-a973-6b14cbcb2b7e' 60  # screen off after 60 s
        powercfg $ac $QuietGuid '238c9fa8-0aad-41ed-83f4-97be242c8f20' '29f6c1db-86da-48c5-9fdb-f2b67b1f44da' 0   # never sleep
        powercfg $ac $QuietGuid '238c9fa8-0aad-41ed-83f4-97be242c8f20' '9d7815a6-7ee4-497e-8888-515a05f02364' 0   # never hibernate
    }
}

switch ($Mode) {
    'on' { Set-Quiet }
    'off' { Set-Normal }
    'auto' { if (In-QuietHours) { if ((Active) -ne $QuietGuid) { Set-Quiet } } elseif ((Active) -eq $QuietGuid) { Set-Normal } }
    'uninstall' {
        if ((Active) -eq $QuietGuid) { Set-Normal }
        Unregister-ScheduledTask -TaskName $Task -Confirm:$false -ErrorAction SilentlyContinue
        powercfg /delete $QuietGuid
        'Quiet mode removed.'
    }
    default {
        New-Item -ItemType Directory -Force $Dir | Out-Null
        if ($PSCommandPath -and $PSCommandPath -ne "$Dir\quiet-mode.ps1") { Copy-Item $PSCommandPath "$Dir\quiet-mode.ps1" -Force }
        Build-Plan
        $a = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$Dir\quiet-mode.ps1`" auto -Start $Start -End $End"
        $triggers = @((New-ScheduledTaskTrigger -Daily -At $Start), (New-ScheduledTaskTrigger -Daily -At $End), (New-ScheduledTaskTrigger -AtStartup))
        $s = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
        Register-ScheduledTask -TaskName $Task -Action $a -Trigger $triggers -Settings $s -User 'SYSTEM' -RunLevel Highest -Force | Out-Null
        & "$Dir\quiet-mode.ps1" auto -Start $Start -End $End
        "Installed: quiet $Start-$End. Active plan now: $((powercfg /getactivescheme) -replace '.*\((.*)\).*', '$1')"
    }
}
