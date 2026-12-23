# Requires Android build-tools and JDK 17. This check reads local build products only.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Apk,
    [Parameter(Mandatory)][string]$BuildTools,
    [Parameter(Mandatory)][string]$ExpectedCertificate,
    [Parameter(Mandatory)][string]$ExpectedVersion,
    [Parameter(Mandatory)][int]$ExpectedCode,
    [switch]$Distribution
)
$ErrorActionPreference = "Stop"
$Apk = (Resolve-Path -LiteralPath $Apk).Path
$BuildTools = (Resolve-Path -LiteralPath $BuildTools).Path
$sign = & (Join-Path $BuildTools 'apksigner.bat') verify --print-certs $Apk
if ($LASTEXITCODE -ne 0) { throw 'APK signing validation failed' }
$cert = ($sign | Select-String '^Signer #1 certificate SHA-256 digest: ([0-9a-fA-F]{64})$').Matches.Groups[1].Value
if (!$cert -or $cert -ne $ExpectedCertificate) { throw 'Unexpected signing certificate' }
if ($Distribution -and ($sign -match 'CN=Android Debug')) { throw 'Debug certificate in distribution build' }

# Windows aapt may not accept non-ASCII absolute paths.
Push-Location -LiteralPath (Split-Path -LiteralPath $Apk)
try {
    $info = & (Join-Path $BuildTools 'aapt.exe') dump badging ([IO.Path]::GetFileName($Apk))
    if ($LASTEXITCODE -ne 0) { throw 'Manifest read failed' }
} finally {
    Pop-Location
}
$stamp = "package: name='com.pictag.app' versionCode='$ExpectedCode' versionName='$ExpectedVersion'"
if (!$info[0].StartsWith($stamp) -or ($info -match '^application-debuggable')) { throw 'Manifest validation failed' }
$zip = [IO.Compression.ZipFile]::OpenRead($Apk)
try {
    $abis = @($zip.Entries | Where-Object { $_.FullName -like 'lib/*/*.so' } |
        ForEach-Object { $_.FullName.Split('/')[1] } | Sort-Object -Unique)
    if (($abis -join ',') -ne 'arm64-v8a') { throw 'Unexpected or missing ABI' }
    $visionHashes = @{
        'image-safety-classifier-s.onnx' = 'fef443ed68ae25ed693b6fef9e456071692ed3963cff4168acb39c3de6f017e7'
        'anime-rating-mobilenetv3.onnx' = '76e5c44704421e2b6431a2dbb395f8943e205e59f415a5614b16f0601b55544d'
        'anime-rating-caformer-s36.onnx' = '020d981e27abb1f62c3d987626633e1268a5b0bb8c0ca185bbc9f078a9dc7f60'
        'viddexa-nsfw-mini.onnx' = 'a7414414111eef3441137a310c0fc6ea82aa4183e7b15543fe3abb91bc0dd9f0'
        'wd-convnext-tagger-v3-quint8.onnx' = '1de64bf089c186a342a27c7a48c17390e5bed0bc4aed8ae0450f356c6af05bca'
        'wd-convnext-v3-tags.csv' = '298633d94d0031d2081c0893f29c82eab7f0df00b08483ba8f29d1e979441217'
        'anime-real-resnet18-w8.onnx' = 'abc950f1bcdec120635bfbc1a2acb78f96a6d223af6ae7cd4e3a96a4e1f54da6'
        'anime-classification-mobilenetv3.onnx' = 'ea8f4497b0e3ee86f43b6a6fd38884e25f960979a1debb5c4e1ee6a22e80d111'
        'marqo_nsfw_384_q8.onnx' = '916f610fd7f706f85669f020a2e2e2f22b1b14c86b23c544dadeb14be26ad850'
    }
    $required = @('assets/action_concepts.json','assets/concept_aliases.json','assets/taxonomy.json',
        'assets/models/Arcana-Matto-v1-448-Q8.onnx','assets/models/Arcana-Matto-Lite-v2.1-384-Q8.onnx',
        'assets/models/Arcana-Mago-v1-Q8.onnx','assets/models/Anime-Rating-LICENSE.txt',
        'assets/models/Anime-Classification-LICENSE.txt','assets/models/Vision-Models-NOTICE.txt',
        'assets/models/Viddexa-LICENSE.txt','assets/models/Viddexa-NOTICE.txt',
        'assets/models/THIRD_PARTY_LICENSES.md','assets/models/Safety-S-LICENSE.txt',
        'assets/models/Safety-S-LICENSE-APACHE-SwiftFormer.txt','assets/models/Tag-Translations-LICENSE.txt',
        'assets/models/ocr/det_infer.onnx','assets/models/ocr/rec_infer.onnx','assets/models/ocr/ppocr_keys_v1.txt')
    $required += $visionHashes.Keys | ForEach-Object { "assets/models/$_" }
    foreach ($name in $required) {
        $entry = $zip.GetEntry($name)
        if (!$entry -or $entry.Length -eq 0) { throw "Missing $name" }
        if ($name.EndsWith('.onnx') -and $entry.Length -ne $entry.CompressedLength) {
            throw "Model cannot be memory mapped directly: $name"
        }
        if ($visionHashes.ContainsKey($entry.Name)) {
            $stream = $entry.Open()
            try { $hash = (Get-FileHash -Algorithm SHA256 -InputStream $stream).Hash } finally { $stream.Dispose() }
            if ($hash -ne $visionHashes[$entry.Name]) { throw "Vision asset digest mismatch: $name" }
        }
    }
    $ocrHashes = @{
        'assets/models/ocr/det_infer.onnx' = 'd2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9'
        'assets/models/ocr/rec_infer.onnx' = '48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b'
    }
    foreach ($name in $ocrHashes.Keys) {
        $entry = $zip.GetEntry($name)
        $stream = $entry.Open()
        try { $hash = (Get-FileHash -Algorithm SHA256 -InputStream $stream).Hash } finally { $stream.Dispose() }
        if ($hash -ne $ocrHashes[$name]) { throw "OCR asset digest mismatch: $name" }
    }
    $model = $zip.GetEntry('assets/models/arcana_manga_qwen3_0.6b_q4_k_m.gguf')
    if (!$model -or $model.Length -ne 396704608 -or $model.Length -ne $model.CompressedLength) {
        throw 'Bundled translation model missing or compressed'
    }
    if ($model) {
        $stream = $model.Open()
        try { $digest = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash } finally { $stream.Dispose() }
        if ($digest -ne '85d89eab3fb0f99b70e26c243b9955d491277d15897e7b3ab25ba357148484d4') {
            throw 'Bundled translation model digest mismatch'
        }
    }
    $contractEntry = $zip.GetEntry('assets/models/model_io_contract.json')
    if (!$contractEntry) { throw 'Missing model_io_contract.json' }
    $reader = New-Object IO.StreamReader($contractEntry.Open(), [Text.Encoding]::UTF8)
    try { $contract = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
    $contractNames = @($contract.models.PSObject.Properties | ForEach-Object { $_.Name })
    foreach ($name in $contractNames) {
        $entry = $zip.GetEntry("assets/models/$name")
        if (!$entry) { throw "Contract lists missing model: $name" }
        $stream = $entry.Open()
        try { $hash = (Get-FileHash -Algorithm SHA256 -InputStream $stream).Hash.ToLower() } finally { $stream.Dispose() }
        if ($hash -ne $contract.models.$name.sha256.ToLower()) { throw "Contract digest mismatch: $name" }
    }
    $bundledOnnx = @($zip.Entries | Where-Object { $_.FullName -match '^assets/models/[^/]+\.onnx$' } | ForEach-Object { $_.Name })
    foreach ($name in $bundledOnnx) {
        if ($contractNames -notcontains $name) { throw "Bundled ONNX missing from contract: $name" }
    }
    # Test-only assets must never ship in the release APK.
    foreach ($testAsset in @('assets/smoke_manga.png', 'assets/smoke_anim.gif')) {
        if ($zip.GetEntry($testAsset)) { throw "Test-only asset shipped: $testAsset" }
    }
} finally { $zip.Dispose() }
[pscustomobject]@{
    File = [IO.Path]::GetFileName($Apk)
    Version = $ExpectedVersion
    Code = $ExpectedCode
    Certificate = $cert
    Size = (Get-Item -LiteralPath $Apk).Length
    Sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash
}
