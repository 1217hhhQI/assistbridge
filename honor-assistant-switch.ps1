<#
  Switch the default Android "digital assistant" on an Honor (MagicOS 10) device.
  Requires: adb on PATH (or -Adb), and AssistBridge's Shizuku-based
  KEYCODE_ASSIST injection active (invoke_hivoice_keypress_type = none).

  Usage:
    .\honor-assistant-switch.ps1 status
    .\honor-assistant-switch.ps1 chatgpt | claude | google | muse | yoyo
#>
param(
  [ValidateSet('status','chatgpt','claude','google','muse','yoyo')]
  [string]$Target = 'status',
  [string]$Adb = 'adb'
)
$ErrorActionPreference = 'Stop'

$devices = & $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' }
if (-not $devices) { throw 'no device: enable wireless debugging and run "adb connect <ip>:<port>" first' }
$serial = ($devices | Select-Object -First 1) -split "`t" | Select-Object -First 1
Write-Host "device: $serial"

function Sh([string]$cmd) { & $Adb -s $serial shell $cmd }

$map = @{
  chatgpt = @{ role='com.openai.chatgpt';                      svc='com.openai.chatgpt/com.openai.feature.assistant.impl.AssistantVoiceInteractionService' }
  claude  = @{ role='com.anthropic.claude';                    svc='com.anthropic.claude/com.anthropic.claude.bell.assist.ClaudeVoiceInteractionService' }
  google  = @{ role='com.google.android.googlequicksearchbox'; svc='com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService' }
  muse    = @{ role='com.facebook.aura';                       svc='com.facebook.aura/com.facebook.aura.assist.HatchVoiceInteractionService' }
  yoyo    = @{ role='com.hihonor.magicvoice';                  svc='com.hihonor.magicvoice/com.hihonor.magicvoice.voiceui.service.MagicVoiceInteractionService' }
}

function Show-Status {
  Write-Host '--- role holder ---';                  Sh 'cmd role get-role-holders android.app.role.ASSISTANT'
  Write-Host '--- voice_interaction_service ---';   Sh 'settings get secure voice_interaction_service'
  Write-Host '--- assistant ---';                    Sh 'settings get secure assistant'
  Write-Host '--- dumpsys voiceinteraction ---';     Sh "dumpsys voiceinteraction | grep -E 'mComponent|mBound'"
  Write-Host '--- keypress type ---';                Sh 'settings get secure invoke_hivoice_keypress_type'
}

if ($Target -eq 'status') { Show-Status; return }

$t = $map[$Target]
$cur = (Sh 'cmd role get-role-holders android.app.role.ASSISTANT') -join "`n"
foreach ($line in ($cur -split "`r?`n" | Where-Object { $_.Trim() -ne '' })) {
  $p = $line.Trim()
  if ($p -ne $t.role) { Sh "cmd role remove-role-holder android.app.role.ASSISTANT $p" }
}
Sh "cmd role add-role-holder android.app.role.ASSISTANT $($t.role)"
Sh "settings put secure voice_interaction_service $($t.svc)"
Sh "settings put secure assistant $($t.svc)"
if ($Target -eq 'yoyo') { Sh 'settings put secure invoke_hivoice_keypress_type power' }
else                    { Sh 'settings put secure invoke_hivoice_keypress_type none' }

Start-Sleep -Milliseconds 800
Write-Host ''
Write-Host "==> switched to $Target"
Show-Status
