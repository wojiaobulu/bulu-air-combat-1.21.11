package bep.hax.modules;

import bep.hax.Bep;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.ChunkDataEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.misc.input.Input;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.*;
import net.minecraft.block.entity.*;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.registry.Registries;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * bulu末地基地寻找优化 (bulu-end-base-hunter)
 * - 末地专属真基地扫描：彻底过滤末地原生块与末地城/末地船结构，实现 0 末地城误报
 * - 100% 实锤信号：放置的潜影盒、工作台/熔炉/漏斗/信标/红石、以及人工建筑块聚落
 * - 发现即响铃 + 屏幕顶部告警 + 3D 蓝金信标 + 自动写入 bulu-end-bases.txt + 可选自动刹车悬停
 * - 内置末地全自动螺旋拉网巡航飞行（联动无烟鞘翅，自动定高 128 防撞末地岛）
 */
public class EndBaseHunter extends Module {
    private final SettingGroup sgScan = settings.createGroup("末地真基地扫描");
    private final SettingGroup sgAlert = settings.createGroup("警报与刹车");
    private final SettingGroup sgSpiral = settings.createGroup("自动螺旋拉网");

    private final Setting<Boolean> endOnly = sgScan.add(new BoolSetting.Builder()
        .name("end-only")
        .description("仅在末地维度生效（强烈推荐，彻底零误报）。")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> minArtificialBlocks = sgScan.add(new IntSetting.Builder()
        .name("min-artificial-blocks")
        .description("单个区块内至少出现多少个非末地原生人工建筑方块才提示并刹车（默认 100，低于 100 不提示）。")
        .defaultValue(100)
        .range(10, 500)
        .sliderRange(20, 250)
        .build()
    );

    private final Setting<Integer> minFunctionalBlocks = sgScan.add(new IntSetting.Builder()
        .name("min-functional-blocks")
        .description("单个区块内至少出现多少个玩家功能方块（漏斗/熔炉/木桶/信标等）才提示（默认 8，过滤零星工作台/告示牌）。")
        .defaultValue(8)
        .range(1, 50)
        .sliderRange(2, 20)
        .build()
    );

    private final Setting<Integer> minShulkerBoxes = sgScan.add(new IntSetting.Builder()
        .name("min-shulker-boxes")
        .description("单个区块内至少出现多少个放置好的潜影盒才触发提示与刹车（默认 3 个，低于 3 个不提示）。")
        .defaultValue(3)
        .range(1, 30)
        .sliderRange(1, 15)
        .build()
    );

    private final Setting<Integer> minDistFromOrigin = sgScan.add(new IntSetting.Builder()
        .name("min-dist-from-0-0")
        .description("忽略距离末地主岛 (0,0) 该距离以内的区域，避免主岛黑曜石柱与玩家杂物干扰。")
        .defaultValue(1200)
        .range(0, 50000)
        .sliderRange(0, 10000)
        .build()
    );

    private final Setting<Boolean> alertSound = sgAlert.add(new BoolSetting.Builder()
        .name("alert-sound")
        .description("发现末地基地时播放高辨识度叮咚提示音。")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> autoBrakeOnFind = sgAlert.add(new BoolSetting.Builder()
        .name("auto-brake-on-find")
        .description("高速滑翔/自动搜图时发现真基地，立刻悬停刹车，防 55m/s 飞过头。")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> minBrakeArtificialBlocks = sgAlert.add(new IntSetting.Builder()
        .name("min-brake-artificial-blocks")
        .description("人工块数量低于该值（默认 100）时不自动刹车悬停，继续螺旋搜图（发现潜影盒仍会刹车）。")
        .defaultValue(100)
        .range(10, 500)
        .sliderRange(20, 250)
        .visible(autoBrakeOnFind::get)
        .build()
    );

    private final Setting<Boolean> logToFile = sgAlert.add(new BoolSetting.Builder()
        .name("log-to-file")
        .description("自动把发现的所有末地基地坐标与方块统计追加保存到游戏目录 bulu-end-bases.txt。")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> render3dBeacon = sgAlert.add(new BoolSetting.Builder()
        .name("render-3d-beacon")
        .description("在发现的末地基地位置渲染 3D 亮青/金色高亮方框与垂直信标线。")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> spiralAutoFly = sgSpiral.add(new BoolSetting.Builder()
        .name("spiral-auto-fly")
        .description("开启全自动方形螺旋拉网飞行（配合内置无烟鞘翅，发现基地自动悬停刹车）。")
        .defaultValue(true)
        .onChanged(this::onSpiralToggled)
        .build()
    );

    private final Setting<Boolean> fixedOriginZero = sgSpiral.add(new BoolSetting.Builder()
        .name("fixed-origin-0-0")
        .description("固定正方形原点永远为 X=0, Z=0，开启后自动从当前所在圈层继续向外扩圈搜图，无需每次重画正方形。")
        .defaultValue(true)
        .visible(spiralAutoFly::get)
        .build()
    );

    private final Setting<Boolean> autoOptimalSpacing = sgSpiral.add(new BoolSetting.Builder()
        .name("auto-optimal-spacing")
        .description("自动按 2b2t.xin 实测服务端下发半径（~5区块）计算无缝间距（144 格，防止 Bobby 远视距误判导致漏黑条）。")
        .defaultValue(true)
        .visible(spiralAutoFly::get)
        .build()
    );

    private final Setting<Integer> spiralLaneSpacing = sgSpiral.add(new IntSetting.Builder()
        .name("spiral-lane-spacing")
        .description("手动方形扩圈间距（格）。2b2t.xin 零漏黑条推荐 144 格（9 区块）。")
        .defaultValue(144)
        .range(64, 512)
        .sliderRange(96, 256)
        .visible(() -> spiralAutoFly.get() && !autoOptimalSpacing.get())
        .build()
    );

    private final Setting<Integer> spiralCruiseY = sgSpiral.add(new IntSetting.Builder()
        .name("spiral-cruise-y")
        .description("自动搜图保持的巡航高度 Y（推荐 128，高于所有末地岛与末地城顶）。")
        .defaultValue(128)
        .range(80, 240)
        .sliderRange(100, 180)
        .visible(spiralAutoFly::get)
        .build()
    );

    public static final class FoundBase {
        public final BlockPos pos;
        public final int shulkers;
        public final int functional;
        public final int artificial;
        public final long foundMs;
        public volatile boolean braked;

        public FoundBase(BlockPos pos, int shulkers, int functional, int artificial, long foundMs, boolean braked) {
            this.pos = pos;
            this.shulkers = shulkers;
            this.functional = functional;
            this.artificial = artificial;
            this.foundMs = foundMs;
            this.braked = braked;
        }
    }

    private final Set<Long> scannedChunks = ConcurrentHashMap.newKeySet();
    private final List<FoundBase> foundBases = Collections.synchronizedList(new ArrayList<>());
    private volatile FoundBase latestAlert = null;

    // Spiral flight state (Ring-based expanding squares around (0,0) or custom origin)
    private double spiralOriginX = 0.0;
    private double spiralOriginZ = 0.0;
    private int spiralRing = 1;      // Ring 1, 2, 3... half-width = spiralRing * laneSpacing
    private int spiralCorner = 0;    // 0:(+W,-W) -> 1:(+W,+W) -> 2:(-W,+W) -> 3:(-W,-W) -> next ring
    private int spiralEdgesDone = 0; // Completed edges in current ring (0..3); only expands ring after all 4 edges!
    private double spiralTargetX = 0.0;
    private double spiralTargetZ = 0.0;
    private boolean spiralInitialized = false;
    private boolean spiralPausedOnFind = false;
    private long lastBrakeMs = 0L;
    private long resumeGraceUntilMs = 0L;
    private boolean drivingForward = false;
    private boolean drivingHeight = false;
    private int heightDir = 0;
    private int sweepTicker = 0;

    // Natural End & End City block paths to ignore completely (ZERO End City false positives!)
    private static final Set<String> NATURAL_END_PATHS = Set.of(
        "air", "cave_air", "void_air",
        "end_stone", "chorus_plant", "chorus_flower",
        "obsidian", "bedrock", "end_portal", "end_portal_frame", "end_gateway",
        "purpur_block", "purpur_pillar", "purpur_stairs", "purpur_slab",
        "end_stone_bricks", "end_stone_brick_stairs", "end_stone_brick_slab", "end_stone_brick_wall",
        "end_rod", "magenta_stained_glass", "magenta_stained_glass_pane",
        "magenta_banner", "magenta_wall_banner",
        "dragon_head", "dragon_wall_head", "dragon_egg",
        "brewing_stand", "ender_chest", "chest", "ladder", "iron_bars", "fire", "torch"
    );

    public EndBaseHunter() {
        super(Bep.CATEGORY, "bulu-end-base-hunter",
            "bulu末地基地寻找优化：末地专属真基地扫描（0末地城误报）、潜影盒/人工块秒报、自动刹车悬停、存坐标日志与螺旋拉网扫图。");
    }

    @Override
    public void onActivate() {
        scannedChunks.clear();
        sweepTicker = 0;
        spiralPausedOnFind = false;
        resumeGraceUntilMs = System.currentTimeMillis() + 5000L; // 5s departure grace so we don't immediately re-brake on current base
        // Auto-enable spiralAutoFly if previous version had turned it off on auto-brake
        if (!spiralAutoFly.get()) {
            spiralAutoFly.set(true);
        }
        if (mc.player != null) {
            initSpiralFromPlayer();
        }
    }

    @Override
    public void onDeactivate() {
        releaseFlightKeys();
        spiralInitialized = false;
        spiralPausedOnFind = false;
    }

    private void onSpiralToggled(boolean enabled) {
        if (enabled && isActive() && mc.player != null) {
            spiralPausedOnFind = false;
            initSpiralFromPlayer();
        } else if (!enabled) {
            releaseFlightKeys();
            spiralInitialized = false;
            spiralPausedOnFind = false;
        }
    }

    /** Returns zero-gap lane spacing in blocks: uses server simulation distance capped to 5 chunks (144 blocks) so Bobby never inflates it! */
    private int getEffectiveLaneSpacing() {
        if (!autoOptimalSpacing.get() || mc.world == null) {
            return spiralLaneSpacing.get();
        }
        int realServerR = MathHelper.clamp(mc.world.getSimulationDistance(), 4, 5);
        return (2 * realServerR - 1) * 16; // R=5 -> 144 blocks (9 chunks), 100% zero black gaps on 2b2t.xin!
    }

    private void initSpiralFromPlayer() {
        if (mc.player == null) return;
        int effStep = getEffectiveLaneSpacing();
        double step = effStep;
        if (fixedOriginZero.get()) {
            spiralOriginX = 0.0;
            spiralOriginZ = 0.0;
            // Resume cleanly on the exact (0,0)-centered square ring matching player's current radius (never restarts at 0,0!)
            double px = mc.player.getX();
            double pz = mc.player.getZ();
            double curDist = Math.max(Math.abs(px), Math.abs(pz));
            double minRingDist = Math.max(step, minDistFromOrigin.get() + step);
            int targetRing = Math.max(1, (int) Math.round(Math.max(curDist, minRingDist) / step));

            // Always pick the clockwise-forward corner on the player's CURRENT edge (NEVER cuts diagonally across the square!)
            int targetCorner;
            if (Math.abs(px) >= Math.abs(pz)) {
                targetCorner = (px >= 0) ? 1 : 3; // East edge -> South (+W,+W); West edge -> North (-W,-W)
            } else {
                targetCorner = (pz >= 0) ? 2 : 0; // South edge -> West (-W,+W); North edge -> East (+W,-W)
            }

            spiralRing = targetRing;
            spiralCorner = targetCorner;
            spiralEdgesDone = 0;
            spiralInitialized = true;
            computeSpiralWaypoint();
            info(String.format(Locale.ROOT,
                "§b[bulu末地找基地] §a已锁定原点 (0,0) 正方形搜图 · 第 %d 圈 (半径 %.0f 格, 间距 %d 格, Y=%d)",
                spiralRing, spiralRing * step, effStep, spiralCruiseY.get()));
        } else {
            spiralOriginX = mc.player.getX();
            spiralOriginZ = mc.player.getZ();
            spiralRing = 1;
            spiralCorner = 0;
            spiralEdgesDone = 0;
            spiralInitialized = true;
            computeSpiralWaypoint();
            info("§b[bulu末地找基地] §a已从当前位置启动方形螺旋搜图 (最优间距 " + effStep + " 格, Y=" + spiralCruiseY.get() + ")");
        }
    }

    /** Computes the exact world (X, Z) of the current square-ring corner around (spiralOriginX, spiralOriginZ). */
    private void computeSpiralWaypoint() {
        double w = spiralRing * (double) getEffectiveLaneSpacing();
        switch (spiralCorner % 4) {
            case 0 -> { spiralTargetX = spiralOriginX + w; spiralTargetZ = spiralOriginZ - w; } // North-East (+W, -W)
            case 1 -> { spiralTargetX = spiralOriginX + w; spiralTargetZ = spiralOriginZ + w; } // South-East (+W, +W)
            case 2 -> { spiralTargetX = spiralOriginX - w; spiralTargetZ = spiralOriginZ + w; } // South-West (-W, +W)
            default -> { spiralTargetX = spiralOriginX - w; spiralTargetZ = spiralOriginZ - w; } // North-West (-W, -W)
        }
        if (fixedOriginZero.get()) {
            saveSpiralProgress(spiralRing, spiralCorner);
        }
    }

    private void advanceSpiralCorner() {
        spiralCorner = (spiralCorner + 1) % 4;
        spiralEdgesDone++;
        if (spiralEdgesDone >= 4) {
            spiralEdgesDone = 0;
            spiralRing++;
            int effStep = getEffectiveLaneSpacing();
            info(String.format(Locale.ROOT, "§b[bulu末地找基地] §e↗ 已完整扫完一整圈，自动外扩至第 %d 圈 (半径 %d 格, 间距 %d 格)",
                spiralRing, spiralRing * effStep, effStep));
        }
        computeSpiralWaypoint();
    }

    private void saveSpiralProgress(int ring, int corner) {
        try {
            File f = new File(mc.runDirectory, "bulu-end-spiral-progress.txt");
            try (PrintWriter pw = new PrintWriter(new FileWriter(f, false))) {
                pw.println(ring + "," + corner);
            }
        } catch (Exception ignored) {}
    }

    private int[] loadSpiralProgress() {
        try {
            File f = new File(mc.runDirectory, "bulu-end-spiral-progress.txt");
            if (!f.exists()) return null;
            String line = java.nio.file.Files.readString(f.toPath()).trim();
            String[] parts = line.split(",");
            if (parts.length == 2) {
                int r = Math.max(1, Integer.parseInt(parts[0].trim()));
                int c = MathHelper.clamp(Integer.parseInt(parts[1].trim()), 0, 3);
                return new int[] { r, c };
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void releaseFlightKeys() {
        if (mc.options == null) return;
        if (drivingForward) {
            mc.options.forwardKey.setPressed(Input.isPressed(mc.options.forwardKey));
            drivingForward = false;
        }
        if (drivingHeight) {
            mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
            mc.options.sneakKey.setPressed(Input.isPressed(mc.options.sneakKey));
            drivingHeight = false;
        }
        heightDir = 0;
    }

    @EventHandler
    private void onChunkData(ChunkDataEvent event) {
        if (mc.world == null || mc.player == null) return;
        if (endOnly.get() && mc.world.getRegistryKey() != World.END) return;
        WorldChunk chunk = event.chunk();
        if (chunk == null) return;
        scanChunk(chunk);
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) {
            releaseFlightKeys();
            return;
        }
        if (endOnly.get() && mc.world.getRegistryKey() != World.END) {
            releaseFlightKeys();
            return;
        }

        // Periodic nearby chunk scan for chunks that were already loaded before activating the module
        sweepTicker++;
        if (sweepTicker >= 20) {
            sweepTicker = 0;
            ChunkPos pcp = mc.player.getChunkPos();
            int rad = 6;
            for (int dx = -rad; dx <= rad; dx++) {
                for (int dz = -rad; dz <= rad; dz++) {
                    int cx = pcp.x + dx;
                    int cz = pcp.z + dz;
                    long key = ChunkPos.toLong(cx, cz);
                    if (scannedChunks.contains(key)) continue;
                    WorldChunk wc = mc.world.getChunkManager().getWorldChunk(cx, cz);
                    if (wc != null) scanChunk(wc);
                }
            }
            if (scannedChunks.size() > 6000) {
                scannedChunks.clear();
            }
        }

        // Spiral Auto-Search Flight
        if (spiralAutoFly.get() && mc.currentScreen == null && mc.player.isGliding()) {
            // If paused by Auto-Brake after finding a base, tapping W (after 0.8s grace) immediately resumes spiral search!
            if (spiralPausedOnFind) {
                releaseFlightKeys();
                if (System.currentTimeMillis() - lastBrakeMs > 800L && Input.isPressed(mc.options.forwardKey)) {
                    spiralPausedOnFind = false;
                    resumeGraceUntilMs = System.currentTimeMillis() + 6000L; // 6s departure grace to leave current base cleanly!
                    info("§b[bulu末地找基地] §a▶ 已恢复自动螺旋拉网搜图！");
                }
                return;
            }
            // Yield altitude/steering if near the End Void so Void Pull-Up protection can safely save the player!
            if (mc.player.getY() < 26.0) {
                releaseFlightKeys();
                return;
            }
            if (!spiralInitialized) initSpiralFromPlayer();
            // Axis-aligned square-edge track steering (razor-straight horizontal/vertical lines, ZERO diagonal drift!)
            double px = mc.player.getX();
            double pz = mc.player.getZ();
            double dx = spiralTargetX - px;
            double dz = spiralTargetZ - pz;
            double distSq = dx * dx + dz * dz;
            if (distSq < 26.0 * 26.0) {
                advanceSpiralCorner();
                dx = spiralTargetX - px;
                dz = spiralTargetZ - pz;
            }
            // Compute a look-ahead point 90 blocks forward ON the exact square edge so any offset snaps back cleanly to 90° grid!
            double aimX = spiralTargetX;
            double aimZ = spiralTargetZ;
            int edge = spiralCorner % 4;
            if (edge == 0) { // North edge heading East (+X) along Z = spiralTargetZ
                aimX = Math.min(spiralTargetX, px + 90.0);
                aimZ = spiralTargetZ;
            } else if (edge == 1) { // East edge heading South (+Z) along X = spiralTargetX
                aimX = spiralTargetX;
                aimZ = Math.min(spiralTargetZ, pz + 90.0);
            } else if (edge == 2) { // South edge heading West (-X) along Z = spiralTargetZ
                aimX = Math.max(spiralTargetX, px - 90.0);
                aimZ = spiralTargetZ;
            } else { // West edge heading North (-Z) along X = spiralTargetX
                aimX = spiralTargetX;
                aimZ = Math.max(spiralTargetZ, pz - 90.0);
            }
            double adx = aimX - px;
            double adz = aimZ - pz;
            // Steer smoothly unless player manually holds A/D
            boolean manualLat = Input.isPressed(mc.options.leftKey) || Input.isPressed(mc.options.rightKey);
            if (!manualLat && (adx * adx + adz * adz) > 4.0) {
                float targetYaw = (float) (Math.toDegrees(Math.atan2(adz, adx)) - 90.0);
                float err = MathHelper.wrapDegrees(targetYaw - mc.player.getYaw());
                mc.player.setYaw(mc.player.getYaw() + MathHelper.clamp(err, -12.0f, 12.0f));
            }
            mc.options.forwardKey.setPressed(true);
            drivingForward = true;

            // Hold safe cruise altitude above End Islands & End Cities
            boolean physJump = Input.isPressed(mc.options.jumpKey);
            boolean physSneak = Input.isPressed(mc.options.sneakKey);
            if (physJump || physSneak) {
                heightDir = 0;
                if (drivingHeight) {
                    mc.options.jumpKey.setPressed(physJump);
                    mc.options.sneakKey.setPressed(physSneak);
                    drivingHeight = false;
                }
            } else {
                double dy = spiralCruiseY.get() - mc.player.getY();
                if (heightDir == 1 && dy < 0.5) heightDir = 0;
                else if (heightDir == -1 && dy > -0.5) heightDir = 0;
                else if (heightDir == 0) {
                    if (dy > 1.8) heightDir = 1;
                    else if (dy < -1.8) heightDir = -1;
                }
                if (heightDir == 1) {
                    mc.options.jumpKey.setPressed(true);
                    mc.options.sneakKey.setPressed(false);
                    drivingHeight = true;
                } else if (heightDir == -1) {
                    mc.options.sneakKey.setPressed(true);
                    mc.options.jumpKey.setPressed(false);
                    drivingHeight = true;
                } else if (drivingHeight) {
                    mc.options.jumpKey.setPressed(false);
                    mc.options.sneakKey.setPressed(false);
                    drivingHeight = false;
                }
            }
        } else {
            releaseFlightKeys();
        }
    }

    private void scanChunk(WorldChunk chunk) {
        ChunkPos cp = chunk.getPos();
        long key = cp.toLong();
        if (!scannedChunks.add(key)) return;

        int centerX = cp.getStartX() + 8;
        int centerZ = cp.getStartZ() + 8;
        double distOrigin = Math.hypot(centerX, centerZ);
        if (distOrigin < minDistFromOrigin.get()) return;

        int beShulkers = 0;
        int secShulkers = 0;
        int functional = 0;
        int artificial = 0;
        BlockPos anchorPos = null;

        // 1) Fast BlockEntity pass: placed Shulker Boxes & player-only functional block entities
        for (BlockEntity be : chunk.getBlockEntities().values()) {
            BlockPos bp = be.getPos();
            if (be instanceof ShulkerBoxBlockEntity) {
                beShulkers++;
                if (anchorPos == null) anchorPos = bp.toImmutable();
            } else if (be instanceof HopperBlockEntity || be instanceof AbstractFurnaceBlockEntity
                || be instanceof BeaconBlockEntity || be instanceof BarrelBlockEntity
                || be instanceof EnchantingTableBlockEntity || be instanceof CrafterBlockEntity
                || be instanceof DropperBlockEntity || be instanceof DispenserBlockEntity
                || be instanceof SignBlockEntity || be instanceof HangingSignBlockEntity
                || be instanceof BedBlockEntity) {
                functional++;
                if (anchorPos == null) anchorPos = bp.toImmutable();
            }
        }

        // 2) Fast ChunkSection pass (skips empty air sections in O(1), and never double-counts BlockEntity blocks!)
        ChunkSection[] sections = chunk.getSectionArray();
        int bottomY = chunk.getBottomY();
        for (int s = 0; s < sections.length; s++) {
            ChunkSection sec = sections[s];
            if (sec == null || sec.isEmpty()) continue;
            int baseY = bottomY + (s << 4);
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        BlockState state = sec.getBlockState(x, y, z);
                        if (state.isAir()) continue;
                        Block blk = state.getBlock();
                        if (blk == Blocks.END_STONE || blk == Blocks.CHORUS_PLANT || blk == Blocks.CHORUS_FLOWER
                            || blk == Blocks.OBSIDIAN || blk == Blocks.PURPUR_BLOCK || blk == Blocks.PURPUR_PILLAR
                            || blk == Blocks.PURPUR_STAIRS || blk == Blocks.PURPUR_SLAB
                            || blk == Blocks.END_STONE_BRICKS || blk == Blocks.END_ROD) {
                            continue;
                        }
                        String path = Registries.BLOCK.getId(blk).getPath();
                        if (NATURAL_END_PATHS.contains(path)) continue;

                        if (blk instanceof ShulkerBoxBlock) {
                            secShulkers++;
                            if (anchorPos == null) anchorPos = new BlockPos(cp.getStartX() + x, baseY + y, cp.getStartZ() + z);
                        } else if (blk instanceof HopperBlock || blk instanceof AbstractFurnaceBlock
                            || blk instanceof BeaconBlock || blk instanceof BarrelBlock
                            || blk instanceof EnchantingTableBlock || blk instanceof CrafterBlock
                            || blk instanceof DropperBlock || blk instanceof DispenserBlock
                            || blk instanceof AbstractSignBlock || blk instanceof BedBlock) {
                            // Already counted in BlockEntity pass — never double-count into artificial!
                            if (anchorPos == null) anchorPos = new BlockPos(cp.getStartX() + x, baseY + y, cp.getStartZ() + z);
                        } else if (blk == Blocks.CRAFTING_TABLE || blk == Blocks.ANVIL || blk == Blocks.CHIPPED_ANVIL
                            || blk == Blocks.DAMAGED_ANVIL || blk == Blocks.GRINDSTONE || blk == Blocks.SMITHING_TABLE
                            || blk == Blocks.STONECUTTER || blk == Blocks.LOOM || blk == Blocks.CARTOGRAPHY_TABLE
                            || blk == Blocks.RESPAWN_ANCHOR || blk == Blocks.PISTON || blk == Blocks.STICKY_PISTON
                            || blk == Blocks.OBSERVER || blk == Blocks.REDSTONE_BLOCK || blk == Blocks.REDSTONE_WIRE
                            || blk == Blocks.REPEATER || blk == Blocks.COMPARATOR || blk == Blocks.NETHER_PORTAL) {
                            functional++;
                            if (anchorPos == null) anchorPos = new BlockPos(cp.getStartX() + x, baseY + y, cp.getStartZ() + z);
                        } else {
                            artificial++;
                            if (anchorPos == null) anchorPos = new BlockPos(cp.getStartX() + x, baseY + y, cp.getStartZ() + z);
                        }
                    }
                }
            }
        }

        int shulkers = Math.max(beShulkers, secShulkers);
        boolean hit = (shulkers >= minShulkerBoxes.get())
            || functional >= minFunctionalBlocks.get()
            || artificial >= minArtificialBlocks.get();
        if (!hit || anchorPos == null) return;

        boolean shouldBrake = (artificial >= minBrakeArtificialBlocks.get()) || (shulkers >= minShulkerBoxes.get());

        // Deduplicate within 160 blocks — BUT if a previously seen small edge chunk didn't brake and this core chunk DOES qualify to brake, UPGRADE & BRAKE!
        synchronized (foundBases) {
            for (FoundBase fb : foundBases) {
                if (fb.pos.isWithinDistance(anchorPos, 160.0)) {
                    if (shouldBrake && !fb.braked) {
                        fb.braked = true;
                        latestAlert = new FoundBase(anchorPos, shulkers, functional, artificial, System.currentTimeMillis(), true);
                        triggerBaseAlertAndBrake(latestAlert, true);
                    }
                    return;
                }
            }
        }

        FoundBase fb = new FoundBase(anchorPos, shulkers, functional, artificial, System.currentTimeMillis(), shouldBrake);
        foundBases.add(fb);
        latestAlert = fb;
        triggerBaseAlertAndBrake(fb, shouldBrake);
    }

    private void triggerBaseAlertAndBrake(FoundBase fb, boolean shouldBrake) {
        String msg = String.format(Locale.ROOT,
            "§b§l[bulu末地找基地] §e★ 发现玩家基地! §fX=%d Y=%d Z=%d §7(潜影盒:%d | 功能块:%d | 人工块:%d)",
            fb.pos.getX(), fb.pos.getY(), fb.pos.getZ(), fb.shulkers, fb.functional, fb.artificial);
        info(msg);

        if (logToFile.get()) {
            appendBaseLog(fb);
        }

        if (alertSound.get() && mc.getSoundManager() != null) {
            mc.execute(() -> {
                if (mc.getSoundManager() != null) {
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.25f, 0.95f));
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), 1.80f, 1.0f));
                }
            });
        }

        if (autoBrakeOnFind.get() && shouldBrake && System.currentTimeMillis() >= resumeGraceUntilMs) {
            mc.execute(() -> {
                if (spiralAutoFly.get()) {
                    // Pause spiral flight WITHOUT turning off spiralAutoFly setting! Tap W or re-toggle module to resume.
                    spiralPausedOnFind = true;
                    lastBrakeMs = System.currentTimeMillis();
                }
                releaseFlightKeys();
                if (mc.player != null && mc.player.isGliding()) {
                    mc.player.setVelocity(Vec3d.ZERO);
                }
            });
        }
    }

    private void appendBaseLog(FoundBase fb) {
        try {
            File logFile = new File(mc.runDirectory, "bulu-end-bases.txt");
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(fb.foundMs));
            try (PrintWriter pw = new PrintWriter(new FileWriter(logFile, true))) {
                pw.printf(Locale.ROOT, "[%s] END_BASE X=%d Y=%d Z=%d | shulkers=%d functional=%d artificial=%d%n",
                    ts, fb.pos.getX(), fb.pos.getY(), fb.pos.getZ(), fb.shulkers, fb.functional, fb.artificial);
            }
        } catch (Exception ignored) {
        }
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (!render3dBeacon.get() || mc.player == null || mc.world == null) return;
        if (endOnly.get() && mc.world.getRegistryKey() != World.END) return;

        Color boxLine = new Color(45, 245, 255, 245);
        Color boxFill = new Color(45, 245, 255, 45);
        Color beamCol = new Color(255, 215, 55, 220);

        synchronized (foundBases) {
            for (FoundBase fb : foundBases) {
                double dx = fb.pos.getX() - mc.player.getX();
                double dz = fb.pos.getZ() - mc.player.getZ();
                if (dx * dx + dz * dz > 512.0 * 512.0) continue;
                Box b = new Box(fb.pos).expand(1.5);
                event.renderer.box(b, boxFill, boxLine, ShapeMode.Both, 0);
                double bx = fb.pos.getX() + 0.5;
                double bz = fb.pos.getZ() + 0.5;
                event.renderer.line(bx, Math.max(0.0, fb.pos.getY() - 10.0), bz, bx, Math.min(255.0, fb.pos.getY() + 90.0), bz, beamCol);
            }
        }
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (mc.player == null || mc.world == null || mc.textRenderer == null) return;
        if (endOnly.get() && mc.world.getRegistryKey() != World.END) return;
        DrawContext ctx = event.drawContext;
        int sw = mc.getWindow().getScaledWidth();

        // Compact live status pill at top-center (always shows whether Spiral Search is running, paused, or waiting for takeoff)
        String pill;
        int pillCol;
        if (!spiralAutoFly.get()) {
            pill = String.format(Locale.ROOT, "🛰 末地扫图: 仅扫描模式 | 已发现基地:%d", foundBases.size());
            pillCol = 0xFF70E8FF;
        } else if (!mc.player.isGliding()) {
            pill = String.format(Locale.ROOT, "🛰 末地螺旋搜图: 待机中 (起飞滑翔后自动开飞) | 已发现:%d", foundBases.size());
            pillCol = 0xFFFFD860;
        } else if (spiralPausedOnFind) {
            pill = String.format(Locale.ROOT, "⏸ 发现基地已自动悬停 · 轻按 [W] 继续螺旋搜图 | 已发现:%d", foundBases.size());
            pillCol = 0xFFFF9840;
        } else {
            double rem = Math.hypot(spiralTargetX - mc.player.getX(), spiralTargetZ - mc.player.getZ());
            String originLbl = fixedOriginZero.get() ? "(0,0)" : "当前点";
            pill = String.format(Locale.ROOT, "🛰 末地%s方形搜图 · 第%d圈[%d/4] (距拐点 %.0fm) | 已发现:%d",
                originLbl, spiralRing, spiralCorner + 1, rem, foundBases.size());
            pillCol = 0xFF48FF9E;
        }
        int pw = mc.textRenderer.getWidth(pill);
        int px = (sw - pw) / 2;
        int py = 44; // Cleanly below the 050° compass heading box!
        ctx.fill(px - 6, py - 2, px + pw + 6, py + 11, 0xA806141C);
        ctx.drawText(mc.textRenderer, pill, px, py, pillCol, true);

        // Top-center alert banner for 12 seconds upon discovering a base
        FoundBase alert = latestAlert;
        if (alert != null) {
            long age = System.currentTimeMillis() - alert.foundMs;
            if (age >= 0L && age < 12000L) {
                double dist = Math.hypot(alert.pos.getX() - mc.player.getX(), alert.pos.getZ() - mc.player.getZ());
                String title = String.format(Locale.ROOT,
                    "★ 发现末地基地!  X:%d  Y:%d  Z:%d  (%.0fm)",
                    alert.pos.getX(), alert.pos.getY(), alert.pos.getZ(), dist);
                String sub = spiralPausedOnFind
                    ? String.format(Locale.ROOT, "潜影盒:%d | 功能块:%d | 人工块:%d  ·  轻按 [W] 继续自动搜图", alert.shulkers, alert.functional, alert.artificial)
                    : String.format(Locale.ROOT, "潜影盒:%d  |  功能块:%d  |  人工块:%d  (已保存 bulu-end-bases.txt)", alert.shulkers, alert.functional, alert.artificial);
                int w1 = mc.textRenderer.getWidth(title);
                int w2 = mc.textRenderer.getWidth(sub);
                int bw = Math.max(w1, w2) + 20;
                int bx = (sw - bw) / 2;
                int by = 60;
                ctx.fill(bx, by, bx + bw, by + 28, 0xCC061820);
                ctx.fill(bx, by, bx + bw, by + 1, 0xFF38F0FF);
                ctx.fill(bx, by + 27, bx + bw, by + 28, 0xFF38F0FF);
                ctx.drawText(mc.textRenderer, title, (sw - w1) / 2, by + 4, 0xFFFFE048, true);
                ctx.drawText(mc.textRenderer, sub, (sw - w2) / 2, by + 16, 0xFF70F5FF, true);
            }
        }
    }

    @Override
    public String getInfoString() {
        if (spiralAutoFly.get()) {
            return spiralPausedOnFind
                ? String.format(Locale.ROOT, "已悬停(按W继续) | 第%d圈", spiralRing)
                : String.format(Locale.ROOT, "第%d圈[%d/4] | 基地:%d", spiralRing, spiralCorner + 1, foundBases.size());
        }
        return String.format(Locale.ROOT, "基地:%d", foundBases.size());
    }
}
