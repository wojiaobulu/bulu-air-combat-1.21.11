package bep.hax.modules;

import bep.hax.Bep;
import meteordevelopment.meteorclient.events.entity.player.PlayerMoveEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.MovementType;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.Locale;

/**
 * Built-in Rocketless Elytra Flight ("空战无烟鞘翅飞行") for 1.21.11 2b2t.xin Air Combat:
 * - Instant rocketless takeoff (Space jump -> auto-glide + smooth climb, zero fireworks required!)
 * - Anti-cheat-safe energy-conserving climb / hover / dive physics
 * - Dynamic speed ramp with lagback reset & unloaded-chunk auto-stop
 * - Automatic low-durability Elytra replacement
 * - 100% native integration with SpearCombatAssist Fighter-Jet Mode (0), Afterburner, Auto-Pilot (M) & Void Pull-Up!
 */
public class AirCombatElytraFly extends Module {
    private static final int ELYTRA_MAX_DAMAGE = 432;
    private static final int LAGBACK_COOLDOWN_TICKS = 10;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAccel = settings.createGroup("Speed Acceleration");
    private final SettingGroup sgReplace = settings.createGroup("Elytra Replace");

    public final Setting<Boolean> autoTakeoff = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-takeoff")
        .description("无烟自动起飞：离地跳跃后自动展开鞘翅并进入滑翔。")
        .defaultValue(true)
        .build()
    );

    public final Setting<Boolean> autoStop = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-stop")
        .description("未加载区块自动悬停，防止撞进未加载区块拉回。")
        .defaultValue(true)
        .build()
    );

    public final Setting<Double> speed = sgGeneral.add(new DoubleSetting.Builder()
        .name("speed")
        .description("基础巡航速度（格/tick，1.5 = 30 m/s）。")
        .defaultValue(1.5)
        .range(0.1, 17.3)
        .sliderRange(0.5, 4.0)
        .onChanged(this::onInitialSpeedChanged)
        .build()
    );

    public final Setting<Double> downSpeed = sgGeneral.add(new DoubleSetting.Builder()
        .name("down-speed")
        .description("按住潜行(Shift)时的垂直下降速度。")
        .defaultValue(1.0)
        .range(0.1, 4.0)
        .sliderRange(0.2, 2.5)
        .build()
    );

    public final Setting<Boolean> speedAcceleration = sgAccel.add(new BoolSetting.Builder()
        .name("speed-acceleration")
        .description("滑翔期间平滑加速至最高极速。")
        .defaultValue(true)
        .build()
    );

    public final Setting<Double> speedIncreasePerSecond = sgAccel.add(new DoubleSetting.Builder()
        .name("speed-increase-per-second")
        .description("每秒增加的速度（格/tick/秒）。")
        .defaultValue(0.85)
        .range(0.05, 10.0)
        .sliderRange(0.1, 3.0)
        .visible(speedAcceleration::get)
        .build()
    );

    public final Setting<Double> maxSpeed = sgAccel.add(new DoubleSetting.Builder()
        .name("max-speed")
        .description("常规滑翔默认最高极速（2.75 = 55 m/s）。")
        .defaultValue(2.75)
        .range(0.1, 17.3)
        .sliderRange(1.0, 6.0)
        .visible(speedAcceleration::get)
        .onChanged(this::onMaxSpeedChanged)
        .build()
    );

    public final Setting<Boolean> pursuitGradualAccel = sgAccel.add(new BoolSetting.Builder()
        .name("pursuit-gradual-accel")
        .description("锁定追敌（或持续平飞）时突破 55 m/s 默认上限，按低加速度缓慢爬坡冲刺至更高极速。")
        .defaultValue(true)
        .visible(speedAcceleration::get)
        .build()
    );

    public final Setting<Boolean> alwaysGradualAccel = sgAccel.add(new BoolSetting.Builder()
        .name("always-gradual-accel")
        .description("全程平飞都允许缓慢加速突破 55 m/s（关闭则仅在锁定追踪敌人时触发）。")
        .defaultValue(true)
        .visible(() -> speedAcceleration.get() && pursuitGradualAccel.get())
        .build()
    );

    public final Setting<Double> pursuitMaxSpeed = sgAccel.add(new DoubleSetting.Builder()
        .name("pursuit-max-speed")
        .description("二段缓慢加速的最高目标极速（5.0 = 100 m/s）。")
        .defaultValue(5.0)
        .range(2.5, 6.5)
        .sliderRange(2.75, 5.5)
        .visible(() -> speedAcceleration.get() && pursuitGradualAccel.get())
        .build()
    );

    public final Setting<Double> pursuitAccelPerSecond = sgAccel.add(new DoubleSetting.Builder()
        .name("pursuit-accel-per-second")
        .description("超过 55 m/s 后的缓慢爬坡加速度（格/tick/秒，0.18 ≈ +3.6 m/s²，越低越稳）。")
        .defaultValue(0.18)
        .range(0.03, 1.5)
        .sliderRange(0.05, 0.5)
        .visible(() -> speedAcceleration.get() && pursuitGradualAccel.get())
        .build()
    );

    public final Setting<Boolean> disableAccelerationWhileAscending = sgAccel.add(new BoolSetting.Builder()
        .name("disable-accel-while-ascending")
        .description("按空格爬升时暂停水平加速，防止拉高被反作弊弹回。")
        .defaultValue(true)
        .visible(speedAcceleration::get)
        .build()
    );

    public final Setting<Boolean> resetAfterLagback = sgAccel.add(new BoolSetting.Builder()
        .name("reset-after-lagback")
        .description("触发服务器拉回后自动重置加速进度。")
        .defaultValue(true)
        .visible(speedAcceleration::get)
        .build()
    );

    private final Setting<Boolean> elytraReplace = sgReplace.add(new BoolSetting.Builder()
        .name("elytra-replace")
        .description("鞘翅濒临损坏时自动从背包切换备用鞘翅。")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> durabilityThreshold = sgReplace.add(new IntSetting.Builder()
        .name("durability-threshold")
        .description("剩余耐久低于等于该值时自动换装新鞘翅。")
        .defaultValue(12)
        .range(2, 100)
        .sliderRange(5, 50)
        .visible(elytraReplace::get)
        .build()
    );

    private boolean hasElytra = false;
    private volatile int activeGlideTicks = 0;
    private volatile int pursuitOverdriveTicks = 0;
    private volatile int lagbackCooldown = 0;
    private volatile double adaptiveSoftCap = 6.5;
    private volatile long lastLagbackMs = 0L;
    private boolean pursuitLockedNow = false;
    private boolean impactPrecisionSlowdown = false;
    private int takeoffCooldown = 0;
    private int replaceCooldown = 0;
    private boolean normalizingSpeed = false;

    public void setPursuitLocked(boolean locked) {
        this.pursuitLockedNow = locked;
    }

    /** Caps speed to ~37 m/s (1.85 b/t) in the final 14m Spear impact corridor so 1 tick NEVER steps over the 2.0-4.5m hit window! */
    public void setImpactPrecisionSlowdown(boolean active) {
        this.impactPrecisionSlowdown = active;
    }

    public AirCombatElytraFly() {
        super(Bep.CATEGORY, "air-combat-elytra-fly", "内置空战无烟鞘翅飞行：支持无烟起飞、稳定悬停/爬升/俯冲、平滑加力加速与低耐久自动换鞘翅。");
    }

    @Override
    public void onActivate() {
        activeGlideTicks = 0;
        pursuitOverdriveTicks = 0;
        lagbackCooldown = 0;
        adaptiveSoftCap = 6.5;
        takeoffCooldown = 0;
        replaceCooldown = 0;
        // Prevent double-travel rubberband conflict if WaveXin BetterElytraFly is also enabled
        if (Modules.get() != null) {
            Module bef = Modules.get().get("better-elytra-fly");
            if (bef != null && bef.isActive()) {
                bef.toggle();
                info("已自动关闭 WaveXin BetterElytraFly 防止飞行冲突");
            }
        }
    }

    @Override
    public void onDeactivate() {
        hasElytra = false;
        activeGlideTicks = 0;
        pursuitOverdriveTicks = 0;
        lagbackCooldown = 0;
        adaptiveSoftCap = 6.5;
        pursuitLockedNow = false;
        impactPrecisionSlowdown = false;
        takeoffCooldown = 0;
        replaceCooldown = 0;
    }

    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) {
            hasElytra = false;
            activeGlideTicks = 0;
            pursuitOverdriveTicks = 0;
            lagbackCooldown = 0;
            adaptiveSoftCap = 6.5;
            pursuitLockedNow = false;
            takeoffCooldown = 0;
            replaceCooldown = 0;
            return;
        }

        ItemStack chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        hasElytra = isUsableElytra(chest);

        if (takeoffCooldown > 0) takeoffCooldown--;
        if (lagbackCooldown > 0) lagbackCooldown--;

        // Rocketless Auto-Takeoff: hold Space while airborne (or falling > 2.2 blocks) to pop glide cleanly without accidental stair/ladder triggers!
        if (autoTakeoff.get() && hasElytra && !mc.player.isGliding() && takeoffCooldown == 0) {
            boolean wantsTakeoff = (mc.currentScreen == null && mc.options.jumpKey.isPressed() && mc.player.getVelocity().y < 0.16)
                || mc.player.fallDistance > 2.2f;
            boolean canDeploy = wantsTakeoff
                && !mc.player.isOnGround()
                && !mc.player.isClimbing()
                && !mc.player.isTouchingWater()
                && !mc.player.isInLava()
                && !mc.player.hasVehicle()
                && !mc.player.getAbilities().flying;
            if (canDeploy && mc.getNetworkHandler() != null) {
                mc.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(mc.player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
                mc.player.startGliding();
                takeoffCooldown = 4;
            }
        }

        boolean gliding = hasElytra && mc.player.isGliding();
        if (!gliding) {
            activeGlideTicks = 0;
            pursuitOverdriveTicks = 0;
        } else if (lagbackCooldown == 0) {
            boolean ascending = disableAccelerationWhileAscending.get() && mc.options.jumpKey.isPressed();
            boolean pressingForward = mc.options.forwardKey.isPressed();
            if (!ascending && pressingForward) {
                activeGlideTicks++;
                double stage1Cap = Math.max(speed.get(), maxSpeed.get());
                double stage1Spd = speed.get() + (activeGlideTicks / 20.0) * speedIncreasePerSecond.get();
                boolean canOverdrive = pursuitGradualAccel.get() && (alwaysGradualAccel.get() || pursuitLockedNow);
                if (canOverdrive && stage1Spd >= stage1Cap) {
                    pursuitOverdriveTicks++;
                } else if (!canOverdrive && pursuitOverdriveTicks > 0) {
                    pursuitOverdriveTicks = Math.max(0, pursuitOverdriveTicks - 2);
                }
            } else if (!pressingForward && pursuitOverdriveTicks > 0) {
                pursuitOverdriveTicks = Math.max(0, pursuitOverdriveTicks - 3);
            }
            // Slowly relax adaptive lagback soft-cap after 6s of clean flight
            if (adaptiveSoftCap < pursuitMaxSpeed.get() && System.currentTimeMillis() - lastLagbackMs > 6000L) {
                adaptiveSoftCap = Math.min(pursuitMaxSpeed.get(), adaptiveSoftCap + 0.005);
            }
        }
    }

    @EventHandler
    private void onTickPost(TickEvent.Post event) {
        if (!elytraReplace.get() || mc.player == null || mc.world == null) return;
        if (replaceCooldown > 0) {
            replaceCooldown--;
            return;
        }

        ItemStack chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        if (!chest.isOf(Items.ELYTRA)) return;
        int rem = remainingDurability(chest);
        if (rem > durabilityThreshold.get()) return;

        int bestSlot = -1;
        int bestRem = durabilityThreshold.get();
        var inv = mc.player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            if (isUsableElytra(s)) {
                int sr = remainingDurability(s);
                if (sr > bestRem) {
                    bestRem = sr;
                    bestSlot = i;
                }
            }
        }
        if (bestSlot != -1) {
            InvUtils.move().from(bestSlot).toArmor(2);
            replaceCooldown = 20;
            info("已自动切换备用鞘翅 (耐久 " + bestRem + ")");
        }
    }

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        if (resetAfterLagback.get() && event.packet instanceof PlayerPositionLookS2CPacket) {
            double curSpd = currentFlightSpeed();
            double stage1Cap = Math.max(speed.get(), maxSpeed.get());
            if (curSpd > stage1Cap + 0.08) {
                // Remember server's practical speed ceiling (~92% of lagback speed) to avoid repeated rubberbanding
                adaptiveSoftCap = Math.max(stage1Cap, curSpd * 0.92);
                lastLagbackMs = System.currentTimeMillis();
            }
            activeGlideTicks = 0;
            pursuitOverdriveTicks = 0;
            lagbackCooldown = LAGBACK_COOLDOWN_TICKS;
        }
    }

    @EventHandler
    private void onPlayerMove(PlayerMoveEvent event) {
        if (mc.player == null || mc.world == null || !hasElytra || !mc.player.isGliding()) return;
        if (autoStop.get()) {
            ChunkPos cp = mc.player.getChunkPos();
            if (!mc.world.getChunkManager().isChunkLoaded(cp.x, cp.z)) {
                mc.player.setVelocity(Vec3d.ZERO);
                event.movement = Vec3d.ZERO;
            }
        }
    }

    /**
     * Hooked from LivingEntityMixin.travel(Vec3d) HEAD on mc.player.
     * Returns true if vanilla travel() should be cancelled and replaced with our rocketless flight physics.
     */
    public boolean handleTravelPre() {
        if (!isActive() || mc.player == null || mc.world == null || !hasElytra || !mc.player.isGliding()) {
            return false;
        }

        Vec3d look = getLookVec();
        double lookHoriz = Math.sqrt(look.x * look.x + look.z * look.z);
        Vec3d vel = mc.player.getVelocity();
        double vx = vel.x;
        double vy = vel.y;
        double vz = vel.z;
        double horizSpeed = Math.sqrt(vx * vx + vz * vz);

        boolean holdingSneak = mc.options.sneakKey.isPressed();
        boolean holdingJump = mc.options.jumpKey.isPressed();

        if (holdingSneak) {
            vy = -downSpeed.get();
        } else if (!holdingJump) {
            vy = 0.0;
        }

        if (holdingJump) {
            if (horizSpeed > 0.0) {
                // Energy-conserving rocketless climb (2b2t.xin anti-cheat-safe!)
                double lift = horizSpeed * 0.01325;
                vy += lift * 3.2;
                if (lookHoriz > 1e-6) {
                    vx -= (look.x * lift) / lookHoriz;
                    vz -= (look.z * lift) / lookHoriz;
                }
            } else {
                double[] dir = directionSpeedKey(currentFlightSpeed());
                vx = dir[0];
                vz = dir[1];
            }
        }

        if (lookHoriz > 1e-6) {
            vx += ((look.x / lookHoriz) * horizSpeed - vx) * 0.1;
            vz += ((look.z / lookHoriz) * horizSpeed - vz) * 0.1;
        }

        if (!holdingJump) {
            double[] dir = directionSpeedKey(currentFlightSpeed());
            vx = dir[0];
            vz = dir[1];
        }

        // Vanilla Elytra air drag coefficients
        vy *= 0.9900000095367432;
        vx *= 0.9800000190734863;
        vz *= 0.9900000095367432;

        mc.player.setVelocity(vx, vy, vz);
        mc.player.move(MovementType.SELF, mc.player.getVelocity());
        return true;
    }

    private double currentFlightSpeed() {
        double base = speed.get();
        if (!speedAcceleration.get() || lagbackCooldown > 0) return base;
        double stage1Cap = Math.max(base, maxSpeed.get());
        double ramp1 = MathHelper.clamp(base + (activeGlideTicks / 20.0) * speedIncreasePerSecond.get(), base, stage1Cap);
        double spd;
        if (!pursuitGradualAccel.get() || pursuitOverdriveTicks <= 0) {
            spd = ramp1;
        } else {
            double stage2Target = Math.min(Math.max(stage1Cap, pursuitMaxSpeed.get()), Math.max(stage1Cap, adaptiveSoftCap));
            double ramp2 = stage1Cap + (pursuitOverdriveTicks / 20.0) * pursuitAccelPerSecond.get();
            spd = MathHelper.clamp(ramp2, stage1Cap, stage2Target);
        }
        // Anti-Step-Over Terminal Precision Cap (1.95 b/t = 39 m/s, ONLY for static/head-on high-relative-speed passes):
        // Guarantees >=1 server tick lands inside [2.0m, 4.5m] without ever hurting tail-chase closing speed!
        if (impactPrecisionSlowdown && spd > 1.95) {
            return 1.95;
        }
        return spd;
    }

    private Vec3d getLookVec() {
        float pitch = mc.player.getPitch() * ((float) Math.PI / 180.0f);
        float yaw = -mc.player.getYaw() * ((float) Math.PI / 180.0f);
        float cosYaw = MathHelper.cos(yaw);
        float sinYaw = MathHelper.sin(yaw);
        float cosPitch = MathHelper.cos(pitch);
        float sinPitch = MathHelper.sin(pitch);
        return new Vec3d(sinYaw * cosPitch, -sinPitch, cosYaw * cosPitch);
    }

    private double[] directionSpeedKey(double spd) {
        float forward = (mc.options.forwardKey.isPressed() ? 1.0f : 0.0f) - (mc.options.backKey.isPressed() ? 1.0f : 0.0f);
        float strafe = (mc.options.leftKey.isPressed() ? 1.0f : 0.0f) - (mc.options.rightKey.isPressed() ? 1.0f : 0.0f);
        float yaw = mc.player.getYaw();

        if (forward != 0.0f) {
            if (strafe > 0.0f) yaw += (forward > 0.0f ? -45.0f : 45.0f);
            else if (strafe < 0.0f) yaw += (forward > 0.0f ? 45.0f : -45.0f);
            strafe = 0.0f;
            forward = (forward > 0.0f) ? 1.0f : -1.0f;
        }

        double rad = Math.toRadians(yaw + 90.0f);
        double sin = Math.sin(rad);
        double cos = Math.cos(rad);
        double posX = forward * spd * cos + strafe * spd * sin;
        double posZ = forward * spd * sin - strafe * spd * cos;
        return new double[] { posX, posZ };
    }

    private void onInitialSpeedChanged(double val) {
        if (normalizingSpeed) return;
        if (maxSpeed.get() < val) {
            normalizingSpeed = true;
            maxSpeed.set(val);
            normalizingSpeed = false;
        }
    }

    private void onMaxSpeedChanged(double val) {
        if (normalizingSpeed) return;
        if (speed.get() > val) {
            normalizingSpeed = true;
            speed.set(val);
            normalizingSpeed = false;
        }
    }

    private static int remainingDurability(ItemStack stack) {
        int max = stack.getMaxDamage() > 0 ? stack.getMaxDamage() : ELYTRA_MAX_DAMAGE;
        return Math.max(0, max - stack.getDamage());
    }

    private static boolean isUsableElytra(ItemStack stack) {
        return !stack.isEmpty() && stack.isOf(Items.ELYTRA) && remainingDurability(stack) > 1;
    }

    @Override
    public String getInfoString() {
        return String.format(Locale.ROOT, "%.1f m/s", currentFlightSpeed() * 20.0);
    }
}
