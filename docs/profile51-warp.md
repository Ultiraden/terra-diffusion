# Profile 51 cellular biome warp

This is the generator change for [ulti-world issue 126](https://github.com/Ultiraden/ulti-world/issues/126).
It only affects Terrain Diffusion cellular selectors with 1,024-block spacing.
Activation is process-wide. Launch an isolated server copy with the JVM argument
`-Dultira.biomeWarp=v1` before the Java main class or NeoForge argument file.
Any other value or an absent property keeps the original geometry. Check a
selector debug decision for `cellular-v1+warp-v1`. The saved policy still says
`cellular-v1`, so keep the exact JAR and startup argument with the save and
its backup. A reload cannot switch modes. Do not mix modes across restarts
of a world in active generation.

## Build and test on Java 21

From the repository root in PowerShell, run

    ./scripts/build-profile51-warp.ps1 -DeployedJar '<path to original m1.10-ocean-depth.2 CUDA JAR>'

The script checks the input SHA-256, builds the selector classes against the
actual deployment, and updates a private copy under a fresh build directory.
This retains downstream ocean and river code absent from this source tree.
It runs the same synthetic tests against the input, disabled overlay and
enabled overlay, then prints the output path and digest. The JAR update
includes build timestamps, so compare the class payload when validating a
separate rebuild. Keep a single copy in the test server's mods directory.

## Geometry

Each displacement component sums four smooth, seeded value-noise fields.
The two broad and fine rotated layers alternate with ordinary X/Z layers.

| Grid interval in blocks | Maximum displacement per axis | Grid |
| ---: | ---: | --- |
| 1536 | 192 | rotated |
| 480 | 72 | X/Z |
| 128 | 24 | rotated |
| 36 | 6 | X/Z |

The 294-block bound expands the tile's scratch rectangle in each direction
before caching the surrounding sites. The query uses the displaced cell and
its eight neighbors. All interpolation uses absolute coordinates, including
for negative positions. The selector keeps the original site labels, tie
order, hard eligibility, priority, weights, fallback and terrain samples.
A change in site can still select the same biome or a locally eligible one.
Climate-driven boundaries may stay visible.

The geometry test compares 50,000 point and tile queries against an independent
7×7 search, including world edges, negative positions, ineligible entries and
512-block spacing. It also pins signatures over 1,048,576 positions at a
16-block interval, then measures a synthetic warmed 32-land candidate fixture.
Time per column excludes Minecraft, terrain inference and disk I/O.

This overlay cannot rewrite existing chunks. Validate new terrain, saved
biomes and crossings on an isolated copy before migration. For complete
rollback after generation, restore the associated offline snapshot, original
JAR and original JVM arguments together. Disabling the flag alone leaves
already-generated chunks unchanged.
