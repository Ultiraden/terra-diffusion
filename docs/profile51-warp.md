# Profile 51 cellular biome warp

This is the generator change for [ulti-world issue 126](https://github.com/Ultiraden/ulti-world/issues/126).
It only affects Terrain Diffusion cellular selectors with 1,024-block spacing.
Activation is process-wide. The default is the original geometry. For the
unbounded warp use `-Dultira.biomeWarp=v1` before the Java main class or
NeoForge argument file. Its debug decision is `cellular-v1+warp-v1`.
The saved policy still says `cellular-v1`, so keep the exact JAR and JVM arguments with the save and
its backup. A reload cannot switch modes. Do not mix modes across restarts
of a world in active generation.

## Optional rectangular pilot

For an isolated test world, supply both JVM arguments below. These example
coordinates are synthetic and cover six chunks on each axis.

    -Dultira.biomeWarp=rect-v1 -Dultira.biomeWarpRect=-48,-48,48,48,16,24

Fields are `minX,minZ,maxXExclusive,maxZExclusive,buffer,ramp`, all integer
**world blocks**. Multiply chunk coordinates by 16, adding one to the last
included chunk coordinate on each axis before multiplying for the upper bounds.
The rectangle must fit the world. Each side must exceed twice the sum of the
nonnegative buffer and positive ramp. Malformed, missing or incompatible
rectangle arguments fail during selector initialization. An unset mode with
no rectangle keeps the original geometry.

Each axis retains the original placement outside the rectangle and for the
first and last `buffer` blocks. The next `ramp` blocks transition smoothly with
the cubic function `t²(3−2t)` at fractions `1/(ramp+1)` through `ramp/(ramp+1)`.
The two weights multiply before scaling the coordinate displacement. This
keeps the corners smooth and the calculation independent of tile boundaries.
Check for `cellular-v1+warp-rect-v1` inside the active area and `cellular-v1`
outside it, including the buffer.

In this example, the outer 16 blocks retain the original selector, and only
the central 16 × 16 reach full strength. A 24-block ramp with displacement
up to 294 blocks per axis can compress or fold boundaries and create small
biome islands. Use a larger area and a wider ramp to evaluate aesthetics.
The rectangle only controls biome site selection. It does not limit chunk
generation, protect player data, or contain terrain features that span chunks.
Generation order, structures, tree placement and neighboring writes still
need separate validation.

## Build and test on Java 21

From the repository root in PowerShell, run

    ./scripts/build-profile51-warp.ps1 -DeployedJar '<path to original m1.10-ocean-depth.2 CUDA JAR>'

The script checks the input SHA-256, builds the selector classes against the
actual deployment, and updates a private copy under a fresh build directory.
This retains downstream ocean and river code absent from this source tree.
It runs the same synthetic tests against the input, disabled overlay and
enabled overlay, then checks rectangular mode before printing the output path
and digest. The JAR update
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
