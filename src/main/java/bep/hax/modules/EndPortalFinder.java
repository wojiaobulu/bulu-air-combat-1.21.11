package bep.hax.modules;

import bep.hax.Bep;
import bep.hax.util.MapUtil;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.ChunkDataEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.meteorclient.utils.world.Dimension;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.EndGatewayBlockEntity;
import net.minecraft.block.entity.EndPortalBlockEntity;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class EndPortalFinder extends Module {
    private final SettingGroup sgTargets = settings.createGroup("Targets");
    private final SettingGroup sgRender = settings.createGroup("Render");
    private final SettingGroup sgNotify = settings.createGroup("Notifications");

    // --- Targets ---
    private final Setting<Boolean> detectEndPortal = sgTargets.add(new BoolSetting.Builder()
        .name("detect-end-portal")
        .description("Detect active End Portal blocks.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectEndFrame = sgTargets.add(new BoolSetting.Builder()
        .name("detect-end-frame")
        .description("Detect End Portal Frame blocks (even unlit strongholds/bases).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectEndGateway = sgTargets.add(new BoolSetting.Builder()
        .name("detect-end-gateway")
        .description("Detect End Gateway portals in the End.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectNetherPortal = sgTargets.add(new BoolSetting.Builder()
        .name("detect-nether-portal")
        .description("Also detect wild Nether Portals to locate player bases.")
        .defaultValue(false)
        .build()
    );

    // --- Render ---
    private final Setting<Boolean> renderBox = sgRender.add(new BoolSetting.Builder()
        .name("portal-box")
        .description("Renders a sleek wireframe outline around the portal (no bulky filled box).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> skyBeam = sgRender.add(new BoolSetting.Builder()
        .name("sky-beam")
        .description("Renders a slim vertical colored guide line from each portal up to the sky (no white box).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> tracers = sgRender.add(new BoolSetting.Builder()
        .name("portal-tracers")
        .description("Draws 3D tracer lines from your crosshair to discovered portals.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Keybind> toggleTracersKey = sgRender.add(new KeybindSetting.Builder()
        .name("toggle-tracers-key")
        .description("Press this key in-game to manually toggle portal tracer lines on/off.")
        .defaultValue(Keybind.none())
        .build()
    );

    private final Setting<Keybind> clearPortalsKey = sgRender.add(new KeybindSetting.Builder()
        .name("clear-portals-key")
        .description("Press this key in-game to clear all currently displayed portal lines and beams.")
        .defaultValue(Keybind.none())
        .build()
    );

    private final Setting<Double> tracerMaxDistance = sgRender.add(new DoubleSetting.Builder()
        .name("tracer-max-distance")
        .description("Hide tracer lines when you move farther than this distance (blocks) from a portal.")
        .defaultValue(128.0)
        .range(16.0, 1024.0)
        .sliderRange(16.0, 512.0)
        .visible(tracers::get)
        .build()
    );

    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode")
        .description("How portal highlight outlines are rendered (Lines recommended to avoid filled boxes).")
        .defaultValue(ShapeMode.Lines)
        .visible(renderBox::get)
        .build()
    );

    private final Setting<Double> maxRenderDistance = sgRender.add(new DoubleSetting.Builder()
        .name("portal-render-distance")
        .description("Hide portal boxes and sky beams when you move farther than this distance (blocks).")
        .defaultValue(256.0)
        .range(32.0, 2048.0)
        .sliderRange(32.0, 1024.0)
        .build()
    );

    private final Setting<SettingColor> endPortalColor = sgRender.add(new ColorSetting.Builder()
        .name("end-portal-color")
        .description("Highlight & beam color for End Portals and End Portal Frames.")
        .defaultValue(new SettingColor(0, 255, 195, 220))
        .build()
    );

    private final Setting<SettingColor> endGatewayColor = sgRender.add(new ColorSetting.Builder()
        .name("end-gateway-color")
        .description("Highlight & beam color for End Gateways.")
        .defaultValue(new SettingColor(220, 70, 255, 220))
        .build()
    );

    private final Setting<SettingColor> netherPortalColor = sgRender.add(new ColorSetting.Builder()
        .name("nether-portal-color")
        .description("Highlight & beam color for wild Nether Portals.")
        .defaultValue(new SettingColor(165, 85, 255, 210))
        .visible(detectNetherPortal::get)
        .build()
    );

    // --- Notifications ---
    private final Setting<Boolean> chatAlert = sgNotify.add(new BoolSetting.Builder()
        .name("portal-chat-alert")
        .description("Print coordinates in chat when a new portal is discovered.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> soundAlert = sgNotify.add(new BoolSetting.Builder()
        .name("portal-sound-alert")
        .description("Play a notification sound when a new portal is discovered.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> xaeroWaypoint = sgNotify.add(new BoolSetting.Builder()
        .name("portal-xaero-waypoint")
        .description("Automatically add a Xaero waypoint for each discovered portal.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> tempWaypoints = sgNotify.add(new BoolSetting.Builder()
        .name("portal-temp-waypoints")
        .description("Make added Xaero waypoints temporary.")
        .defaultValue(false)
        .visible(xaeroWaypoint::get)
        .build()
    );

    private enum PortalKind {
        END_PORTAL("末地传送门", "EP", MapUtil.WpColor.Aqua),
        END_FRAME("末地门框架", "EF", MapUtil.WpColor.Green),
        END_GATEWAY("末地折跃门", "EG", MapUtil.WpColor.Purple),
        NETHER_PORTAL("野生下界门", "NP", MapUtil.WpColor.Dark_Purple);

        final String label;
        final String initials;
        final MapUtil.WpColor wpColor;

        PortalKind(String label, String initials, MapUtil.WpColor wpColor) {
            this.label = label;
            this.initials = initials;
            this.wpColor = wpColor;
        }
    }

    private static class PortalCluster {
        PortalKind kind;
        int minX, minY, minZ;
        int maxX, maxY, maxZ;
        int count;

        PortalCluster(PortalKind kind, BlockPos pos) {
            this.kind = kind;
            this.minX = this.maxX = pos.getX();
            this.minY = this.maxY = pos.getY();
            this.minZ = this.maxZ = pos.getZ();
            this.count = 1;
        }

        boolean isNear(BlockPos pos) {
            return pos.getX() >= minX - 6 && pos.getX() <= maxX + 6
                && pos.getY() >= minY - 6 && pos.getY() <= maxY + 6
                && pos.getZ() >= minZ - 6 && pos.getZ() <= maxZ + 6;
        }

        void expand(BlockPos pos, PortalKind newKind) {
            if (pos.getX() < minX) minX = pos.getX();
            if (pos.getY() < minY) minY = pos.getY();
            if (pos.getZ() < minZ) minZ = pos.getZ();
            if (pos.getX() > maxX) maxX = pos.getX();
            if (pos.getY() > maxY) maxY = pos.getY();
            if (pos.getZ() > maxZ) maxZ = pos.getZ();
            count++;
            // Upgrade END_FRAME cluster to END_PORTAL if lit portal blocks are present
            if (this.kind == PortalKind.END_FRAME && newKind == PortalKind.END_PORTAL) {
                this.kind = PortalKind.END_PORTAL;
            }
        }

        BlockPos centerPos() {
            return new BlockPos((minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2);
        }

        Vec3d centerVec() {
            return new Vec3d((minX + maxX + 1.0) / 2.0, (minY + maxY + 1.0) / 2.0, (minZ + maxZ + 1.0) / 2.0);
        }

        Box box() {
            return new Box(minX, minY, minZ, maxX + 1.0, maxY + 1.0, maxZ + 1.0);
        }
    }

    private final List<PortalCluster> portals = new CopyOnWriteArrayList<>();
    private Dimension lastDimension = null;
    private boolean toggleTracersPressed = false;
    private boolean clearPortalsPressed = false;

    public EndPortalFinder() {
        super(Bep.STASH, "end-portal-finder", "Finds wild End Portals, End Portal Frames, and End Gateways with sky beams and tracers.");
    }

    @Override
    public void onActivate() {
        portals.clear();
        if (mc.world == null || mc.player == null) return;
        lastDimension = PlayerUtils.getDimension();
        scanAllLoadedChunks();
    }

    @Override
    public void onDeactivate() {
        portals.clear();
        lastDimension = null;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.world == null || mc.player == null) return;

        // Manual hotkey to toggle tracer lines on/off
        if (toggleTracersKey.get().isPressed() && mc.currentScreen == null) {
            if (!toggleTracersPressed) {
                toggleTracersPressed = true;
                boolean next = !tracers.get();
                tracers.set(next);
                info(next ? "传送门追踪线：已开启" : "传送门追踪线：已关闭");
            }
        } else {
            toggleTracersPressed = false;
        }

        // Manual hotkey to clear current portal markers
        if (clearPortalsKey.get().isPressed() && mc.currentScreen == null) {
            if (!clearPortalsPressed) {
                clearPortalsPressed = true;
                int cleared = portals.size();
                portals.clear();
                info("已清除当前屏幕上的 " + cleared + " 个传送门标记");
            }
        } else {
            clearPortalsPressed = false;
        }

        Dimension currentDim = PlayerUtils.getDimension();
        if (lastDimension != null && currentDim != lastDimension) {
            portals.clear();
            lastDimension = currentDim;
            scanAllLoadedChunks();
        }
    }

    @EventHandler
    private void onChunkData(ChunkDataEvent event) {
        if (mc.world == null || mc.player == null) return;
        scanChunk(event.chunk());
    }

    private void scanAllLoadedChunks() {
        if (mc.world == null || mc.player == null) return;
        int viewDist = mc.options.getViewDistance().getValue();
        ChunkPos playerChunk = mc.player.getChunkPos();
        for (int dx = -viewDist; dx <= viewDist; dx++) {
            for (int dz = -viewDist; dz <= viewDist; dz++) {
                WorldChunk chunk = mc.world.getChunkManager().getWorldChunk(playerChunk.x + dx, playerChunk.z + dz);
                if (chunk != null) {
                    scanChunk(chunk);
                }
            }
        }
    }

    private void scanChunk(WorldChunk chunk) {
        if (chunk == null) return;

        // 1. Fast BlockEntity check for End Portal & End Gateway
        if (detectEndPortal.get() || detectEndGateway.get()) {
            for (BlockEntity be : chunk.getBlockEntities().values()) {
                if (detectEndPortal.get() && be instanceof EndPortalBlockEntity) {
                    recordPortalBlock(be.getPos(), PortalKind.END_PORTAL);
                } else if (detectEndGateway.get() && be instanceof EndGatewayBlockEntity) {
                    recordPortalBlock(be.getPos(), PortalKind.END_GATEWAY);
                }
            }
        }

        // 2. Section-palette fast scan for End Portal Frames & optional Nether Portals
        boolean wantFrame = detectEndFrame.get();
        boolean wantNether = detectNetherPortal.get();
        if (!wantFrame && !wantNether) return;

        ChunkSection[] sections = chunk.getSectionArray();
        int bottomSectionCoord = chunk.getBottomSectionCoord();
        int chunkStartX = chunk.getPos().getStartX();
        int chunkStartZ = chunk.getPos().getStartZ();

        for (int sIdx = 0; sIdx < sections.length; sIdx++) {
            ChunkSection section = sections[sIdx];
            if (section == null || section.isEmpty()) continue;

            boolean hasMatch = section.hasAny(state -> {
                Block b = state.getBlock();
                return (wantFrame && b == Blocks.END_PORTAL_FRAME)
                    || (wantNether && b == Blocks.NETHER_PORTAL);
            });
            if (!hasMatch) continue;

            int baseY = (bottomSectionCoord + sIdx) << 4;
            for (int x = 0; x < 16; x++) {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        BlockState state = section.getBlockState(x, y, z);
                        Block b = state.getBlock();
                        if (wantFrame && b == Blocks.END_PORTAL_FRAME) {
                            recordPortalBlock(new BlockPos(chunkStartX + x, baseY + y, chunkStartZ + z), PortalKind.END_FRAME);
                        } else if (wantNether && b == Blocks.NETHER_PORTAL) {
                            recordPortalBlock(new BlockPos(chunkStartX + x, baseY + y, chunkStartZ + z), PortalKind.NETHER_PORTAL);
                        }
                    }
                }
            }
        }
    }

    private void recordPortalBlock(BlockPos pos, PortalKind kind) {
        for (PortalCluster cluster : portals) {
            boolean compatible = cluster.kind == kind
                || (cluster.kind == PortalKind.END_PORTAL && kind == PortalKind.END_FRAME)
                || (cluster.kind == PortalKind.END_FRAME && kind == PortalKind.END_PORTAL);
            if (compatible && cluster.isNear(pos)) {
                cluster.expand(pos, kind);
                return;
            }
        }

        PortalCluster added = new PortalCluster(kind, pos);
        portals.add(added);

        if (mc.player != null) {
            int dist = (int) Math.round(Math.hypot(pos.getX() - mc.player.getX(), pos.getZ() - mc.player.getZ()));
            if (chatAlert.get()) {
                info("发现 [" + kind.label + "] 坐标: " + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + " (距离 " + dist + " 格)");
            }
            if (soundAlert.get()) {
                mc.player.playSound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.15f);
            }
        }
        if (xaeroWaypoint.get()) {
            MapUtil.addWaypoint(pos, kind.label, kind.initials, MapUtil.Purpose.Normal, kind.wpColor, tempWaypoints.get());
        }
    }

    private SettingColor colorFor(PortalKind kind) {
        return switch (kind) {
            case END_PORTAL, END_FRAME -> endPortalColor.get();
            case END_GATEWAY -> endGatewayColor.get();
            case NETHER_PORTAL -> netherPortalColor.get();
        };
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.player == null || portals.isEmpty()) return;

        long now = System.currentTimeMillis();
        double pulse = 0.5 + 0.5 * Math.sin(now / 220.0);
        double maxDistSq = maxRenderDistance.get() * maxRenderDistance.get();
        double tracerMaxDistSq = tracerMaxDistance.get() * tracerMaxDistance.get();

        for (PortalCluster cluster : portals) {
            Vec3d center = cluster.centerVec();
            double dx = center.x - mc.player.getX();
            double dz = center.z - mc.player.getZ();
            double distSq = dx * dx + dz * dz;
            if (distSq > maxDistSq) continue;

            SettingColor base = colorFor(cluster.kind);

            // 1. Sleek colored wireframe outline around the portal (no bulky white filled box)
            if (renderBox.get()) {
                Box b = cluster.box();
                Color boxSide = new Color(base.r, base.g, base.b, Math.round((16 + 10 * pulse)));
                Color boxLine = new Color(base.r, base.g, base.b, Math.min(255, base.a));
                event.renderer.box(b, boxSide, boxLine, shapeMode.get(), 0);
            }

            // 2. Slim pure-color vertical guide beam (single crisp line, no bulky box)
            if (skyBeam.get()) {
                double beamBottom = cluster.minY;
                double beamTop = Math.max(320.0, cluster.maxY + 120.0);
                Color beamCol = new Color(base.r, base.g, base.b, Math.min(255, Math.round(160 + 80 * pulse)));
                event.renderer.line(center.x, beamBottom, center.z, center.x, beamTop, center.z, beamCol);
            }

            // 3. Crosshair 3D tracer line pointing straight to the portal (hidden beyond tracerMaxDistance)
            if (tracers.get() && distSq <= tracerMaxDistSq) {
                Color tracerCol = new Color(base.r, base.g, base.b, Math.min(255, Math.round(170 + 85 * pulse)));
                event.renderer.line(
                    RenderUtils.center.x, RenderUtils.center.y, RenderUtils.center.z,
                    center.x, center.y, center.z,
                    tracerCol
                );
            }
        }
    }
}
