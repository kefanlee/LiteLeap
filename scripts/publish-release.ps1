#Requires -Version 5.1
[CmdletBinding()]
param([string]$BuildDir, [string]$NotesFile, [switch]$Preview)
$ErrorActionPreference = 'Stop'
Import-Module Microsoft.PowerShell.Security -ErrorAction Stop
$branch = 'dev/ui-refresh'
$repo = 'kefanlee/LiteLeap'
$remote = "https://github.com/$repo"
$cert = '293b7c977f26b0d34c4e35e0bbf4b7f50562d472ed9959f73b78572034282335'
$cache = Join-Path $env:USERPROFILE 'AppData\Local\HongguoDev'
$cliDir = Join-Path $cache 'gh\bin'
$oldPath = $env:Path
$oldPrompt = $env:GIT_TERMINAL_PROMPT
$encoding = [Console]::OutputEncoding

function Invoke-ProjectGit {
    & git --no-pager -c core.quotepath=false -c credential.helper= -c 'credential.helper=!gh auth git-credential' @args
    if ($LASTEXITCODE) { throw "Git 操作失败。请查看上面的提示，解决后可再次运行。" }
}

function Invoke-ReleaseGitHub {
    & gh @args
    if ($LASTEXITCODE) { throw 'GitHub request failed. Check authentication and existing drafts.' }
}

function Read-AndroidVersion([string]$Text) {
    if ($Text -notmatch 'versionName\s*=\s*"(\d+\.\d+\.\d+)"') { throw 'Expected versionName x.y.z.' }
    $name = $Matches[1]
    if ($Text -notmatch 'versionCode\s*=\s*(\d+)') { throw 'Missing versionCode.' }
    return [pscustomobject]@{ Name = $name; Code = [int]$Matches[1] }
}

function Get-ReleaseChanges {
    # Include new source files, but never sweep arbitrary local files into a public commit.
    $changes = @(Invoke-ProjectGit status --porcelain=v1 --no-renames --untracked-files=all)
    foreach ($change in $changes) {
        $file = $change.Substring(3)
        if ($file -match '(^|/)(\.env(?:\..*)?|local\.properties|google-services\.json|[^/]*(secret|credential|keystore|private[_-]?key)[^/]*)$|\.(apk|aab|pem|key|p12|jks|dpapi)$' -or
            $file -notmatch '^(app/(src/.+|build\.gradle\.kts|proguard-rules\.pro)|gradle/.+|docs/.+|scripts/.+|README\.md|\.gitignore|gradlew(\.bat)?|gradle\.properties|(build|settings)\.gradle\.kts|一键发布正式版\.cmd)$') {
            throw "发现需要人工核对的文件 $file，已停止推送。"
        }
        $change
    }
}

Push-Location -LiteralPath (Join-Path $PSScriptRoot '..')
try {
    $utf8 = [System.Text.UTF8Encoding]::new($false)
    [Console]::OutputEncoding = $utf8
    $lock = [IO.File]::Open((Join-Path (Get-Location) '.git/qingtiao-release.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
    $env:Path = "$cliDir;$oldPath"
    $env:GIT_TERMINAL_PROMPT = '0'
    if ((Invoke-ProjectGit branch --show-current) -cne $branch) {
        throw "请先切回开发分支 $branch。"
    }
    foreach ($url in @((Invoke-ProjectGit remote get-url --all origin)) + @((Invoke-ProjectGit remote get-url --push --all origin))) {
        if ($url -cnotin @($remote, "$remote.git")) { throw "origin 与预期仓库不一致，已停止。" }
    }
    foreach ($marker in @('MERGE_HEAD', 'CHERRY_PICK_HEAD', 'REVERT_HEAD', 'rebase-merge', 'rebase-apply')) {
        if (Test-Path -LiteralPath (Invoke-ProjectGit rev-parse --git-path $marker)) {
            throw '有未完成的 Git 操作，请先处理。'
        }
    }

    Write-Host "正在检查 $repo 和已发布版本 ..."
    $changes = @(Get-ReleaseChanges)
    $changes | ForEach-Object { Write-Host $_ }
    $login = Invoke-ReleaseGitHub auth status --active --hostname github.com --json hosts --jq '.hosts[][] | .login'
    if ($login -ne 'kefanlee') { throw '请先用 GitHub CLI 登录 kefanlee 账号。' }
    $allReleases = (Invoke-ReleaseGitHub api "repos/$repo/releases?per_page=10") | ConvertFrom-Json
    $latest = @($allReleases) | Where-Object { $_ -and $_.tag_name -and -not $_.draft -and -not $_.prerelease } | Select-Object -First 1
    $hasLatest = ($null -ne $latest -and -not [string]::IsNullOrWhiteSpace($latest.tag_name))
    $lastTag = $null
    if ($hasLatest) {
        $lastTag = $latest.tag_name
        if ($lastTag -notmatch '^v[0-9]+[.][0-9]+[.][0-9]+$') { throw '请检查上次正式版的标签。' }
        Invoke-ProjectGit fetch --quiet --no-tags origin 'refs/heads/main:refs/remotes/origin/main' "refs/heads/$($branch):refs/remotes/origin/$branch" "refs/tags/$($lastTag):refs/tags/$lastTag"
        foreach ($ref in @('origin/main', "origin/$branch", "refs/tags/$lastTag")) {
            & git merge-base --is-ancestor $ref HEAD
            if ($LASTEXITCODE) { throw "$ref 有本地尚未合入的提交。已停止，未覆盖远程代码。" }
        }
        if (-not $changes.Count -and (Invoke-ProjectGit rev-parse HEAD) -eq (Invoke-ProjectGit rev-parse "$lastTag^{commit}")) {
            Write-Host "没有新改动。最新正式版仍是 $lastTag。" -ForegroundColor Green
            return
        }
    } else {
        Invoke-ProjectGit fetch --quiet --no-tags origin 'refs/heads/main:refs/remotes/origin/main' "refs/heads/$($branch):refs/remotes/origin/$branch"
        foreach ($ref in @('origin/main', "origin/$branch")) {
            & git merge-base --is-ancestor $ref HEAD
            if ($LASTEXITCODE) { throw "$ref 有本地尚未合入的提交。已停止，未覆盖远程代码。" }
        }
    }

    $gradleFile = 'app/build.gradle.kts'
    $source = [IO.File]::ReadAllText((Resolve-Path $gradleFile))
    $version = Read-AndroidVersion $source
    if ($hasLatest) {
        $old = Read-AndroidVersion ((Invoke-ProjectGit show "$($lastTag):$gradleFile") -join [Environment]::NewLine)
        if ("v$($old.Name)" -ne $lastTag -or [version]$version.Name -lt [version]$old.Name) {
            throw '版本号与 GitHub 最新正式版不一致，请先检查。'
        }
        if ($version.Name -eq $old.Name) {
            $v = [version]$old.Name
            $version.Name = "$($v.Major).$($v.Minor).$($v.Build+1)"
        }
        $version.Code = [Math]::Max($version.Code, $old.Code + 1)
    }
    $tag = "v$($version.Name)"
    $title = "轻跃 · LiteLeap $tag"
    if ($hasLatest) {
        Write-Host "$lastTag -> $tag  (versionCode $($version.Code))" -ForegroundColor Cyan
    } else {
        Write-Host "首次发布 $tag  (versionCode $($version.Code))" -ForegroundColor Cyan
    }
    $drafts = Invoke-ReleaseGitHub api "repos/$repo/releases?per_page=100" | ConvertFrom-Json
    if ($drafts.tag_name -contains $tag) { throw "GitHub 已存在 $tag 或同名草稿，请先检查，未覆盖。" }
    if (Invoke-ProjectGit ls-remote --refs origin "refs/tags/$tag") { throw "远程已存在标签 $tag。" }
    if ($NotesFile -and -not (Test-Path -LiteralPath $NotesFile -PathType Leaf)) { throw "Missing $NotesFile" }
    if (-not $NotesFile) { $NotesFile = "docs/releases/$tag.md" }
    if ($Preview) {
        Invoke-ProjectGit push --atomic --dry-run origin HEAD:refs/heads/main "HEAD:refs/heads/$branch"
        Write-Host "预览结束。正式发布会使用 $NotesFile，本次没有修改版本、提交或发布。"
        return
    }
    if (-not (Test-Path -LiteralPath "$cache\signing\HongGuoQingTiao\qingtiao.p12")) {
        throw 'Restore the original release key before publishing.'
    }
    $source = $source -replace 'versionName\s*=\s*"[\d.]+"', ('versionName = "' + $version.Name + '"')
    $source = $source -replace 'versionCode\s*=\s*\d+', "versionCode = $($version.Code)"
    [IO.File]::WriteAllText((Resolve-Path $gradleFile), $source, $utf8)
    if (-not (Test-Path -LiteralPath $NotesFile)) {
        [IO.File]::WriteAllText((Join-Path (Get-Location) $NotesFile), "$title。可在「工具 → 检查更新」下载并覆盖安装。", $utf8)
    }

    $changes = @(Get-ReleaseChanges)
    $paths = @($changes | Where-Object { $_[1] -ne ' ' } | ForEach-Object { $_.Substring(3) })
    if ($paths.Count) { Invoke-ProjectGit --literal-pathspecs add -A -- @paths }
    Invoke-ProjectGit diff --cached --check
    $tree = Invoke-ProjectGit write-tree
    Write-Host '正在测试、打包并核对签名 ...'
    & "$PSScriptRoot\build-local.ps1" -BuildDir $BuildDir
    $name = "LiteLeap-$($version.Name).apk"
    $apk = "dist/$name"
    $signer = Join-Path $env:ANDROID_HOME 'build-tools\34.0.0\apksigner.bat'
    $signature = & $signer verify --print-certs $apk
    if ($LASTEXITCODE -or -not ($signature -match "certificate SHA-256 digest: $cert$")) {
        throw 'Unexpected APK signing certificate.'
    }
    $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $apk).Hash.ToLowerInvariant()
    if ((Get-Content -LiteralPath "$apk.sha256" -Raw).Trim() -ne "$hash  $name") { throw 'Bad checksum.' }
    if ((Invoke-ProjectGit write-tree) -ne $tree -or (Invoke-ProjectGit diff --name-only) -or
        (Invoke-ProjectGit ls-files --others --exclude-standard) -or (Invoke-ProjectGit branch --show-current) -ne $branch) {
        throw '构建期间项目有新改动，已停止。请重新运行发布。'
    }
    if ($tree -ne (Invoke-ProjectGit rev-parse 'HEAD^{tree}')) {
        Invoke-ProjectGit -c user.name=kefanlee -c user.email=115395219+kefanlee@users.noreply.github.com commit -m "release: $title"
    }
    $head = Invoke-ProjectGit rev-parse HEAD
    if ((Invoke-ProjectGit rev-parse 'HEAD^{tree}') -ne $tree) { throw '提交与构建内容不一致。' }
    Invoke-ProjectGit push --atomic origin HEAD:refs/heads/main "HEAD:refs/heads/$branch"
    Write-Host "正在上传 $title 并核对校验和 ..."
    Invoke-ReleaseGitHub release create $tag $apk "$apk.sha256" --repo $repo --draft --target $head --title $title --notes-file $NotesFile
    $id = Invoke-ReleaseGitHub release view $tag --repo $repo --json databaseId --jq .databaseId
    $draft = Invoke-ReleaseGitHub api "repos/$repo/releases/$id" | ConvertFrom-Json
    $asset = $draft.assets | Where-Object { $_.name -eq $name }
    $checksum = $draft.assets | Where-Object { $_.name -eq "$name.sha256" }
    if (-not $draft.draft -or $draft.target_commitish -ne $head -or $asset.state -ne 'uploaded' -or
        $asset.digest -ne "sha256:$hash" -or $checksum.state -ne 'uploaded') {
        throw 'Draft validation failed. Inspect the draft on GitHub before publishing.'
    }
    Invoke-ReleaseGitHub release edit $tag --repo $repo --draft=false --latest
    $published = Invoke-ReleaseGitHub api "repos/$repo/releases/latest" | ConvertFrom-Json
    if ($published.tag_name -ne $tag -or $published.draft -or $published.prerelease) {
        throw '已提交发布，请检查 GitHub 上的 Latest 标记。'
    }
    Write-Host "$title 已正式发布" -ForegroundColor Green
    Write-Host "$remote/releases/download/$tag/$name"
    & git fetch --quiet --no-tags origin "refs/tags/$($tag):refs/tags/$tag" refs/heads/main:refs/heads/main
    if ($LASTEXITCODE) { Write-Warning '正式版已发布，本地 main 或标签需单独同步。' }
} finally {
    if ($lock) { $lock.Dispose() }
    [Console]::OutputEncoding = $encoding
    $env:Path = $oldPath
    $env:GIT_TERMINAL_PROMPT = $oldPrompt
    Pop-Location
}
