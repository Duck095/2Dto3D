$ErrorActionPreference = 'Stop'
$FixtureRoot = 'D:\2Dto3D\.test-environment\fixtures'
New-Item -ItemType Directory -Force -Path $FixtureRoot | Out-Null

function Get-Crc32([byte[]] $Bytes) {
    [uint32]$Crc = 4294967295
    foreach ($Byte in $Bytes) {
        $Crc = $Crc -bxor [uint32]$Byte
        for ($Bit = 0; $Bit -lt 8; $Bit++) {
            if (($Crc -band 1) -ne 0) { $Crc = ($Crc -shr 1) -bxor [uint32]3988292384 }
            else { $Crc = $Crc -shr 1 }
        }
    }
    return $Crc -bxor [uint32]4294967295
}

function Add-PngChunk([System.IO.Stream] $Stream, [string] $Type, [byte[]] $Data) {
    $Length = [BitConverter]::GetBytes([int]$Data.Length)
    [Array]::Reverse($Length)
    $TypeBytes = [Text.Encoding]::ASCII.GetBytes($Type)
    $Stream.Write($Length, 0, 4)
    $Stream.Write($TypeBytes, 0, $TypeBytes.Length)
    if ($Data.Length -gt 0) { $Stream.Write($Data, 0, $Data.Length) }
    $CrcInput = [byte[]]::new($TypeBytes.Length + $Data.Length)
    [Array]::Copy($TypeBytes, 0, $CrcInput, 0, $TypeBytes.Length)
    if ($Data.Length -gt 0) { [Array]::Copy($Data, 0, $CrcInput, $TypeBytes.Length, $Data.Length) }
    $CrcBytes = [BitConverter]::GetBytes([uint32](Get-Crc32 $CrcInput))
    if ([BitConverter]::IsLittleEndian) { [Array]::Reverse($CrcBytes) }
    $Stream.Write($CrcBytes, 0, 4)
}

function Write-SyntheticPng([string] $Path, [byte[]] $Rgba) {
    if (Test-Path -LiteralPath $Path) { return }
    $Width = 32; $Height = 32
    $Raw = [System.IO.MemoryStream]::new()
    for ($Y = 0; $Y -lt $Height; $Y++) {
        $Raw.WriteByte(0)
        for ($X = 0; $X -lt $Width; $X++) { $Raw.Write($Rgba, 0, 4) }
    }
    $Compressed = [System.IO.MemoryStream]::new()
    $Zlib = [System.IO.Compression.ZLibStream]::new($Compressed, [System.IO.Compression.CompressionLevel]::Optimal, $true)
    $RawBytes = $Raw.ToArray()
    $Zlib.Write($RawBytes, 0, $RawBytes.Length)
    $Zlib.Dispose()
    $Png = [System.IO.MemoryStream]::new()
    $Signature = [byte[]](137,80,78,71,13,10,26,10)
    $Png.Write($Signature, 0, $Signature.Length)
    $Ihdr = [byte[]]::new(13)
    $Dims = [BitConverter]::GetBytes([int]$Width); [Array]::Reverse($Dims); [Array]::Copy($Dims, 0, $Ihdr, 0, 4)
    $Dims = [BitConverter]::GetBytes([int]$Height); [Array]::Reverse($Dims); [Array]::Copy($Dims, 0, $Ihdr, 4, 4)
    $Ihdr[8] = 8; $Ihdr[9] = 6; $Ihdr[10] = 0; $Ihdr[11] = 0; $Ihdr[12] = 0
    Add-PngChunk $Png 'IHDR' $Ihdr
    Add-PngChunk $Png 'IDAT' $Compressed.ToArray()
    Add-PngChunk $Png 'IEND' ([byte[]]@())
    [System.IO.File]::WriteAllBytes($Path, $Png.ToArray())
    $Raw.Dispose(); $Compressed.Dispose(); $Png.Dispose()
}

function Write-SyntheticGlb([string] $Path) {
    if (Test-Path -LiteralPath $Path) { return }
    $Positions = [single[]]@(-0.5,-0.5,0, 0.5,-0.5,0, 0,0.5,0)
    $Binary = [System.IO.MemoryStream]::new()
    foreach ($Position in $Positions) { $Bytes = [BitConverter]::GetBytes([single]$Position); $Binary.Write($Bytes, 0, 4) }
    foreach ($Index in [uint16[]]@(0,1,2)) { $Bytes = [BitConverter]::GetBytes([uint16]$Index); $Binary.Write($Bytes, 0, 2) }
    while (($Binary.Length % 4) -ne 0) { $Binary.WriteByte(0) }
    $Gltf = [ordered]@{
        asset = @{ version = '2.0'; generator = '2Dto3D TEST fixture generator' }
        scene = 0
        scenes = @(@{ nodes = @(0) })
        nodes = @(@{ mesh = 0 })
        meshes = @(@{ primitives = @(@{ attributes = @{ POSITION = 0 }; indices = 1; mode = 4 }) })
        buffers = @(@{ byteLength = [int]$Binary.Length })
        bufferViews = @(@{ buffer = 0; byteOffset = 0; byteLength = 36; target = 34962 }, @{ buffer = 0; byteOffset = 36; byteLength = 6; target = 34963 })
        accessors = @(@{ bufferView = 0; componentType = 5126; count = 3; type = 'VEC3'; min = @(-0.5,-0.5,0); max = @(0.5,0.5,0) }, @{ bufferView = 1; componentType = 5123; count = 3; type = 'SCALAR' })
    }
    $JsonBytes = [Text.Encoding]::UTF8.GetBytes(($Gltf | ConvertTo-Json -Depth 12 -Compress))
    while (($JsonBytes.Length % 4) -ne 0) { $JsonBytes += [byte]0x20 }
    $BinBytes = $Binary.ToArray()
    $TotalLength = 12 + 8 + $JsonBytes.Length + 8 + $BinBytes.Length
    $Glb = [System.IO.MemoryStream]::new()
    foreach ($Value in [uint32[]]@(0x46546C67, 2, $TotalLength, $JsonBytes.Length, 0x4E4F534A)) { $Bytes = [BitConverter]::GetBytes([uint32]$Value); $Glb.Write($Bytes, 0, 4) }
    $Glb.Write($JsonBytes, 0, $JsonBytes.Length)
    $Bytes = [BitConverter]::GetBytes([uint32]$BinBytes.Length); $Glb.Write($Bytes, 0, 4)
    $Bytes = [BitConverter]::GetBytes([uint32]0x004E4942); $Glb.Write($Bytes, 0, 4)
    $Glb.Write($BinBytes, 0, $BinBytes.Length)
    [System.IO.File]::WriteAllBytes($Path, $Glb.ToArray())
    $Binary.Dispose(); $Glb.Dispose()
}

Write-SyntheticPng (Join-Path $FixtureRoot 'synthetic-front.png') ([byte[]]@(28,126,186,255))
Write-SyntheticPng (Join-Path $FixtureRoot 'synthetic-back.png') ([byte[]]@(234,161,57,255))
Write-SyntheticGlb (Join-Path $FixtureRoot 'synthetic-viewer-triangle.glb')

$Manifest = foreach ($Path in Get-ChildItem -LiteralPath $FixtureRoot -File | Where-Object { $_.Name -in @('synthetic-front.png','synthetic-back.png','synthetic-viewer-triangle.glb') } | Sort-Object Name) {
    $Hash = Get-FileHash -LiteralPath $Path.FullName -Algorithm SHA256
    [ordered]@{ file = $Path.Name; sha256 = $Hash.Hash.ToLowerInvariant(); bytes = $Path.Length; purpose = 'Synthetic TEST fixture; not a product or print-ready asset' }
}
$ManifestPath = Join-Path $FixtureRoot 'manifest.json'
($Manifest | ConvertTo-Json -Depth 4) | Set-Content -LiteralPath $ManifestPath -Encoding utf8NoBOM
Get-Content -LiteralPath $ManifestPath
