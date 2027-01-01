package com.github.xandergos.terraindiffusionmc;

import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.registries.RegisterEvent;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.fml.ModList;
import com.github.xandergos.terraindiffusionmc.catalog.minecraft.BiomeCatalogRuntime;
import com.github.xandergos.terraindiffusionmc.debug.BiomeDebugCommand;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSource;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(TerrainDiffusionMc.FML_MOD_ID)
public class TerrainDiffusionMc {
    public static final String MOD_ID = "terrain-diffusion-mc";
    public static final String FML_MOD_ID = "terra_diffusion_compat";
    private static final Logger LOG = LoggerFactory.getLogger(TerrainDiffusionMc.class);

    public TerrainDiffusionMc(IEventBus modEventBus) {
        LOG.info("Initializing terrain-diffusion-mc for NeoForge");
        modEventBus.addListener(this::onRegister);
        TerrainDiffusionLifecycle.bootstrap(FMLPaths.CONFIGDIR.get(), FMLPaths.GAMEDIR.get());

        NeoForge.EVENT_BUS.addListener(this::onServerStarting);
        NeoForge.EVENT_BUS.addListener(this::onServerAboutToStart);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, this::onGenericLevelLoad);
        NeoForge.EVENT_BUS.addListener(this::onLevelLoad);
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onAddReloadListeners);
        NeoForge.EVENT_BUS.addListener(this::onServerStopped);
        NeoForge.EVENT_BUS.addListener(this::onTagsUpdated);
    }

    private void onRegister(RegisterEvent event) {
        event.register(Registries.BIOME_SOURCE, helper ->
                TerrainDiffusionLifecycle.registerBiomeSourceCodecs(helper::register));
        event.register(Registries.DENSITY_FUNCTION_TYPE, helper ->
                TerrainDiffusionLifecycle.registerDensityFunctionCodecs(helper::register));
        event.register(Registries.FEATURE, helper ->
                TerrainDiffusionLifecycle.registerFeatures(helper::register));
    }

    private void onServerStarting(ServerStartingEvent event) {
        TerrainDiffusionLifecycle.onServerStarting();
    }

    private void onServerAboutToStart(ServerAboutToStartEvent event) {
        TerrainDiffusionLifecycle.onServerAboutToStart();
    }

    private static boolean genericTdWorld(ServerLevel world) {
        return world.getChunkSource().getGenerator().getBiomeSource()
            instanceof TerrainDiffusionBiomeSource source && source.selectionPolicy().generic();
    }

    private void onGenericLevelLoad(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel world && genericTdWorld(world)) {
            // Provider consumers can query biomes during NORMAL level-load events.
            // Bind this direct generic owner before those queries can create tiles.
            initializeWorld(world);
        }
    }

    private void onLevelLoad(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel world && !genericTdWorld(world)) {
            // Preserve the accepted ordering for legacy and non-TD worlds.
            initializeWorld(world);
        }
    }

    private static void initializeWorld(ServerLevel world) {
            // The registry-owned source exposes legacy unless this world's
            // successfully published datapack metadata explicitly opts in.
            TerrainDiffusionLifecycle.onWorldLoad(world,BiomeCatalogRuntime.classificationSource(world.registryAccess()),
                (source,seed,scale) -> BiomeCatalogRuntime.bindWorld(world.registryAccess(),source,seed,scale));
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        BiomeDebugCommand.register(event.getDispatcher());
        TerrainDiffusionLifecycle.registerCommands(event.getDispatcher());
    }

    private void onAddReloadListeners(AddReloadListenerEvent event) {
        event.addListener(BiomeCatalogRuntime.listener(event.getRegistryAccess(), ModList.get().getMods().stream()
            .map(info -> info.getModId()).collect(Collectors.toSet())));
    }

    private void onServerStopped(ServerStoppedEvent event) {
        // Chunk promotion can still query the owning biome source while saves drain.
        // Keep its classifier bound until NeoForge has finished closing the levels.
        try {
            TerrainDiffusionLifecycle.onServerStopping();
        } finally {
            BiomeCatalogRuntime.release(event.getServer().registryAccess());
        }
    }

    private void onTagsUpdated(TagsUpdatedEvent event) {
        if (event.getUpdateCause() == TagsUpdatedEvent.UpdateCause.SERVER_DATA_LOAD)
            BiomeCatalogRuntime.activate(event.getRegistryAccess());
    }
}
