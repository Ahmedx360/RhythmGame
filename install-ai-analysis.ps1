$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Venv = Join-Path $Root ".rhythmgame-ai"
$Python = Join-Path $Venv "Scripts\python.exe"

Write-Host "RhythmGame optional AI analysis installer"
Write-Host "Regular gameplay does not require this optional environment."
Write-Host "Python 3.11 x64 and a current NVIDIA driver are recommended."
Write-Host "The first analysis downloads model weights."

if (-not (Get-Command py -ErrorAction SilentlyContinue)) {
    throw "Install Python 3.11 x64 with the Windows Python Launcher, then rerun this script."
}
if (-not (Test-Path $Python)) {
    & py -3.11 -m venv $Venv
    if ($LASTEXITCODE -ne 0) { throw "Could not create the optional AI environment." }
}

& $Python -m pip install --upgrade pip
if ($LASTEXITCODE -ne 0) { throw "Could not update pip." }

# Reuse an existing working PyTorch installation instead of downloading the
# multi-gigabyte CUDA wheels again when repairing/updating the AI sidecar.
$TorchReady = $false
try {
    & $Python -c "import torch, torchaudio; assert torch.cuda.is_available(); print(torch.__version__, torchaudio.__version__)" | Out-Host
    if ($LASTEXITCODE -eq 0) { $TorchReady = $true }
} catch {
    $TorchReady = $false
}
if (-not $TorchReady) {
    # CUDA 12.8 wheels target recent NVIDIA GPUs, including RTX 50-series.
    & $Python -m pip install torch torchaudio --index-url https://download.pytorch.org/whl/cu128
    if ($LASTEXITCODE -ne 0) {
        Write-Warning "CUDA PyTorch install failed. Trying standard PyPI wheels; GPU acceleration may be unavailable."
        & $Python -m pip install torch torchaudio
        if ($LASTEXITCODE -ne 0) { throw "Could not install PyTorch and torchaudio." }
    }
}

& $Python -m pip install -r (Join-Path $Root "requirements-ai.txt")
if ($LASTEXITCODE -ne 0) { throw "Could not install Demucs, TorchCodec and Beat This!." }

& $Python -c "import torch, torchcodec, torchcodec_ffmpeg; torchcodec_ffmpeg.install(); import torchaudio; print('PyTorch:', torch.__version__); print('TorchCodec:', torchcodec.__version__); print('CUDA available:', torch.cuda.is_available()); print('GPU:', torch.cuda.get_device_name(0) if torch.cuda.is_available() else 'CPU fallback')"
if ($LASTEXITCODE -ne 0) { throw "Optional AI runtime did not pass its import check." }

Write-Host ""
Write-Host "Optional AI analysis installed successfully."
Write-Host "Restart RhythmGame; successful audio analyses are cached locally."
