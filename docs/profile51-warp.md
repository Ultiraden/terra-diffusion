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

## Rectangular flow

Use this opt-in mode to avoid folding the site field across a short ramp.
The rectangle uses the same six fields as above. For example, use the
following JVM arguments with a synthetic six-chunk square.

    -Dultira.biomeWarp=rect-flow-v1 -Dultira.biomeWarpRect=-48,-48,48,48,8,32

The selector reports `cellular-v1+warp-rect-flow-v1` at active columns.
The outer eight blocks in this example keep their original site queries.
The flow takes eight simultaneous X/Z steps. Each step evaluates the
noise at the current fractional position and the smooth edge weight at
its block center. The weight on each axis uses the distance from that
center to the inner edge of the buffer divided by the ramp width, clamped
to [0,1] and smoothed with the cubic above. Both weights multiply.

For ramp width R and velocity vector v, the smooth speed limiter returns
`v / sqrt(1 + |v|² / (0.65 R)²)`. The total path length is at most 0.65 R
blocks, and displacement is bounded by 294 blocks on each axis. At R = 32
the path can travel up to 20.8 blocks. A pilot with all original boundaries
inside the buffer or near the start of the ramp may show no visible change.
Active columns pay for up to eight noise evaluations per axis.

### Why each flow step preserves orientation

On a unit noise grid, either partial derivative of scalar value noise is
bounded by 3 because the sample range spans 2 and the maximum cubic slope
is 1.5. Grid rotation preserves Euclidean lengths. For two components the
field's Jacobian norm is at most
`6 (192/1536 + 72/480 + 24/128 + 6/36) = 3.775`.
The radial speed limiter has derivative norm at most one. The edge
weight gradient is bounded by `1.5 sqrt(2) / R`, so the displacement
in one step has Lipschitz constant at most
`(3.775 + 0.65 × 1.5 sqrt(2)) / 8 < 0.65`.
Adding this displacement to the identity keeps distinct points apart
and the Jacobian determinant positive. Composing the eight steps preserves
these properties in continuous arithmetic. Points in the fixed exterior
cannot collide with interior points.

This argument covers the continuous sampling map. Discrete biome storage,
local climate filters, terrain, and rounding can still produce isolated
patches. Inspect the regenerated biome grid and edge crossings separately.
The offline tests check negative coordinates, tile alignment, unchanged
exterior, bounded displacement and numerical orientation at fractional
locations across several ramp widths.

## Build and test on Java 21

From the repository root in PowerShell, run

    ./scripts/build-profile51-warp.ps1 -DeployedJar '<path to original m1.10-ocean-depth.2 CUDA JAR>'

The script checks the input SHA-256, builds the selector classes against the
actual deployment, and updates a private copy under a fresh build directory.
This retains downstream ocean and river code absent from this source tree.
It runs the same synthetic tests against the input, disabled overlay and
enabled overlay, then checks both rectangular modes before printing the output path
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

## Opt-in ocean trial v3

In the offline Profile 51 rect-flow-v1 configuration only, add
`-Dultira.oceanBlend=true` to sample the cellular label at an extra
displacement for Environment.ocean. Default off. Spacing must be 1024.
Eligibility and priority still use the original local context. This changes
biome IDs, with no direct edits to elevation, blocks, water or old saves.
Downstream features may respond differently. The base flow proof does
not apply to the added noise. Local folds and small islands are deliberate.
The four amplitudes sum to 176 blocks per axis. A common scale caps the
combined offset at the existing 294 block scratch halo, with the existing
rectangle fade and unchanged buffer.

Standalone OceanBlendTest exercises signed coordinates, partition invariance,
all environment types, disabled margins and active changes. Run in its own
JVM because the flags are static. The offline trial used the same five
768-square windows, including a mixed coastline and land control, for all
variants. V1 favored larger lobes. V2 added fine noise. V3 gives the strongest
fragmentation. Of 133,320 ocean quart positions, 7,351 changed versus base
flow. All 51,000 land samples matched. These windows deliberately include
boundaries. Do not extrapolate that rate to a whole world. No chunk,
decoration, fluid or client test was performed. Do not activate in an
existing world without an explicit transition plan and review.

## Ocean macro comparison

These two offline modes replace nearest-site label selection **only** in
ocean, with default spacing and an active rect-flow-v1 rectangle. Set one
of the following JVM options in a fresh process.

* `-Dultira.oceanMacro=province` uses rotated, warped fields with 2,430
  and 1,960 block lattice intervals.
* `-Dultira.oceanMacro=contour` uses 3,670 and 2,620 block intervals
  plus an elevation-dependent displacement. Classification elevation is
  a terrain proxy. The sampled contexts had no physical bathymetry.
  Missing elevation produces zero extra displacement.
* `-Dultira.oceanMacro=off` is the default. Only this mode considers
  `ultira.oceanBlend`, so the existing v3 comparison remains available.

Intervals define smooth field scales, not measured biome diameters. Both
variants omit fine edge noise. They change the regional field throughout
the active rectangle, including its ramp, and preserve the zero-weight
buffer. Do not use the rectangle as a fade into existing saved terrain.
The debug decision records the original reference site, whose quantile
does not choose the winner when the algorithm has an ocean macro suffix.

At each position the original catalog filter, hard climate limits,
priority and fallback order still determine eligibility. Each admitted
entry in the winning tier has its own pair of Gaussian fields computed
from the world seed and stable catalog ID. A quadratic B-spline smooths
each field in the same warped coordinates. Squared radius gives an
exponential race time up to a common local scale. Dividing by relative
weight and choosing the shortest time gives each eligible entry its
configured share in expectation across independent fields. Actual areas
in a finite map can vary substantially, especially for large fields and
rare biomes. A change in the eligible set can still produce a sharp edge.

Run OceanMacroTest and OceanBlendTest in separate JVMs for each variant.
OceanMacroTest samples 8,192 locations across eight synthetic seeds with
fixed 1:3 weights. The lower-weight shares measured 25.88% (province)
and 25.48% (contour). It also checks tier rejection, irrelevant entries,
missing elevation, depth response and non-default spacing. OceanBlendTest
checks signed tiles, rectangle scope and partition independence.

## Hybrid ocean review

Use `-Dultira.oceanMacro=hybrid` with the global rect-flow-v1 test
settings. Adding `-Dultira.oceanBlend=true` enables detail at 55% of the
v3 displacement amplitude in the field coordinates. Both are opt-in.
Hybrid uses a lighter elevation influence than contour, preserves local
eligibility and uses independent per-entry fields. Elevation is a proxy
for depth. Hard eligibility boundaries can still look abrupt.

We screened 400 deterministic field variants at 80-block intervals in
the archived ocean tiles, favoring baseline ID retention, similar area
shares, and avoiding dominance by any one biome. The resulting fixed
salt 2 changes only the hybrid field. No world seed or location is
embedded. This selection is calibrated on one footprint. Other seeds
and areas may have different diversity. It does not guarantee quotas.

Full-resolution archived review retained all 15 baseline ocean IDs
across 1,864,071 ocean quarts in both versions. With detail, frozen
trench recovered to 30,089 samples and twilight reef to 226,440. The
largest four-connected patch reached 299,277 quarts compared with
191,584 in v3. Of the ocean samples 1,719,682 switched ID versus the
baseline. All 290,648 replayed land and 3,937 river quarts matched.
The detailed five-window replay matched an independent cached terrain
classification byte for byte (184,320 samples). No decorated chunk,
migration or existing-boundary compatibility check is implied.
