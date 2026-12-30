package bep.hax.modules;

import bep.hax.Bep;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractBlockC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;

public class AutoPortal extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgRender = settings.createGroup("Render");

    private final List<BlockPos> waitingForBreak = new ArrayList<>();

    private final Setting<Integer> placeDelay = sgGeneral.add(new IntSetting.Builder()
        .name("place-delay")
        .description("Ticks between each obsidian placement.")
        .defaultValue(1)
        .sliderRange(1, 20)
        .build()
    );

    private final Setting<Integer> blocksPerTick = sgGeneral.add(new IntSetting.Builder()
        .name("blocks-per-tick")
        .description("How many blocks to place each tick.")
        .defaultValue(1)
        .sliderRange(1, 5)
        .build()
    );

    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder()
        .name("render")
        .description("Renders the portal frame as it's being placed.")
        .defaultValue(true)
        .build()
    );

    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode")
        .description("How the box is rendered.")
        .defaultValue(ShapeMode.Both)
        .visible(render::get)
        .build()
    );

    private final Setting<Boolean> renderInterior = sgRender.add(new BoolSetting.Builder()
        .name("render-interior")
        .description("Renders a glowing nether portal curtain preview inside the 2x3 frame.")
        .defaultValue(true)
        .visible(render::get)
        .build()
    );

    private final Setting<Boolean> pulseAnimation = sgRender.add(new BoolSetting.Builder()
        .name("pulse-animation")
        .description("Adds smooth breathing pulse animation to the active block and portal curtain.")
        .defaultValue(true)
        .visible(render::get)
        .build()
    );

    private final Setting<Boolean> rainbowOutline = sgRender.add(new BoolSetting.Builder()
        .name("rainbow-outline")
        .description("Uses a smooth rainbow wave effect on pending portal frame outlines.")
        .defaultValue(false)
        .visible(render::get)
        .build()
    );

    private final Setting<Double> fadeDuration = sgRender.add(new DoubleSetting.Builder()
        .name("fade-duration")
        .description("Duration in seconds to smoothly fade out the portal preview after completion or obstruction.")
        .defaultValue(1.5)
        .range(0.0, 5.0)
        .sliderRange(0.0, 3.0)
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder()
        .name("side-color")
        .description("Fill color for pending obsidian blocks.")
        .defaultValue(new SettingColor(138, 85, 255, 35))
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
        .name("line-color")
        .description("Outline color for pending obsidian blocks.")
        .defaultValue(new SettingColor(165, 110, 255, 235))
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> activeColor = sgRender.add(new ColorSetting.Builder()
        .name("active-color")
        .description("Highlight color for the block currently being placed.")
        .defaultValue(new SettingColor(255, 210, 70, 255))
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> placedColor = sgRender.add(new ColorSetting.Builder()
        .name("placed-color")
        .description("Confirmation color for already placed obsidian blocks.")
        .defaultValue(new SettingColor(50, 235, 170, 180))
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> interiorColor = sgRender.add(new ColorSetting.Builder()
        .name("interior-color")
        .description("Color of the 2x3 portal energy curtain preview.")
        .defaultValue(new SettingColor(185, 65, 255, 70))
        .visible(() -> render.get() && renderInterior.get())
        .build()
    );

    private final Setting<SettingColor> obstructedColor = sgRender.add(new ColorSetting.Builder()
        .name("obstructed-color")
        .description("Warning color for blocks obstructing the portal area.")
        .defaultValue(new SettingColor(255, 55, 55, 220))
        .visible(render::get)
        .build()
    );

    private final List<BlockPos> portalBlocks = new ArrayList<>();
    private final List<BlockPos> interiorBlocks = new ArrayList<>();
    private final List<BlockPos> obstructedBlocks = new ArrayList<>();

    private int delay = 0;
    private int index = 0;
    private boolean finishingFade = false;
    private boolean obstructedFade = false;
    private long fadeStartMs = 0L;

    public AutoPortal() {
        super(Bep.STASH, "auto-portal", "For the Base Hunter who has places to be.");
    }

    @Override
    public void onActivate() {
        if (mc.player == null || mc.world == null) {
            toggle();
            return;
        }

        int obsidianCount = 0;
        for (int i = 0; i < 36; i++) {
            if (mc.player.getInventory().getStack(i).getItem() == Items.OBSIDIAN) {
                obsidianCount += mc.player.getInventory().getStack(i).getCount();
            }
        }
        if (obsidianCount < 10) {
            error("Not enough obsidian to build the portal (need at least 10)!");
            toggle();
            return;
        }

        portalBlocks.clear();
        interiorBlocks.clear();
        obstructedBlocks.clear();
        waitingForBreak.clear();
        index = 0;
        delay = 0;
        finishingFade = false;
        obstructedFade = false;
        fadeStartMs = 0L;

        Direction forward = mc.player.getHorizontalFacing();
        Direction right = forward.rotateYClockwise();
        BlockPos standingPos = mc.player.getBlockPos();
        BlockPos blockBelow = standingPos.down();
        double blockHeight = mc.world.getBlockState(blockBelow).getCollisionShape(mc.world, blockBelow).getMax(Direction.Axis.Y);
        if (blockHeight < 1.0) {
            standingPos = standingPos.up();
        }
        BlockPos base = standingPos
            .offset(forward, 2)
            .offset(right, -1);

        List<BlockPos> checkPositions = List.of(
            base.offset(right, 1), base.offset(right, 2),
            base.offset(right, 0).up(1), base.offset(right, 0).up(2), base.offset(right, 0).up(3),
            base.offset(right, 3).up(1), base.offset(right, 3).up(2), base.offset(right, 3).up(3),
            base.offset(right, 1).up(4), base.offset(right, 2).up(4)
        );

        // Compute 2x3 interior blocks for portal curtain preview
        for (int y = 1; y <= 3; y++) {
            interiorBlocks.add(base.offset(right, 1).up(y));
            interiorBlocks.add(base.offset(right, 2).up(y));
        }

        int obsidianCheck = 0;
        for (BlockPos checkPos : checkPositions) {
            if (mc.world.getBlockState(checkPos).getBlock().asItem() == Items.OBSIDIAN) {
                obsidianCheck++;
            } else if (!mc.world.getBlockState(checkPos).isReplaceable()) {
                obstructedBlocks.add(checkPos);
            }
        }

        if (obsidianCheck >= checkPositions.size()) {
            error("A portal already exists here!");
            toggle();
            return;
        }

        if (!obstructedBlocks.isEmpty()) {
            error("Portal area obstructed (" + obstructedBlocks.size() + " blocks). Move and try again.");
            portalBlocks.addAll(checkPositions);
            index = checkPositions.size();
            if (render.get() && fadeDuration.get() > 0.0) {
                obstructedFade = true;
                fadeStartMs = System.currentTimeMillis();
            } else {
                toggle();
            }
            return;
        }

        portalBlocks.add(base.offset(right, 1));
        portalBlocks.add(base.offset(right, 2));
        for (int i = 1; i <= 3; i++) {
            portalBlocks.add(base.offset(right, 0).up(i));
        }
        for (int i = 1; i <= 3; i++) {
            portalBlocks.add(base.offset(right, 3).up(i));
        }
        portalBlocks.add(base.offset(right, 1).up(4));
        portalBlocks.add(base.offset(right, 2).up(4));

        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getStack(i).getItem() == Items.OBSIDIAN) {
                mc.player.getInventory().setSelectedSlot(i);
                break;
            }
        }
    }

    @Override
    public void onDeactivate() {
        portalBlocks.clear();
        interiorBlocks.clear();
        obstructedBlocks.clear();
        waitingForBreak.clear();
        index = 0;
        delay = 0;
        finishingFade = false;
        obstructedFade = false;
        fadeStartMs = 0L;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        if (finishingFade || obstructedFade) {
            long elapsed = System.currentTimeMillis() - fadeStartMs;
            if (elapsed >= (long) (fadeDuration.get() * 1000.0)) {
                toggle();
            }
            return;
        }

        if (!(mc.player.getMainHandStack().getItem() instanceof BlockItem blockItem)) return;
        if (blockItem.getBlock().asItem() != Items.OBSIDIAN) return;

        if (index >= portalBlocks.size()) {
            toggle();
            return;
        }

        delay++;
        if (delay < placeDelay.get()) return;

        for (int i = 0; i < blocksPerTick.get() && index < portalBlocks.size(); i++, index++) {
            BlockPos pos = portalBlocks.get(index);
            if (!mc.world.getBlockState(pos).isReplaceable()) {
                if (!waitingForBreak.contains(pos) && mc.world.getBlockState(pos).getBlock().asItem() != Items.OBSIDIAN) {
                    if (mc.interactionManager != null) {
                        mc.interactionManager.attackBlock(pos, Direction.UP);
                        mc.player.swingHand(Hand.MAIN_HAND);
                        waitingForBreak.add(pos);
                    }
                }
                index--;
                return;
            }
            waitingForBreak.remove(pos);
            BlockHitResult bhr = new BlockHitResult(Vec3d.ofCenter(pos), Direction.UP, pos, false);
            mc.player.networkHandler.sendPacket(new PlayerActionC2SPacket(
                PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
            mc.player.networkHandler.sendPacket(new PlayerInteractBlockC2SPacket(
                Hand.OFF_HAND, bhr, mc.player.currentScreenHandler.getRevision() + 2));
            mc.player.networkHandler.sendPacket(new PlayerActionC2SPacket(
                PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
            mc.player.swingHand(Hand.MAIN_HAND);
        }

        delay = 0;
        if (index >= portalBlocks.size()) {
            for (int i = 0; i < 9; i++) {
                if (mc.player.getInventory().getStack(i).getItem() == Items.FLINT_AND_STEEL) {
                    mc.player.getInventory().setSelectedSlot(i);
                    BlockPos firePos = portalBlocks.get(0).up();
                    BlockHitResult fireHit = new BlockHitResult(Vec3d.ofCenter(firePos), Direction.UP, firePos, false);
                    mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, fireHit);
                    mc.player.swingHand(Hand.MAIN_HAND);
                    break;
                }
            }
            info("Portal complete. AutoPortal disabled.");
            if (render.get() && fadeDuration.get() > 0.0) {
                finishingFade = true;
                fadeStartMs = System.currentTimeMillis();
            } else {
                toggle();
            }
        }
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!render.get() || portalBlocks.isEmpty()) return;

        long now = System.currentTimeMillis();
        float fadeFactor = 1.0f;
        if (finishingFade || obstructedFade) {
            double durMs = Math.max(1.0, fadeDuration.get() * 1000.0);
            fadeFactor = MathHelper.clamp(1.0f - (float) ((now - fadeStartMs) / durMs), 0.0f, 1.0f);
            if (fadeFactor <= 0.01f) return;
        }

        double pulse = pulseAnimation.get() ? (0.5 + 0.5 * Math.sin(now / 180.0)) : 0.5;

        // 1. Render 2x3 Nether Portal glowing energy curtain preview
        if (renderInterior.get() && !interiorBlocks.isEmpty() && !obstructedFade) {
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (BlockPos p : interiorBlocks) {
                if (p.getX() < minX) minX = p.getX();
                if (p.getY() < minY) minY = p.getY();
                if (p.getZ() < minZ) minZ = p.getZ();
                if (p.getX() > maxX) maxX = p.getX();
                if (p.getY() > maxY) maxY = p.getY();
                if (p.getZ() > maxZ) maxZ = p.getZ();
            }
            double x1 = minX, y1 = minY, z1 = minZ;
            double x2 = maxX + 1.0, y2 = maxY + 1.0, z2 = maxZ + 1.0;
            // Make it a sleek thin curtain in the center plane of the portal frame
            if (maxX == minX) {
                x1 += 0.38;
                x2 -= 0.38;
            } else if (maxZ == minZ) {
                z1 += 0.38;
                z2 -= 0.38;
            }
            SettingColor ic = interiorColor.get();
            float curtainPulse = (float) (0.72 + 0.28 * pulse);
            Color cSide = new Color(ic.r, ic.g, ic.b, Math.round(ic.a * curtainPulse * fadeFactor));
            Color cLine = new Color(
                Math.min(255, ic.r + 45),
                Math.min(255, ic.g + 45),
                255,
                Math.round(Math.min(255, ic.a * 2.5f) * curtainPulse * fadeFactor)
            );
            event.renderer.box(new Box(x1, y1, z1, x2, y2, z2), cSide, cLine, ShapeMode.Both, 0);
        }

        // 2. Render frame blocks by state
        for (int i = 0; i < portalBlocks.size(); i++) {
            BlockPos pos = portalBlocks.get(i);

            if (obstructedFade && obstructedBlocks.contains(pos)) {
                double flash = 0.55 + 0.45 * Math.sin(now / 90.0);
                SettingColor oc = obstructedColor.get();
                Color oSide = new Color(oc.r, oc.g, oc.b, Math.round(oc.a * 0.45f * flash * fadeFactor));
                Color oLine = new Color(oc.r, oc.g, oc.b, Math.round(oc.a * flash * fadeFactor));
                double expand = 0.02 * flash;
                event.renderer.box(
                    new Box(pos.getX() - expand, pos.getY() - expand, pos.getZ() - expand,
                            pos.getX() + 1.0 + expand, pos.getY() + 1.0 + expand, pos.getZ() + 1.0 + expand),
                    oSide, oLine, ShapeMode.Both, 0
                );
                continue;
            }

            if (i < index && !obstructedFade) {
                // Already placed confirmation glow
                SettingColor pc = placedColor.get();
                Color pSide = new Color(pc.r, pc.g, pc.b, Math.round(pc.a * 0.22f * fadeFactor));
                Color pLine = new Color(pc.r, pc.g, pc.b, Math.round(pc.a * fadeFactor));
                event.renderer.box(pos, pSide, pLine, shapeMode.get(), 0);
            } else if (i == index && !finishingFade && !obstructedFade) {
                // Active target block with breathing pulse expansion
                SettingColor ac = activeColor.get();
                double expand = pulseAnimation.get() ? (0.035 * pulse) : 0.015;
                Color aSide = new Color(ac.r, ac.g, ac.b, Math.round((55 + 45 * pulse) * fadeFactor));
                Color aLine = new Color(ac.r, ac.g, ac.b, Math.round(ac.a * fadeFactor));
                event.renderer.box(
                    new Box(pos.getX() - expand, pos.getY() - expand, pos.getZ() - expand,
                            pos.getX() + 1.0 + expand, pos.getY() + 1.0 + expand, pos.getZ() + 1.0 + expand),
                    aSide, aLine, ShapeMode.Both, 0
                );
            } else {
                // Pending blocks (with optional rainbow wave)
                Color pSide;
                Color pLine;
                if (rainbowOutline.get()) {
                    float hue = (float) (((now / 2200.0) + i * 0.08) % 1.0);
                    int rgb = java.awt.Color.HSBtoRGB(hue, 0.78f, 1.0f);
                    int r = (rgb >> 16) & 0xFF;
                    int g = (rgb >> 8) & 0xFF;
                    int b = rgb & 0xFF;
                    pSide = new Color(r, g, b, Math.round(sideColor.get().a * fadeFactor));
                    pLine = new Color(r, g, b, Math.round(lineColor.get().a * fadeFactor));
                } else {
                    SettingColor sc = sideColor.get();
                    SettingColor lc = lineColor.get();
                    pSide = new Color(sc.r, sc.g, sc.b, Math.round(sc.a * fadeFactor));
                    pLine = new Color(lc.r, lc.g, lc.b, Math.round(lc.a * fadeFactor));
                }
                event.renderer.box(pos, pSide, pLine, shapeMode.get(), 0);
            }
        }
    }
}
