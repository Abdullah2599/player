# Generates the deterministic Cinema Player launcher icon and Android TV banner.
# Run from any directory: powershell.exe -NoProfile -File mobile/branding/generate-brand-assets.ps1
Add-Type -AssemblyName System.Drawing
$ErrorActionPreference = 'Stop'

function New-RoundedPath([float]$x, [float]$y, [float]$w, [float]$h, [float]$r) {
    $path = New-Object System.Drawing.Drawing2D.GraphicsPath
    $d = $r * 2
    $path.AddArc($x, $y, $d, $d, 180, 90)
    $path.AddArc($x + $w - $d, $y, $d, $d, 270, 90)
    $path.AddArc($x + $w - $d, $y + $h - $d, $d, $d, 0, 90)
    $path.AddArc($x, $y + $h - $d, $d, $d, 90, 90)
    $path.CloseFigure()
    return $path
}

function Draw-Mark($g, [float]$x, [float]$y, [float]$size) {
    $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
    $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality

    $back = New-RoundedPath $x $y $size $size ($size * 0.23)
    $rect = New-Object System.Drawing.RectangleF($x, $y, $size, $size)
    $bg = New-Object System.Drawing.Drawing2D.LinearGradientBrush($rect,
        [System.Drawing.Color]::FromArgb(255, 35, 38, 49),
        [System.Drawing.Color]::FromArgb(255, 12, 13, 18), 45)
    $g.FillPath($bg, $back)

    $cx = $x + $size * 0.50
    $cy = $y + $size * 0.50
    $r = $size * 0.30
    $orb = New-Object System.Drawing.RectangleF(($cx - $r), ($cy - $r), ($r * 2), ($r * 2))
    $orbBrush = New-Object System.Drawing.Drawing2D.LinearGradientBrush($orb,
        [System.Drawing.Color]::FromArgb(255, 255, 191, 92),
        [System.Drawing.Color]::FromArgb(255, 246, 94, 60), 35)
    $g.FillEllipse($orbBrush, $orb)

    # White play triangle, slightly optically centred.
    $points = [System.Drawing.PointF[]]@(
        (New-Object System.Drawing.PointF(($cx - $size * 0.075), ($cy - $size * 0.125))),
        (New-Object System.Drawing.PointF(($cx - $size * 0.075), ($cy + $size * 0.125))),
        (New-Object System.Drawing.PointF(($cx + $size * 0.135), $cy))
    )
    $white = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::White)
    $g.FillPolygon($white, $points)

    # Film perforations suggest a cinema frame without tiny text.
    $hole = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(110, 13, 14, 18))
    for ($i = 0; $i -lt 4; $i++) {
        $hx = $x + $size * (0.17 + $i * 0.175)
        $g.FillRectangle($hole, $hx, ($y + $size * 0.09), ($size * 0.085), ($size * 0.035))
    }

    $bg.Dispose(); $orbBrush.Dispose(); $white.Dispose(); $hole.Dispose(); $back.Dispose()
}

function Save-Png($bitmap, [string]$path) {
    $dir = Split-Path -Parent $path
    if (!(Test-Path $dir)) { New-Item -ItemType Directory -Path $dir | Out-Null }
    $bitmap.Save($path, [System.Drawing.Imaging.ImageFormat]::Png)
}

$root = Join-Path $PSScriptRoot '..\app\src\main\res'
$root = (Resolve-Path $root).Path

# Launcher icon: crisp at 48dp and larger TV launcher tiles.
$master = New-Object System.Drawing.Bitmap(1024, 1024, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
$mg = [System.Drawing.Graphics]::FromImage($master)
$mg.Clear([System.Drawing.Color]::Transparent)
Draw-Mark $mg 0 0 1024

$densities = @{ 'mdpi' = 48; 'hdpi' = 72; 'xhdpi' = 96; 'xxhdpi' = 144; 'xxxhdpi' = 192 }
foreach ($entry in $densities.GetEnumerator()) {
    $size = [int]$entry.Value
    $out = New-Object System.Drawing.Bitmap($size, $size, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $og = [System.Drawing.Graphics]::FromImage($out)
    $og.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $og.DrawImage($master, 0, 0, $size, $size)
    Save-Png $out (Join-Path $root ("mipmap-{0}\ic_launcher.png" -f $entry.Key))
    $og.Dispose(); $out.Dispose()
}
$mg.Dispose(); $master.Dispose()

# Android TV home banner: 320 x 180 dp (640 x 360 px in the xhdpi bucket).
$banner = New-Object System.Drawing.Bitmap(640, 360, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
$g = [System.Drawing.Graphics]::FromImage($banner)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.TextRenderingHint = [System.Drawing.Text.TextRenderingHint]::AntiAliasGridFit
$g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
$rect = New-Object System.Drawing.RectangleF(0, 0, 640, 360)
$gradient = New-Object System.Drawing.Drawing2D.LinearGradientBrush($rect,
    [System.Drawing.Color]::FromArgb(255, 25, 27, 36),
    [System.Drawing.Color]::FromArgb(255, 10, 11, 16), 25)
$g.FillRectangle($gradient, $rect)

Draw-Mark $g 34 62 232

$fontBold = New-Object System.Drawing.Font('Segoe UI', 59, [System.Drawing.FontStyle]::Bold, [System.Drawing.GraphicsUnit]::Pixel)
$fontSmall = New-Object System.Drawing.Font('Segoe UI', 19, [System.Drawing.FontStyle]::Regular, [System.Drawing.GraphicsUnit]::Pixel)
$white = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255, 247, 248, 250))
$amber = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255, 255, 177, 78))
$muted = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255, 166, 171, 185))
$g.DrawString('CINEMA', $fontBold, $white, 286, 78)
$g.DrawString('PLAYER', $fontBold, $amber, 286, 145)
$g.DrawString('LOCAL MEDIA  /  DOLBY  /  DTS', $fontSmall, $muted, 290, 232)

Save-Png $banner (Join-Path $root 'drawable-xhdpi\tv_banner.png')
$g.Dispose(); $banner.Dispose()
$fontBold.Dispose(); $fontSmall.Dispose(); $white.Dispose(); $amber.Dispose(); $muted.Dispose(); $gradient.Dispose()
Write-Output "Cinema Player brand assets written to $root"
