package com.github.xandergos.terraindiffusionmc.pipeline;

public final class TerrainSample {
    public int worldX, worldZ;

    public float elev;

    public float altM;

    public float slope;

    public float temp;

    public float tStd;

    public float precip;

    public float pCV;

    public float aridity;

    public float treeMoisture;

    public float growingSeason;

    public float effTreeMoisture;

    public float bareThreshold;

    public boolean treesNone, treesSparse, treesForest, treesDense, treesRainforest;

    public boolean barren;
    public boolean tooArid, tooCold;

    public boolean slopeMedium, slopeBare;
    public boolean hasSnow;

    public boolean isOcean;
    /** Null for callers without a padded terrain sample. */
    Boolean coast;

    // Use the same pre-carving sea-level test as BiomeClassifier. The Sobel
    // halo includes adjacent tiles, so tile edges need no special case.
    static boolean touchesOcean(float[] padded, int width, int row, int col) {
        int stride = width + 2;
        int center = (row + 1) * stride + col + 1;
        for (int dy = -1; dy <= 1; dy++) {
            int i = center + dy * stride;
            if (padded[i-1] < 0 || padded[i+1] < 0 || (dy != 0 && padded[i] < 0)) return true;
        }
        return false;
    }

    public boolean mountains;

    public boolean lowland;

    public boolean frozen, cold, cool, temperate, warm, hot;
}
