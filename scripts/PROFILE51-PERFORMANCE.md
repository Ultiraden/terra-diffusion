# Profile 51 offline engine experiments

Build with JDK 21 from an independent snapshot of the original CUDA JAR.
Pass its SLF4J API 2.0.9 library to include the experimental ONNX path.

    ./scripts/build-profile51-warp.ps1 -DeployedJar $baseJar -Slf4jJar $slf

The optional argument extracts the pinned ORT dependency from the original
archive and runs a CPU-only buffer lifetime test. Use only the new
NeoForge JAR in the isolated build output. The extracted ORT JAR is a
build dependency. No source snapshot files are updated.

## Settings

* Default classification stays serial. Identical seeded noise for temperature
  and snow is computed once. The property -Dultira.classifierThreads=2
  allows one minimum-priority daemon to process half a generic selector tile
  from the inference worker. It requires at least three visible processors,
  a tile side of 128 or more and tracing off. On saturation the caller uses
  the serial path. Independent scratch state and disjoint output rows preserve
  deterministic indexing. The original worker waits for both halves.
* -Dterradiff.reuseGpuBuffers=true reuses up to 2 MiB of direct host memory
  while holding the existing offload slot. Oversized inputs fall back to
  regular staging. The GPU session count and inference order are unchanged.
* -Dterradiff.inferenceStats=true logs cumulative host timings per model for
  slot waits, acquisitions, swaps and inference, including transfers.
  These timings cannot measure GPU occupancy.

Both GPU options default to off. Keep all experiments off the playing
server. Priority and ActiveProcessorCount do not reserve cores, and an
inference request from gameplay could still wait for shared resources.

## Evidence

ClassifierRowsTest takes a Terralith catalog ZIP and runs from a disposable
model workspace with the test classes, engine, Gson and SLF4J on the
classpath. Pass reference as a second argument for the earlier JAR. The
256 by 256 synthetic benchmark with three logical processors and the
429-rule pack measured 516 ms serial versus 275 ms with the helper.
The original and patched index and snow hashes matched at 64, 128 and 256.
The complete 545-rule cached four-tile prepass took 19.0 and 19.3 seconds
respectively in one comparison. Do not extrapolate classifier speed to
server generation.

OnnxBuffersTest passed seven CPU execution cases on ORT 1.20.0. Actual
CUDA throughput, peak VRAM, server tick latency and regenerated chunk
throughput still need isolated tests. Do not use cache-only trials to
measure GPU changes.

## Offline column cache trial

-Dterradiff.cacheCaveColumns=true enables a 256-slot worker-local cache
for repeated DeepCaverns X/Z lookups. Full coordinates and generation
must match. Default off. The build script checks 199,680 density/fluid
pairs including collisions and reseeding. One synthetic replay measured
494 ms original, 484 ms disabled and 18 ms enabled.

Two stopped-copy trials each regenerated the same 70 missing chunks
with three logical processors, two classifier threads and reusable ONNX
staging enabled. Chunky elapsed time fell from 327 s to 109 s when this
cache and the separate Abyssia horizontal cache were both enabled.
Startup, selection and verification are excluded. ShiftedDensity appeared
in 9,239 of 17,591 execution samples before and 204 of 4,694 after.
DeepCaverns appeared in 3,692 and 264 respectively. Stack counts overlap.
Calibration varied between trials. Individual effects are unmeasured.

Surface heights and biome cells agreed. 2,275 of 44,154,880 block states
differed at Y >= -192, including stone and ore placement. Further controls
are needed. No new inference windows were observed. CUDA throughput and
gameplay impact remain unmeasured. Keep off the live server.

## Phase 2 runtime decision

Keep the acceleration flags off during gameplay. Ten independent server
boots regenerated the same 70 missing chunks each, at idle priority with
three logical processors and a 15 GiB heap. The tick probe recorded
NeoForge pre/post elapsed times in memory and flushed at shutdown.
There were no players. Startup, cloning and staging are excluded.

| Cache | Seconds for each generation run | p95 tick ms | p99 tick ms |
| --- | --- | --- | --- |
| Neither | 345.1 / 340.8 / 333.5 | 5.84 / 4.97 / 5.12 | 14.15 / 13.17 / 12.77 |
| Cave | 284.0 / 280.2 | 4.81 / 5.05 | 11.33 / 8.22 |
| Abyssia | 170.2 / 170.1 | 5.23 / 5.75 | 8.39 / 10.17 |
| Both | 152.2 / 123.5 / 104.9 | 15.79 / 5.78 / 6.25 | 72.71 / 10.51 / 16.52 |

The last combined run alone used two classifier threads. All other trials
used one. Reusable GPU buffers were disabled. Stream calibration varied.
The combined configuration family missed the 5% regression goal for
median p95 and p99 and had one 5.96 s tick. The cause is unresolved.
This is a generation stress test. It does not establish live latency or
a causal attribution to a particular cache.

Thirteen comparisons found zero biome differences. The two consecutive
control pairs differed in 28,253 and 41,988 block states. Matched
control/combined comparisons differed in 56,424, 41,001 and 32,160.
Generated blocks are not reproducible enough to infer exact equivalence.

An isolated CUDA coarse-model test using seeded input matched all
393,216 output floats across 16 pairs. Median host overhead fell from
0.408 to 0.206 ms, but median total time changed from 7.78 to 7.70 ms
while mean time increased. GPU utilization sampling was too short for an
occupancy claim. Full cold terrain pipeline throughput remains unknown.
