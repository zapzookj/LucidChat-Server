# docs/68 — 원본 PNG를 비교 시트용 JPEG(긴 변 1280, q85)로 변환. 커밋 용량 절감용(원본은 커밋하지 않는다).
# ⚠ 이 PC는 실행 정책 때문에 `powershell -File`로 .ps1 실행이 막힌다 — 본문을 PowerShell 세션에 인라인으로 붙여 실행했다(param 대신 변수 직접 지정).
# RGBA 참조 스프라이트는 흰 배경에 합성한다(브라우저에서 검은 배경으로 보이는 것 방지).
# 사용: powershell -File to_jpeg.ps1 <srcDir> <dstDir> [maxEdge]
param([string]$src, [string]$dst, [int]$maxEdge = 1280)
Add-Type -AssemblyName System.Drawing
New-Item -ItemType Directory -Force $dst | Out-Null
$codec = [System.Drawing.Imaging.ImageCodecInfo]::GetImageEncoders() | Where-Object { $_.MimeType -eq 'image/jpeg' }
$ep = New-Object System.Drawing.Imaging.EncoderParameters(1)
$ep.Param[0] = New-Object System.Drawing.Imaging.EncoderParameter([System.Drawing.Imaging.Encoder]::Quality, [long]85)
Get-ChildItem $src -Filter *.png | ForEach-Object {
  $img = [System.Drawing.Image]::FromFile($_.FullName)
  $scale = [Math]::Min(1.0, $maxEdge / [Math]::Max($img.Width, $img.Height))
  $w = [int]($img.Width * $scale); $h = [int]($img.Height * $scale)
  $bmp = New-Object System.Drawing.Bitmap($w, $h)
  $g = [System.Drawing.Graphics]::FromImage($bmp)
  $g.Clear([System.Drawing.Color]::White)
  $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
  $g.DrawImage($img, 0, 0, $w, $h)
  $out = Join-Path $dst ($_.BaseName + '.jpg')
  $bmp.Save($out, $codec, $ep)
  $g.Dispose(); $bmp.Dispose(); $img.Dispose()
  Write-Output "$out ${w}x${h}"
}
