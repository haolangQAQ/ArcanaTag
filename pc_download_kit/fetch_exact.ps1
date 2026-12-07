param(
    [string]$Root = 'C:\Users\chx27\Desktop\pictag\pc_models',
    [string]$Only = '',
    [switch]$IncludeOptional
)

$ErrorActionPreference = 'Continue'
$ProgressPreference = 'SilentlyContinue'
$LogFile = Join-Path $Root 'fetch_exact.log'
New-Item -ItemType Directory -Force -Path $Root | Out-Null

function Write-Log([string]$msg) {
    $line = ('[{0:yyyy-MM-dd HH:mm:ss}] {1}' -f (Get-Date), $msg)
    Write-Host $line
    Add-Content -Path $LogFile -Value $line -Encoding utf8
}

# 妯″瀷娓呭崟锛歴rc=ms 璧?ModelScope 绮剧‘鏂囦欢锛泂rc=hf 璧?hf-mirror resolve
$Models = @(
    @{ key='camie_tagger_v2'; dir='camie_tagger_v2'; src='hf'; repo='Camais03/camie-tagger-v2'; files=@(
        @{p='camie-tagger-v2.onnx'; s=788983561},
        @{p='camie-tagger-v2-metadata.json'; s=7771946}
        @{p='game/data/tag_rarity_metadata.json'; s=8046312}
    )},
    @{ key='jtp3_hydra'; dir='jtp3_hydra'; src='ms'; repo='inflatebot/jtp-3-ONNX-akasha'; files=@(
        @{p='jtp-3-hydra-fp32.onnx'; s=1614464},
        @{p='jtp-3-hydra-fp32.onnx.data'; s=2005073920},
        @{p='tags.csv'; s=188822}
    )},
    @{ key='qwen3_vl_4b_gguf'; dir='qwen3_vl_4b_gguf'; src='ms'; repo='Qwen/Qwen3-VL-4B-Instruct-GGUF'; files=@(
        @{p='Qwen3VL-4B-Instruct-Q4_K_M.gguf'; s=2497281664},
        @{p='mmproj-Qwen3VL-4B-Instruct-F16.gguf'; s=836180256},
        @{p='README.md'; s=5789}
    )},
    @{ key='nudenet'; dir='nudenet'; src='hf'; repo='zhangsongbo365/nudenet_onnx'; files=@(
        @{p='640m.onnx'; s=103538690}
    )},
    @{ key='waifu_scorer_v4'; dir='waifu_scorer_v4'; src='hf'; repo='Eugeoter/waifu-scorer-v4-beta'; files=@(
        @{p='model.safetensors'; s=11219340},
        @{p='README.md'; s=31}
    )},
    @{ key='waifu_backbone'; dir='waifu_scorer_v4\backbone'; src='ms'; repo='AI-ModelScope/clip-vit-large-patch14'; files=@(
        @{p='model.safetensors'; s=1710540580},
        @{p='config.json'; s=4519},
        @{p='preprocessor_config.json'; s=316},
        @{p='tokenizer.json'; s=2224003},
        @{p='tokenizer_config.json'; s=905},
        @{p='vocab.json'; s=961143},
        @{p='merges.txt'; s=524619},
        @{p='special_tokens_map.json'; s=389}
    )},
    @{ key='anime_head_detect'; dir='anime_head_detect'; src='ms'; repo='deepghs/anime_head_detection'; files=@(
        @{p='head_detect_v2.0_s_yv11\model.onnx'; s=37805003},
        @{p='head_detect_v2.0_s_yv11\labels.json'; s=14},
        @{p='head_detect_v2.0_s_yv11\model_type.json'; s=28},
        @{p='head_detect_v2.0_s_yv11\threshold.json'; s=48}
    )},
    @{ key='anime_person_detect'; dir='anime_person_detect'; src='ms'; repo='deepghs/anime_person_detection'; files=@(
        @{p='person_detect_v1_m\model.onnx'; s=103459671},
        @{p='person_detect_v1_m\labels.json'; s=16},
        @{p='person_detect_v1_m\model_artifacts.json'; s=943},
        @{p='person_detect_v1_m\threshold.json'; s=48}
    )},
    @{ key='comic_text_detector'; dir='comic_text_detector'; src='hf'; repo='mayocream/comic-text-detector-onnx'; files=@(
        @{p='comic-text-detector.onnx'; s=94669756}
    )},
    @{ key='manga_ocr'; dir='manga_ocr'; src='hf'; repo='kha-white/manga-ocr-base'; files=@(
        @{p='config.json'; s=77546},
        @{p='preprocessor_config.json'; s=228},
        @{p='pytorch_model.bin'; s=444135475},
        @{p='special_tokens_map.json'; s=112},
        @{p='tokenizer_config.json'; s=486},
        @{p='vocab.txt'; s=24072}
    )},
    @{ key='dinov2_base'; dir='dinov2_base'; src='ms'; repo='facebook/dinov2-base'; files=@(
        @{p='config.json'; s=548},
        @{p='model.safetensors'; s=346345912},
        @{p='preprocessor_config.json'; s=436}
    )},
    @{ key='siglip2_base_256'; dir='siglip2_base_256'; src='ms'; repo='google/siglip2-base-patch16-256'; files=@(
        @{p='config.json'; s=276},
        @{p='model.safetensors'; s=1500985224},
        @{p='preprocessor_config.json'; s=394},
        @{p='special_tokens_map.json'; s=636},
        @{p='tokenizer.json'; s=34363039},
        @{p='tokenizer.model'; s=4241003},
        @{p='tokenizer_config.json'; s=47164}
    )}
)

function Build-Url([string]$src, [string]$repo, [string]$relPath) {
    if ($src -eq 'ms') {
        $enc = [uri]::EscapeDataString($relPath.Replace('\', '/'))
        return "https://www.modelscope.cn/api/v1/models/$repo/repo?Revision=master&FilePath=$enc"
    }
    $p = $relPath.Replace('\', '/')
    return "https://hf-mirror.com/$repo/resolve/main/$p"
}

function Get-RemoteSize([string]$url) {
    $h = & curl.exe -sIL --max-time 30 $url
    if ($LASTEXITCODE -ne 0 -or -not $h) { return 0 }
    foreach ($line in $h) {
        if ($line -match '^X-Linked-Size:\s*(\d+)') { return [int64]$Matches[1] }
    }
    foreach ($line in $h) {
        if ($line -match '^Content-Length:\s*(\d+)') { return [int64]$Matches[1] }
    }
    return 0
}

function Download-File([string]$url, [string]$dest, [int64]$expectSize) {
    $dir = Split-Path -Parent $dest
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    if (Test-Path $dest) {
        $have = (Get-Item $dest).Length
        if ($expectSize -gt 0 -and $have -eq $expectSize) { Write-Log "SKIP  $dest ($have bytes)"; return $true }
        if ($expectSize -eq 0 -and $have -gt 0) {
            $remote = Get-RemoteSize $url
            if ($remote -gt 0 -and $have -eq $remote) { Write-Log "SKIP  $dest ($have bytes)"; return $true }
        }
    }
    Write-Log "GET   $dest"
    $tmp = "$dest.part"
    & curl.exe -L --fail --retry 6 --retry-delay 3 --retry-all-errors --connect-timeout 30 --max-time 10800 -C - -o $tmp $url 2>> $LogFile
    $code = $LASTEXITCODE
    if ($code -eq 0 -or $code -eq 33) {
        if (Test-Path $tmp) {
            $len = (Get-Item $tmp).Length
            if ($expectSize -gt 0 -and $len -ne $expectSize) {
                Write-Log "WARN  size mismatch $dest got=$len expect=$expectSize (curl=$code)"
                return $false
            }
            if ($len -le 0) { Write-Log "FAIL  empty $dest"; return $false }
            Move-Item -Force $tmp $dest
            Write-Log "DONE  $dest ($len bytes)"
            return $true
        }
    }
    Write-Log "FAIL  curl=$code $dest"
    return $false
}

$selected = $Models | Where-Object { $Only -eq '' -or $Only.Split(',').Contains($_.key) }
if (-not $IncludeOptional) { $selected = $selected | Where-Object { $_.key -ne 'siglip2_so400m' } }

$fail = 0
foreach ($m in $selected) {
    Write-Log "===== $($m.key)"
    foreach ($f in $m.files) {
        $rel = $f.p.Replace('\', '/')
        $dest = Join-Path (Join-Path $Root $m.dir) $rel
        $url = Build-Url $m.src $m.repo $f.p
        $ok = Download-File $url $dest ([int64]$f.s)
        if (-not $ok) { $fail++ }
    }
}

Write-Log "===== finished, failures=$fail"
exit $fail


