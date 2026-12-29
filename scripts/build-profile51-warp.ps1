# Build only inside the repository. Never modify or launch the supplied server.
[CmdletBinding()]
param([Parameter(Mandatory)][string]$DeployedJar, [string]$Slf4jJar)
$ErrorActionPreference = 'Stop'
$baseJar = (Resolve-Path -LiteralPath $DeployedJar).Path
if ((Get-FileHash -LiteralPath $baseJar -Algorithm SHA256).Hash -ne '9EDF149F21414B8DB1824CE66A0E40DABB0F1B786C7A7104C648EC5C4B902709') {
    throw 'Expected the Profile 51 m1.10-ocean-depth.2 CUDA JAR.'
}
$root = Split-Path -Parent $PSScriptRoot
$out = Join-Path $root ("build/warp-" + [guid]::NewGuid().ToString('N'))
$classes = Join-Path $out 'classes'
$tests = Join-Path $out 'tests'
$patched = Join-Path $out (Split-Path $baseJar -Leaf)
$catalog = 'java/com/github/xandergos/terraindiffusionmc/catalog'
$main = 'com.github.xandergos.terraindiffusionmc.catalog.WarpGeometryTest'
$sep = [IO.Path]::PathSeparator
New-Item -ItemType Directory -Path $out | Out-Null
$pipeline = 'java/com/github/xandergos/terraindiffusionmc/pipeline'
$shore = 'TerrainSample','BiomeClassifier','SampleCatalogContext','MutableSampleCatalogContext','DeepCaverns' |
    ForEach-Object { "$root/common/src/main/$pipeline/$_.java" }
& javac --release 21 -proc:none -classpath $baseJar -d $classes "$root/common/src/main/$catalog/CoherentBiomeSelector.java" @shore
if ($LASTEXITCODE) { throw 'Selector compilation failed.' }
if ($Slf4jJar) {
    $slf = (Resolve-Path -LiteralPath $Slf4jJar).Path
    $ort = Join-Path $out 'onnxruntime_gpu-1.20.0.jar'
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($baseJar)
    try {
        $entry = $zip.GetEntry('META-INF/jarjar/onnxruntime_gpu-1.20.0.jar')
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $ort)
    } finally { $zip.Dispose() }
    & javac --release 21 -proc:none -classpath "$baseJar$sep$ort$sep$slf" -d $classes "$root/common/src/main/$pipeline/OnnxModel.java"
    if ($LASTEXITCODE) { throw 'ONNX compilation failed.' }
}
Copy-Item -LiteralPath $baseJar -Destination $patched
& jar --update --file $patched -C $classes .
if ($LASTEXITCODE) { throw 'Class overlay failed.' }
& javac --release 21 -proc:none -classpath $patched -d $tests "$root/common/src/test/$pipeline/CaveColumnsTest.java"
if ($LASTEXITCODE) { throw 'Cave test compilation failed.' }
$caveTest = 'com.github.xandergos.terraindiffusionmc.pipeline.CaveColumnsTest'
$fixture = Join-Path $out 'caves.bin'
& java -Xmx128m -classpath "$tests$sep$baseJar" $caveTest record $fixture
if ($LASTEXITCODE) { throw 'Cave reference failed.' }
foreach ($setting in 'false','true') {
    & java -Xmx128m "-Dterradiff.cacheCaveColumns=$setting" -classpath "$tests$sep$patched" $caveTest check $fixture
    if ($LASTEXITCODE) { throw "Cave comparison failed with cache=$setting." }
}
if ($Slf4jJar) {
    $cp = "$patched$sep$ort$sep$slf"
    & javac --release 21 -proc:none -classpath $cp -d $tests "$root/common/src/test/$pipeline/OnnxBuffersTest.java" "$root/common/src/test/$pipeline/ClassifierRowsTest.java"
    if ($LASTEXITCODE) { throw 'Performance test compilation failed.' }
    & java -Xmx384m -classpath "$tests$sep$cp" com.github.xandergos.terraindiffusionmc.pipeline.OnnxBuffersTest
    if ($LASTEXITCODE) { throw 'Buffer test failed.' }
}
& javac --release 21 -proc:none -classpath $patched -d $tests "$root/common/src/test/$catalog/WarpGeometryTest.java" "$root/common/src/test/$catalog/WarpRectTest.java"
if ($LASTEXITCODE) { throw 'Test compilation failed.' }
foreach ($inputJar in @($baseJar, $patched)) {
    & java -Xmx512m '-Dultira.biomeWarp=off' -classpath "$tests$sep$inputJar" $main
    if ($LASTEXITCODE) { throw 'Legacy signature check failed.' }
}
& java -Xmx512m '-Dultira.biomeWarp=v1' -classpath "$tests$sep$patched" $main
if ($LASTEXITCODE) { throw 'Warp check failed.' }
foreach ($mode in 'rect-v1','rect-flow-v1') {
    & java -Xmx256m "-Dultira.biomeWarp=$mode" '-Dultira.biomeWarpRect=-96,-80,96,112,16,31' -classpath "$tests$sep$patched" com.github.xandergos.terraindiffusionmc.catalog.WarpRectTest
    if ($LASTEXITCODE) { throw "Rectangle check failed for $mode." }
}
Get-FileHash -LiteralPath $patched -Algorithm SHA256 | Format-List Path,Hash
