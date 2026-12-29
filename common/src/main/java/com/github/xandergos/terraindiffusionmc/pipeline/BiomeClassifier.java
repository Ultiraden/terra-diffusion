package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.catalog.BiomeCatalog;
import com.github.xandergos.terraindiffusionmc.catalog.WorldClassificationPublication;
import com.github.xandergos.terraindiffusionmc.catalog.BiomePalette;
import com.github.xandergos.terraindiffusionmc.catalog.CoherentBiomeSelector;
import java.util.concurrent.*;
import java.util.function.Consumer;

// Rule-based biome classifier port of _classify_biome in minecraft_api.py
public final class BiomeClassifier {
    // Fixed-seed noise instances (matching Python's module-level _TEMP_NOISE etc.)
    private static final FastNoiseLite TEMP_NOISE, TEMP_NOISE_FINE;
    private static final FastNoiseLite PRECIP_NOISE;

    static {
        TEMP_NOISE = makeFnl(12345, 1f/500f, 3, 2f, 0.5f);
        TEMP_NOISE_FINE = makeFnl(54321, 1f/128f, 2, 2f, 0.5f);
        PRECIP_NOISE = makeFnl(12345, 1f/500f, 5, 2f, 0.5f);
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private static FastNoiseLite makeFnl(int seed, float freq, int oct, float lac, float gain) {
        FastNoiseLite fnl = new FastNoiseLite(seed);
        fnl.SetNoiseType(FastNoiseLite.NoiseType.Perlin);
        fnl.SetFrequency(freq);
        fnl.SetFractalType(FastNoiseLite.FractalType.FBm);
        fnl.SetFractalOctaves(oct);
        fnl.SetFractalLacunarity(lac);
        fnl.SetFractalGain(gain);
        return fnl;
    }

    private static final float NATIVE_RESOLUTION_M = WorldPipelineModelConfig.nativeResolution();

    private static final float TREELINE_START_M = 1500f;

    private static final float TREELINE_END_M = 3500f;

    private static final float TREELINE_SUMMER_MIN_C = 5f;

    private static final float TREELINE_SUMMER_FULL_C = 12f;

    private static final float TREELINE_MEAN_MIN_C = -12f;

    private static final float TREELINE_MEAN_FULL_C = -2f;

    private static final float SNOW_TIER1_START_C = -5f;

    private static final float SNOW_TIER1_END_C = -7.5f;

    private static final float SNOW_TIER2_END_C = -10f;

    private static final int LAYERS_PER_TIER = 7;

    private static final int SNOW_BLOCK_DEPTH = 8;

    private static final int MAX_SNOW_DEPTH = SNOW_BLOCK_DEPTH + LAYERS_PER_TIER;

    // Biome IDs
    static final short PLAINS = 1, RIVER = 7, FROZEN_RIVER = 11;
    static final short SNOWY_PLAINS = 3, DESERT = 5, SWAMP = 6;
    static final short FOREST = 8, TAIGA = 15, SNOWY_TAIGA = 16, SAVANNA = 17;
    static final short WINDSWEPT_HILLS = 19, JUNGLE = 23, BADLANDS = 26, MEADOW = 29;
    static final short GROVE = 31, SNOWY_SLOPES = 32, FROZEN_PEAKS = 33, STONY_PEAKS = 35;
    static final short WARM_OCEAN = 41, OCEAN = 44, COLD_OCEAN = 46, FROZEN_OCEAN = 48;
    static final short FOREST_SPARSE = 108, TAIGA_SPARSE = 115, SNOWY_TAIGA_SPARSE = 116;

    // Classify biomes for a grid of pixels
    public static short[] classify(float[] elev, float[] climate, int i0, int j0,
                                    float[] elevPadded, int H, int W, float pixelSizeM) {
        return classify(elev, climate, i0, j0, elevPadded, H, W, pixelSizeM, null, null);
    }

    public static short[] classify(float[] elev, float[] climate, int i0, int j0,
                                    float[] elevPadded, int H, int W, float pixelSizeM,
                                    byte[] snowLayersOut, boolean[] riverMask) {
        return classify(elev, climate, i0, j0, elevPadded, H, W, pixelSizeM,
            snowLayersOut, riverMask, new BiomeCatalog.Snapshot<>(false, java.util.List.of()));
    }

    public static short[] classify(float[] elev, float[] climate, int i0, int j0,
                                    float[] elevPadded, int H, int W, float pixelSizeM,
                                    byte[] snowLayersOut, boolean[] riverMask,
                                    BiomeCatalog.Snapshot<?> catalog) {
        return classify(elev,climate,i0,j0,elevPadded,H,W,pixelSizeM,snowLayersOut,riverMask,catalog,ignored -> {});
    }

    public static short[] classify(float[] elev, float[] climate, int i0, int j0,
                                    float[] elevPadded, int H, int W, float pixelSizeM,
                                    byte[] snowLayersOut, boolean[] riverMask,
                                    BiomeCatalog.Snapshot<?> catalog,
                                    Consumer<TerralithCatalogBridge.Diagnostics> diagnostics) {
        return classify(elev,climate,i0,j0,elevPadded,H,W,pixelSizeM,snowLayersOut,riverMask,catalog,diagnostics,null);
    }

    public static short[] classify(float[] elev, float[] climate, int i0, int j0,
                                    float[] elevPadded, int H, int W, float pixelSizeM,
                                    byte[] snowLayersOut, boolean[] riverMask,
                                    BiomeCatalog.Snapshot<?> catalog,
                                    Consumer<TerralithCatalogBridge.Diagnostics> diagnostics,
                                    BiomeDebugTrace.Tile debugTile) {
        return classifyInternal(elev,climate,i0,j0,elevPadded,H,W,pixelSizeM,snowLayersOut,riverMask,catalog,diagnostics,debugTile,null,null);
    }
    public static <B> int[] classifyGeneric(float[] elev,float[] climate,int i0,int j0,float[] elevPadded,
            int H,int W,float pixelSizeM,byte[] snowLayersOut,boolean[] riverMask,
            WorldClassificationPublication<B> publication,BiomeDebugTrace.Tile debugTile){
        if(!publication.policy().generic())throw new IllegalArgumentException("generic dispatch requires saved generic policy");
        int[] indexes=new int[H*W];
        classifyInternal(elev,climate,i0,j0,elevPadded,H,W,pixelSizeM,snowLayersOut,riverMask,publication.catalog(),ignored->{},debugTile,publication,indexes);
        return indexes;
    }
    private static <B> short[] classifyInternal(float[] elev,float[] climate,int i0,int j0,float[] elevPadded,
            int H,int W,float pixelSizeM,byte[] snowLayersOut,boolean[] riverMask,BiomeCatalog.Snapshot<?> catalog,
            Consumer<TerralithCatalogBridge.Diagnostics> diagnostics,BiomeDebugTrace.Tile debugTile,
            WorldClassificationPublication<B> publication,int[] indexes){
        short[] out = new short[H * W];
        for (int i = 0; i < H * W; i++) out[i] = PLAINS;

        if (climate == null || climate.length < 4 * H * W) {
            if(indexes!=null)throw new IllegalStateException("generic classification requires precise climate");
            if (debugTile != null) debugTile.missingClimate(pixelSizeM);
            return out;
        }

        if (publication!=null && (H!=W || (W&(W-1))!=0))
            throw new IllegalArgumentException("generic classifier requires bounded canonical square");
        float[] slopeRatio = computeSlopeRatio(elevPadded, H, W, pixelSizeM);
        float[] tempNoise = new float[H * W];
        float[] precipNoiseFact = new float[H * W];
        float[] snowNoise = new float[H * W];
        if (publication != null && publication.selector() != null && debugTile == null && H >= 128
                && Integer.getInteger("ultira.classifierThreads", 1) == 2
                && Runtime.getRuntime().availableProcessors() >= 3
                && Thread.currentThread().getName().equals("terrain-diffusion-inference")) {
            // Split only untraced generic tiles. Both tasks retain the canonical tile
            // geometry, use separate selector scratch and write disjoint row ranges.
            int split = H / 2;
            CompletableFuture<Void> lower;
            try {
                lower = CompletableFuture.runAsync(() -> classifyRows(elev,climate,i0,j0,elevPadded,H,W,
                    pixelSizeM,snowLayersOut,riverMask,catalog,diagnostics,null,publication,indexes,out,
                    slopeRatio,tempNoise,precipNoiseFact,snowNoise,split,H), RowWorker.POOL);
            } catch (RejectedExecutionException busy) {
                lower = null; // No queue, no blocking on admission. Fall back to the caller.
            }
            if (lower != null) {
                try {
                    classifyRows(elev,climate,i0,j0,elevPadded,H,W,pixelSizeM,snowLayersOut,riverMask,
                        catalog,diagnostics,null,publication,indexes,out,slopeRatio,tempNoise,precipNoiseFact,
                        snowNoise,0,split);
                } catch (RuntimeException | Error failure) {
                    // Don't expose the output until all writes have stopped. Retain
                    // row-major error precedence if both halves failed.
                    try { lower.join(); } catch (CompletionException ignored) {}
                    throw failure;
                }
                try { lower.join(); }
                catch (CompletionException failure) {
                    if (failure.getCause() instanceof RuntimeException e) throw e;
                    if (failure.getCause() instanceof Error e) throw e;
                    throw failure;
                }
                return out;
            }
        }
        classifyRows(elev,climate,i0,j0,elevPadded,H,W,pixelSizeM,snowLayersOut,riverMask,catalog,
            diagnostics,debugTile,publication,indexes,out,slopeRatio,tempNoise,precipNoiseFact,snowNoise,0,H);
        return out;
    }

    private static final class RowWorker {
        static final ThreadPoolExecutor POOL = new ThreadPoolExecutor(0, 1, 20, TimeUnit.SECONDS,
            new SynchronousQueue<>(), task -> {
                Thread t = new Thread(task, "terrain-diffusion-classifier");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });
    }

    private static <B> void classifyRows(float[] elev,float[] climate,int i0,int j0,float[] elevPadded,
            int H,int W,float pixelSizeM,byte[] snowLayersOut,boolean[] riverMask,BiomeCatalog.Snapshot<?> catalog,
            Consumer<TerralithCatalogBridge.Diagnostics> diagnostics,BiomeDebugTrace.Tile debugTile,
            WorldClassificationPublication<B> publication,int[] indexes,short[] out,float[] slopeRatio,
            float[] tempNoise,float[] precipNoiseFact,float[] snowNoise,int start,int end) {
        GenericBiomeRoutes<B> routes=publication==null?null:new GenericBiomeRoutes<>(publication.palette());

        for (int r = start; r < end; r++) {
            for (int c = 0; c < W; c++) {
                int idx = r * W + c;
                float nx = j0 + c, ny = i0 + r;
                float tnc = TEMP_NOISE.GetNoise(nx, ny);
                float tnf = TEMP_NOISE_FINE.GetNoise(nx, ny);
                tempNoise[idx] = 0.4f * tnc + 0.2f * tnf;

                float pn = PRECIP_NOISE.GetNoise(nx, ny);
                precipNoiseFact[idx] = 1.0f + 0.2f * pn;

                // Snow and temperature share the same seeds, frequencies and octaves.
                snowNoise[idx] = 3.0f * tnc + 2.0f * tnf;
            }
        }

        // Process per-pixel
        TerrainSample sample = new TerrainSample();
        boolean useTerralith = publication==null ? TerralithCompat.isActive() : routes.terralith();
        CoherentBiomeSelector<BiomePalette.Entry<B>> selector=publication==null?null:publication.selector();
        CoherentBiomeSelector<BiomePalette.Entry<B>>.Scratch scratch=selector==null?null:selector.canonicalScratch(j0,i0,W);
        MutableSampleCatalogContext genericContext=publication==null?null:new MutableSampleCatalogContext();
        boolean catalogOnly=publication!=null&&publication.policy().catalogOnly();
        TransitionalRiverProgram rivers=publication!=null && !catalogOnly && catalog.active()?new TransitionalRiverProgram(catalog):null;
        // Failed initial loading remains the explicitly documented legacy path.
        // A valid empty catalog is active and therefore cannot enable old gates.
        TerralithCatalogBridge bridge = publication==null && useTerralith && catalog.active() ? new TerralithCatalogBridge(catalog) : null;

        for (int r = start; r < end; r++) {
            for (int c = 0; c < W; c++) {
                int idx = r * W + c;
                float elevVal   = elev[idx];
                float altM      = Math.max(0f, elevVal);
                float slope     = slopeRatio[idx];

                // Climate channels: [0]=temp, [1]=t_season, [2]=precip, [3]=p_cv
                float temp     = climate[idx] + tempNoise[idx];
                float tSeason  = climate[H * W + idx];
                float precip   = Math.max(0f, climate[2 * H * W + idx]) * precipNoiseFact[idx];
                float pCV      = climate[3 * H * W + idx];

                // Derived climate variables
                float tStd     = tSeason / 100f;
                float tEff     = Math.max(0f, temp + 0.5f * tStd);
                float pet      = Math.max(250f, 250f + 25f * tEff + 0.7f * tEff * tEff);
                float aridity  = precip / Math.max(1f, pet);
                float seasonPenalty = 1f - 0.35f * Math.min(1f, pCV / 100f);
                float treeMoisture = aridity * seasonPenalty;

                // Growing season
                float amplitude = tStd * 1.414f;
                float growingSeason;
                if (amplitude < 0.1f) {
                    growingSeason = temp > 5f ? 365f : 0f;
                } else {
                    float x = (5f - temp) / amplitude;
                    if (x <= -1f) growingSeason = 365f;
                    else if (x >= 1f) growingSeason = 0f;
                    else growingSeason = 365f * (0.5f - (float) Math.asin(Math.max(-1f, Math.min(1f, x))) / (float) Math.PI);
                }

                float gsFactor = Math.max(0f, Math.min(1f, (growingSeason - 60f) / (150f - 60f)));
                float effTreeMoisture = treeMoisture * gsFactor;

                float summerMaxC = temp + 1.414f * tStd;
                float altitudeLimit = clamp01(1f
                        - (altM - TREELINE_START_M) / (TREELINE_END_M - TREELINE_START_M));
                float summerLimit = clamp01((summerMaxC - TREELINE_SUMMER_MIN_C)
                        / (TREELINE_SUMMER_FULL_C - TREELINE_SUMMER_MIN_C));
                float meanColdLimit = clamp01((temp - TREELINE_MEAN_MIN_C)
                        / (TREELINE_MEAN_FULL_C - TREELINE_MEAN_MIN_C));
                effTreeMoisture *= Math.min(altitudeLimit, Math.min(summerLimit, meanColdLimit));

                // Slope-dependent bare threshold
                float moistureFactor = Math.max(0f, Math.min(1f, (treeMoisture - 0.35f) / 0.45f));
                float bareThreshold = 0.7f + (1.19f - 0.7f) * moistureFactor;

                // Tree coverage classification
                boolean treesNone = effTreeMoisture < 0.2f;
                boolean tooArid   = treeMoisture < 0.05f;
                boolean tooCold   = growingSeason < 60f;
                boolean barren    = tooArid || tooCold;
                boolean treesSparse    = !treesNone && effTreeMoisture < 0.5f;
                boolean treesForest    = !treesNone && effTreeMoisture >= 0.5f && effTreeMoisture < 0.8f;
                boolean treesDense     = !treesNone && effTreeMoisture >= 0.8f && effTreeMoisture < 1.3f;
                boolean treesRainforest = !treesNone && effTreeMoisture >= 1.3f;

                // Slope overrides
                boolean slopeMedium = slope >= 0.62f && slope < bareThreshold;
                boolean slopeBare   = slope >= bareThreshold;
                if (slopeMedium) {
                    if (treesForest || treesDense || treesRainforest) { treesSparse = true; }
                    treesForest = treesForest && false; treesDense = false; treesRainforest = false;
                }
                if (slopeBare) {
                    treesNone = true; treesSparse = false; treesForest = false;
                    treesDense = false; treesRainforest = false;
                }

                // Snow classification
                float snowTemp = temp + snowNoise[idx];
                boolean isSteep = slope > 0.78f;
                boolean hasSnow = snowTemp < 0f && precip > 150f && !isSteep;

                // Elevation/temp bands
                boolean isOcean   = elevVal < 0f;
                boolean mountains = altM > 2500f;
                boolean lowland   = altM < 200f;
                boolean frozen    = temp < -7f;
                boolean cold      = temp >= -7f && temp < 5f;
                boolean cool      = temp >= 5f  && temp < 12f;
                boolean temperate = temp >= 12f && temp < 20f;
                boolean warm      = temp >= 20f && temp < 26f;
                boolean hot       = temp >= 26f;

                sample.worldX = j0 + c;
                sample.worldZ = i0 + r;
                sample.elev = elevVal;
                sample.altM = altM;
                sample.slope = slope;
                sample.temp = temp;
                sample.tStd = tStd;
                sample.precip = precip;
                sample.pCV = pCV;
                sample.aridity = aridity;
                sample.treeMoisture = treeMoisture;
                sample.growingSeason = growingSeason;
                sample.effTreeMoisture = effTreeMoisture;
                sample.bareThreshold = bareThreshold;
                sample.treesNone = treesNone;
                sample.treesSparse = treesSparse;
                sample.treesForest = treesForest;
                sample.treesDense = treesDense;
                sample.treesRainforest = treesRainforest;
                sample.barren = barren;
                sample.tooArid = tooArid;
                sample.tooCold = tooCold;
                sample.slopeMedium = slopeMedium;
                sample.slopeBare = slopeBare;
                sample.hasSnow = hasSnow;
                sample.isOcean = isOcean;
                sample.coast = elevVal >= 0f && (riverMask == null || !riverMask[idx])
                        && TerrainSample.touchesOcean(elevPadded, W, r, c);
                sample.mountains = mountains;
                sample.lowland = lowland;
                sample.frozen = frozen;
                sample.cold = cold;
                sample.cool = cool;
                sample.temperate = temperate;
                sample.warm = warm;
                sample.hot = hot;

                boolean traced = debugTile != null && debugTile.watches(sample.worldX,sample.worldZ);
                BiomeDebugTrace.Selection selection = traced && bridge != null ? new BiomeDebugTrace.Selection() : null;
                if (bridge != null) bridge.observeSelection(selection);
                String route = null, fallback = "none";
                short biome;
                BiomeCatalog.Candidate<BiomePalette.Entry<B>> genericChoice=null;
                BiomeCatalog.Entry riverChoice=null;
                CoherentBiomeSelector.Decision genericDecision=null;
                if(publication!=null) {
                    boolean wet=riverMask!=null && riverMask[idx];
                    genericContext.update(sample,wet);
                    if(catalogOnly) {
                        genericChoice=selector.select(genericContext,sample.worldX,sample.worldZ,scratch);
                        if(genericChoice==null)throw new IllegalStateException("Catalog-only biome selection failed: seed="+publication.worldSeed()
                            +" scale="+publication.worldScale()+" column="+sample.worldX+","+sample.worldZ+" revision="+publication.revision()
                            +" catalog="+BiomeDebugTrace.digest(catalog)+" environment="+genericContext.environment()+" noMatch="+scratch.noMatch()+"; no substitute biome");
                        biome=0;indexes[idx]=genericChoice.biome().index();
                        if(traced){route="catalog-only-cellular";genericDecision=scratch.decision();}
                    }else if(!sample.isOcean && wet) {
                        biome=sample.temp<=-3f?FROZEN_RIVER:RIVER;
                        if(sample.temp>-3f && rivers!=null) {
                            riverChoice=rivers.choose(genericContext);
                            if(riverChoice!=null)biome=TerralithBiomeIds.WARM_RIVER;
                        }else if(sample.temp>-3f && useTerralith && sample.temp>=WARM_RIVER_MIN_C)biome=TerralithBiomeIds.WARM_RIVER;
                        indexes[idx]=routes.index(biome);
                        if(traced)route=sample.temp<=-3f?"frozen-river":rivers!=null?"generic-transitional-warm-river":"generic-inactive-legacy-river";
                    }else if(selector!=null) {
                        genericChoice=selector.select(genericContext,sample.worldX,sample.worldZ,scratch);
                        biome=genericChoice==null?classifyVanilla(sample):0;
                        indexes[idx]=genericChoice==null?routes.index(biome):genericChoice.biome().index();
                        if(traced){route="generic-cellular";genericDecision=scratch.decision();if(genericChoice==null)fallback=scratch.noMatch()+" -> existing fallback palette";}
                    }else {
                        biome=useTerralith?TerralithClassifier.pick(sample):TerralithClassifier.NONE;
                        if(biome==TerralithClassifier.NONE)biome=classifyVanilla(sample);
                        indexes[idx]=routes.index(biome);
                        if(traced)route="generic-inactive-legacy";
                    }
                } else if (!sample.isOcean && riverMask != null && riverMask[idx]) {
                    biome = riverBiome(sample, useTerralith, bridge);
                    if (traced) {
                        route = sample.temp <= -3f ? "frozen-river" : bridge != null ? "bridge-warm-river" : "legacy-river";
                        if (bridge != null && sample.temp > -3f && bridge.lastNoMatch() != TerralithCatalogBridge.NoMatch.NONE)
                            fallback = bridge.lastNoMatch()+" -> minecraft:river";
                    }
                } else {
                    biome = TerralithClassifier.NONE;
                    if (useTerralith) {
                        biome = bridge == null ? TerralithClassifier.pick(sample) : bridge.pick(sample);
                    }
                    if (biome == TerralithClassifier.NONE) {
                        if (traced) fallback = (bridge == null ? "policy NONE" : bridge.lastNoMatch().toString()) + " -> existing fallback palette";
                        biome = classifyVanilla(sample);
                    }
                    if (traced) route = bridge != null ? "catalog-ordered-bridge" : useTerralith ? "inactive-catalog-legacy" : "existing-fallback-palette";
                }

                out[idx] = biome;
                if (snowLayersOut != null) {
                    snowLayersOut[idx] = snowDepthFor(sample);
                }
                if(traced && publication!=null)debugTile.captureGeneric(sample,riverMask!=null && riverMask[idx],pixelSizeM,
                    route,indexes[idx],publication.palette().at(indexes[idx]).id(),snowLayersOut==null?-1:Byte.toUnsignedInt(snowLayersOut[idx]),
                    genericChoice==null?(riverChoice==null?null:riverChoice.id()):genericChoice.definition().id(),fallback,
                    publication.policy().spacingBlocks(),publication.palette().id(),genericDecision);
                if (traced && publication==null) debugTile.capture(sample,riverMask != null && riverMask[idx],pixelSizeM,
                    bridge != null ? "legacy-bridge" : useTerralith ? "legacy" : "existing-fallback-palette",
                    route,biome,snowLayersOut == null ? -1 : Byte.toUnsignedInt(snowLayersOut[idx]),selection,fallback);
            }
        }
        if (bridge != null) diagnostics.accept(bridge.diagnostics());
    }

    private static byte snowDepthFor(TerrainSample s) {
        float temp = s.temp;
        if (temp > SNOW_TIER1_START_C) {
            return 1;
        }

        if (temp > SNOW_TIER1_END_C) {
            float step = (SNOW_TIER1_START_C - SNOW_TIER1_END_C) / LAYERS_PER_TIER;
            int layers = 1 + (int) ((SNOW_TIER1_START_C - temp) / step);
            return (byte) Math.max(1, Math.min(LAYERS_PER_TIER, layers));
        }

        float step = (SNOW_TIER1_END_C - SNOW_TIER2_END_C) / LAYERS_PER_TIER;
        int stacked = 1 + (int) ((SNOW_TIER1_END_C - temp) / step);
        int depth = SNOW_BLOCK_DEPTH + Math.max(1, Math.min(LAYERS_PER_TIER, stacked));
        return (byte) Math.min(MAX_SNOW_DEPTH, depth);
    }

    private static final float WARM_RIVER_MIN_C = 28f;

    private static short riverBiome(TerrainSample s, boolean useTerralith) {
        return riverBiome(s, useTerralith, null);
    }

    private static short riverBiome(TerrainSample s, boolean useTerralith, TerralithCatalogBridge bridge) {
        if (s.temp <= -3f) {
            return FROZEN_RIVER;
        }
        if (bridge != null) {
            short warm = bridge.warmRiver(s);
            return warm == TerralithCatalogBridge.NONE ? RIVER : warm;
        }
        if (useTerralith && s.temp >= WARM_RIVER_MIN_C) {
            return TerralithBiomeIds.WARM_RIVER;
        }
        return RIVER;
    }

    private static short classifyVanilla(TerrainSample s) {
        short biome = PLAINS;

        if (s.isOcean) {
            if (s.frozen) biome = FROZEN_OCEAN;
            else if (s.cold) biome = COLD_OCEAN;
            else if (s.warm || s.hot) biome = WARM_OCEAN;
            else biome = OCEAN;
        } else if (s.mountains) {
            if (s.slopeBare) {
                biome = s.hasSnow ? FROZEN_PEAKS : STONY_PEAKS;
            } else if (s.hasSnow) {
                if (s.treesNone) biome = SNOWY_SLOPES;
                else if (s.treesSparse || s.treesForest) biome = SNOWY_TAIGA_SPARSE;
                else biome = SNOWY_TAIGA;
            } else if (s.treesNone) {
                if (s.barren) biome = WINDSWEPT_HILLS;
                else if (s.treeMoisture < 0.35f || s.precip < 350f) biome = GROVE;
                else biome = PLAINS;
            } else if (s.treesSparse || s.treesForest) {
                biome = TAIGA_SPARSE;
            } else {
                biome = TAIGA;
            }
        } else {
            // Lowland/midland
            if (s.hasSnow && s.treesNone) {
                biome = SNOWY_PLAINS;
            } else if (s.hasSnow) {
                biome = (s.treesSparse || s.treesForest) ? SNOWY_TAIGA_SPARSE : SNOWY_TAIGA;
            } else if (s.treesNone) {
                if (s.warm || s.hot) biome = DESERT;
                else if (s.barren && !s.lowland && (s.cold || s.cool || s.temperate)) biome = GROVE;
                else if (s.treeMoisture < 0.35f || s.precip < 350f) biome = GROVE;
                else biome = PLAINS;
            } else if (s.treesSparse || s.treesForest) {
                if (s.hot) biome = JUNGLE;
                else if (s.warm && s.treesSparse && !s.slopeMedium) biome = SAVANNA;
                else if (s.warm && s.treesForest) biome = FOREST_SPARSE;
                else if (s.temperate) biome = FOREST_SPARSE;
                else biome = TAIGA_SPARSE;
            } else if (s.treesDense) {
                if (s.hot) biome = JUNGLE;
                else if (s.warm && s.lowland) biome = SWAMP;
                else if (s.cool || s.cold) biome = TAIGA;
                else biome = FOREST;
            } else {
                if (s.hot || (s.warm && s.temp >= 18f && s.tStd < 5f)) biome = JUNGLE;
                else if (s.lowland) biome = SWAMP;
                else if (s.cool || s.cold) biome = TAIGA;
                else biome = FOREST;
            }
        }

        // Bare slope override for lowland/non-mountain cliffs
        if (s.slopeBare && !s.isOcean && !s.mountains) {
            biome = s.hasSnow ? FROZEN_PEAKS : STONY_PEAKS;
        }

        return biome;
    }

    private static float[] computeSlopeRatio(float[] elevPadded, int H, int W, float pixelSizeM) {
        // Sobel kernels / 8 applied to (H+2, W+2) padded array → (H, W) output
        float[] slope = new float[H * W];
        int PW = W + 2;
        float[] sx = {-1,0,1, -2,0,2, -1,0,1};
        float[] sy = {-1,-2,-1, 0,0,0, 1,2,1};
        for (int r = 0; r < H; r++) {
            for (int c = 0; c < W; c++) {
                float dx = 0, dy = 0;
                for (int kr = 0; kr < 3; kr++)
                    for (int kc = 0; kc < 3; kc++) {
                        float v = elevPadded[(r + kr) * PW + (c + kc)];
                        dx += v * sx[kr * 3 + kc];
                        dy += v * sy[kr * 3 + kc];
                    }
                dx /= 8f; dy /= 8f;
                slope[r * W + c] = (float) Math.sqrt(dx * dx + dy * dy) / pixelSizeM;
            }
        }
        return slope;
    }
}
