package bep.hax.modules;

import bep.hax.Bep;
import bep.hax.util.RotationUtils;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.Renderer2D;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friend;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.meteorclient.utils.misc.input.Input;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.NametagUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.sound.PositionedSoundInstance;
import org.joml.Vector3d;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.AttackRangeComponent;
import net.minecraft.component.type.FireworksComponent;
import net.minecraft.component.type.KineticWeaponComponent;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;
import net.minecraft.util.hit.HitResult;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.s2c.play.ChatMessageS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket;
import net.minecraft.network.packet.s2c.play.GameMessageS2CPacket;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class SpearCombatAssist extends Module {
    public enum ThrustMode {
        Jab,
        Joust,
        Both
    }

    public enum BoxStyle {
        Corners,
        FullLines,
        Both
    }

    private final SettingGroup sgSpear = settings.createGroup("Spear Lock");
    private final SettingGroup sgRange = settings.createGroup("Attack Range");
    private final SettingGroup sgHitbox = settings.createGroup("Air PvP Hitboxes");
    private final SettingGroup sgUi = settings.createGroup("Combat UI");
    private final SettingGroup sgFlightHud = settings.createGroup("Aircraft Flight HUD");

    // --- Spear Auto-Lock & Thrust (Free Movement!) ---
    private final Setting<Boolean> autoLockThrust = sgSpear.add(new BoolSetting.Builder()
        .name("spear-auto-lock")
        .description("Enables fighter-jet gaze radar lock (gaze 1.5s to lock red rotating box and track target).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> autoSteerCamera = sgSpear.add(new BoolSetting.Builder()
        .name("spear-auto-steer-camera")
        .description("Smoothly follows the locked target with your camera AFTER the 1.5s gaze lock completes (never pulls camera while scanning).")
        .defaultValue(true)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Double> gazeLockSeconds = sgSpear.add(new DoubleSetting.Builder()
        .name("gaze-lock-seconds")
        .description("Seconds you must gaze at an enemy player on screen to lock onto them (default 1.5s).")
        .defaultValue(1.5)
        .range(0.3, 8.0)
        .sliderRange(0.5, 5.0)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Double> mobGazeLockSeconds = sgSpear.add(new DoubleSetting.Builder()
        .name("mob-gaze-lock-seconds")
        .description("Seconds you must gaze at a non-player mob/creature on screen to lock onto it (default 3.0s).")
        .defaultValue(3.0)
        .range(0.3, 10.0)
        .sliderRange(0.5, 6.0)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Double> gazeConeDegrees = sgSpear.add(new DoubleSetting.Builder()
        .name("gaze-cone-degrees")
        .description("Angular cone (degrees from center crosshair) used to gaze-acquire a target.")
        .defaultValue(14.0)
        .range(4.0, 35.0)
        .sliderRange(6.0, 25.0)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Boolean> autoAttack = sgSpear.add(new BoolSetting.Builder()
        .name("spear-auto-attack")
        .description("OFF by default: only locks and displays radar HUD while you attack manually.")
        .defaultValue(false)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Boolean> antiWeaveCounterStrike = sgSpear.add(new BoolSetting.Builder()
        .name("spear-anti-weave-strike")
        .description("ON by default: when a locked enemy weaves/strafes inside attack range (<4.6m) where Right-Click kinetic joust cannot trigger (too close <2.0m or sideways low relative speed), lands a clean 1-tick server-aimed counter-stab so KillAura dodgers never get free hits.")
        .defaultValue(true)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Keybind> cancelLockKey = sgSpear.add(new KeybindSetting.Builder()
        .name("cancel-lock-key")
        .description("Press this key to immediately cancel target tracking / lock (default: X). Middle mouse button also works.")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_X))
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Keybind> radarToggleKey = sgSpear.add(new KeybindSetting.Builder()
        .name("radar-toggle-key")
        .description("Press this key anytime to toggle the Fire-Control Radar ON/OFF while keeping Fighter-Jet HUD & flight mode active (default: Z).")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_Z))
        .build()
    );

    private final Setting<Boolean> middleClickToggleLock = sgSpear.add(new BoolSetting.Builder()
        .name("middle-click-toggle-lock")
        .description("Press Middle Mouse Button in-game to pause or resume target locking at any time.")
        .defaultValue(true)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Boolean> spaceShiftHeight = sgSpear.add(new BoolSetting.Builder()
        .name("spear-space-shift-height")
        .description("Hold Space to rise and Shift to descend smoothly during Elytra flight WITHOUT pulling your camera angle.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> heightPitchRate = sgSpear.add(new DoubleSetting.Builder()
        .name("spear-height-pitch-rate")
        .description("Smooth vertical climb/descend speed when holding Space or Shift (does not tilt camera).")
        .defaultValue(0.42)
        .range(0.10, 1.50)
        .sliderRange(0.15, 1.00)
        .visible(spaceShiftHeight::get)
        .build()
    );

    private final Setting<Boolean> onlyWithSpear = sgSpear.add(new BoolSetting.Builder()
        .name("only-with-spear")
        .description("Only activate auto-lock thrust while holding a spear.")
        .defaultValue(true)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Keybind> thrustHoldKey = sgSpear.add(new KeybindSetting.Builder()
        .name("spear-hold-key")
        .description("Optional hold key: if bound, auto-lock thrust only runs while holding this key.")
        .defaultValue(Keybind.none())
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<ThrustMode> thrustMode = sgSpear.add(new EnumSetting.Builder<ThrustMode>()
        .name("spear-thrust-mode")
        .description("Jab = instant zero-delay left-click stab on closest hitbox edge; Joust = hold right-click spear charge while locking; Both = joust on approach + instant jab in range.")
        .defaultValue(ThrustMode.Jab)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Double> attackRange = sgSpear.add(new DoubleSetting.Builder()
        .name("spear-attack-range")
        .description("Maximum eye-to-hitbox distance (blocks) to stab. Spear naturally reaches ~4.5 blocks.")
        .defaultValue(4.8)
        .range(2.5, 6.5)
        .sliderRange(3.0, 6.5)
        .build()
    );

    private final Setting<Double> minCooldown = sgSpear.add(new DoubleSetting.Builder()
        .name("spear-min-cooldown")
        .description("Minimum attack cooldown (0.5-1.0) to stab immediately during brief air PvP pass-by windows.")
        .defaultValue(0.85)
        .range(0.4, 1.0)
        .sliderRange(0.5, 1.0)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Boolean> instantSnapInRange = sgSpear.add(new BoolSetting.Builder()
        .name("spear-instant-snap")
        .description("Instantly snaps server aim onto the closest hitbox point the moment an enemy enters attack range (never miss fast fly-by windows).")
        .defaultValue(true)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Double> lockRange = sgSpear.add(new DoubleSetting.Builder()
        .name("spear-lock-range")
        .description("Maximum radar detection & lock range (blocks). Locked targets remain tracked even off-screen.")
        .defaultValue(96.0)
        .range(16.0, 256.0)
        .sliderRange(24.0, 192.0)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Boolean> silentLock = sgSpear.add(new BoolSetting.Builder()
        .name("spear-silent-lock")
        .description("OFF by default: directly steers your crosshair & Elytra flight path onto the target so manual stabs and jousting connect.")
        .defaultValue(false)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Double> maxTurnSpeed = sgSpear.add(new DoubleSetting.Builder()
        .name("spear-max-turn-speed")
        .description("Max yaw/pitch degrees per tick for smooth steering (lower = smoother, higher = tighter lock).")
        .defaultValue(22.0)
        .range(4.0, 120.0)
        .sliderRange(6.0, 60.0)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Double> aimLeadTicks = sgSpear.add(new DoubleSetting.Builder()
        .name("spear-aim-lead")
        .description("Velocity lead prediction (ticks) for hitting fast gliding targets in air PvP.")
        .defaultValue(2.0)
        .range(0.0, 6.0)
        .sliderRange(0.0, 5.0)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Boolean> ghostEvasionPredict = sgSpear.add(new BoolSetting.Builder()
        .name("spear-ghost-evasion-predict")
        .description("Uses the 3D Escape Ghost curve (turn-rate + A/D zig-zag damping + live TTI) to predict and attack where an evading enemy will juke.")
        .defaultValue(true)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Boolean> pursuitFireworkBoost = sgSpear.add(new BoolSetting.Builder()
        .name("spear-pursuit-firework-boost")
        .description("ElytraTarget-style pursuit booster: automatically fires a safe non-explosive Firework Rocket when locked onto an enemy and speed drops (or right after a totem pop), then swaps right back to your Spear.")
        .defaultValue(true)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Double> pursuitFireworkMinSpeed = sgSpear.add(new DoubleSetting.Builder()
        .name("pursuit-firework-min-speed")
        .description("Airspeed threshold (m/s) below which a safe pursuit boost firework is automatically fired while chasing a locked target.")
        .defaultValue(30.0)
        .range(12.0, 45.0)
        .sliderRange(15.0, 42.0)
        .visible(() -> autoLockThrust.get() && pursuitFireworkBoost.get())
        .build()
    );

    private final Setting<Double> pursuitFireworkCooldown = sgSpear.add(new DoubleSetting.Builder()
        .name("pursuit-firework-cooldown")
        .description("Minimum seconds between automatic pursuit boost fireworks.")
        .defaultValue(1.1)
        .range(0.5, 4.0)
        .sliderRange(0.6, 3.0)
        .visible(() -> autoLockThrust.get() && pursuitFireworkBoost.get())
        .build()
    );

    private final Setting<Integer> chargeTicks = sgSpear.add(new IntSetting.Builder()
        .name("spear-charge-ticks")
        .description("Ticks to hold right-click spear charge before releasing.")
        .defaultValue(8)
        .range(2, 30)
        .sliderRange(3, 20)
        .visible(() -> autoLockThrust.get() && thrustMode.get() != ThrustMode.Jab)
        .build()
    );

    private final Setting<Boolean> ignoreFriends = sgSpear.add(new BoolSetting.Builder()
        .name("spear-ignore-friends")
        .description("Do not lock onto Meteor friends.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> targetPlayers = sgSpear.add(new BoolSetting.Builder()
        .name("spear-target-players")
        .description("Highlight and lock onto enemy players.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> targetHostiles = sgSpear.add(new BoolSetting.Builder()
        .name("spear-target-hostiles")
        .description("Highlight and lock onto hostile mobs (zombies, skeletons, phantoms, etc.).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> targetPassives = sgSpear.add(new BoolSetting.Builder()
        .name("spear-target-passives")
        .description("Highlight and lock onto passive/neutral mobs (cows, pigs, villagers, etc.).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> lockMobs = sgSpear.add(new BoolSetting.Builder()
        .name("spear-lock-mobs")
        .description("Also auto-lock and stab mobs with spear (players always take priority if both are in range).")
        .defaultValue(true)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Boolean> autoNudgeWasd = sgSpear.add(new BoolSetting.Builder()
        .name("spear-wasd-nudge")
        .description("Gently uses WASD to close horizontal distance when a Y-axis height difference prevents hitting a locked target. Automatically yields 100% control whenever you press WASD.")
        .defaultValue(true)
        .visible(autoLockThrust::get)
        .build()
    );

    private final Setting<Double> nudgeExtraRange = sgSpear.add(new DoubleSetting.Builder()
        .name("spear-nudge-range")
        .description("Extra distance beyond attack range within which WASD micro-nudge activates.")
        .defaultValue(4.0)
        .range(1.0, 10.0)
        .sliderRange(1.5, 8.0)
        .visible(() -> autoLockThrust.get() && autoNudgeWasd.get())
        .build()
    );

    private final Setting<Double> minNudgeYDiff = sgSpear.add(new DoubleSetting.Builder()
        .name("spear-nudge-min-y")
        .description("Minimum Y-axis height difference (blocks) to trigger WASD micro-nudge (set 0 to nudge on any miss).")
        .defaultValue(0.5)
        .range(0.0, 4.0)
        .sliderRange(0.0, 3.0)
        .visible(() -> autoLockThrust.get() && autoNudgeWasd.get())
        .build()
    );

    // --- Attack Range Indicator ---
    private final Setting<Boolean> showAttackRange = sgRange.add(new BoolSetting.Builder()
        .name("show-attack-range")
        .description("Renders a sleek 3D attack range ring around you.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> ringYOffset = sgRange.add(new DoubleSetting.Builder()
        .name("range-ring-height")
        .description("Vertical offset of the attack range ring relative to your feet.")
        .defaultValue(0.15)
        .range(0.0, 1.8)
        .sliderRange(0.0, 1.5)
        .visible(showAttackRange::get)
        .build()
    );

    private final Setting<SettingColor> rangeIdleColor = sgRange.add(new ColorSetting.Builder()
        .name("range-idle-color")
        .description("Ring color when no target is inside attack range.")
        .defaultValue(new SettingColor(0, 215, 255, 175))
        .visible(showAttackRange::get)
        .build()
    );

    private final Setting<SettingColor> rangeInRangeColor = sgRange.add(new ColorSetting.Builder()
        .name("range-hit-color")
        .description("Ring color when an enemy is within your attack range.")
        .defaultValue(new SettingColor(255, 65, 85, 235))
        .visible(showAttackRange::get)
        .build()
    );

    // --- Air PvP Enemy Hitboxes ---
    private final Setting<Boolean> airPvpHitboxes = sgHitbox.add(new BoolSetting.Builder()
        .name("air-pvp-hitboxes")
        .description("Renders enhanced smooth 3D hitboxes for enemy players (optimized for Elytra air PvP).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> hitboxRange = sgHitbox.add(new DoubleSetting.Builder()
        .name("hitbox-render-range")
        .description("Maximum distance to render selectable & locked target boxes.")
        .defaultValue(128.0)
        .range(16.0, 256.0)
        .sliderRange(32.0, 192.0)
        .visible(airPvpHitboxes::get)
        .build()
    );

    private final Setting<BoxStyle> hitboxStyle = sgHitbox.add(new EnumSetting.Builder<BoxStyle>()
        .name("hitbox-style")
        .description("Corners = sleek 3D tactical corner brackets; FullLines = full wireframe; Both = brackets + faint tint.")
        .defaultValue(BoxStyle.Corners)
        .visible(airPvpHitboxes::get)
        .build()
    );

    private final Setting<Boolean> targetReticle = sgHitbox.add(new BoolSetting.Builder()
        .name("hitbox-lock-reticle")
        .description("Draws a crisp 3D diamond reticle on the currently locked target.")
        .defaultValue(true)
        .visible(airPvpHitboxes::get)
        .build()
    );

    private final Setting<Boolean> velocityLeadBox = sgHitbox.add(new BoolSetting.Builder()
        .name("velocity-lead-box")
        .description("Draws a predicted future hitbox and velocity vector line ahead of fast-moving/gliding enemies.")
        .defaultValue(true)
        .visible(airPvpHitboxes::get)
        .build()
    );

    private final Setting<Double> leadBoxTicks = sgHitbox.add(new DoubleSetting.Builder()
        .name("lead-box-ticks")
        .description("How many ticks ahead to project the velocity lead hitbox.")
        .defaultValue(2.5)
        .range(0.5, 6.0)
        .sliderRange(1.0, 5.0)
        .visible(() -> airPvpHitboxes.get() && velocityLeadBox.get())
        .build()
    );

    private final Setting<SettingColor> normalEnemyColor = sgHitbox.add(new ColorSetting.Builder()
        .name("enemy-hitbox-color")
        .description("Hitbox color for grounded enemies outside attack range.")
        .defaultValue(new SettingColor(255, 115, 220, 215))
        .visible(airPvpHitboxes::get)
        .build()
    );

    private final Setting<SettingColor> glidingEnemyColor = sgHitbox.add(new ColorSetting.Builder()
        .name("gliding-hitbox-color")
        .description("Hitbox color for enemies gliding with an Elytra.")
        .defaultValue(new SettingColor(255, 165, 35, 240))
        .visible(airPvpHitboxes::get)
        .build()
    );

    private final Setting<SettingColor> inRangeEnemyColor = sgHitbox.add(new ColorSetting.Builder()
        .name("in-range-hitbox-color")
        .description("Hitbox color when the enemy is inside your attack range.")
        .defaultValue(new SettingColor(45, 255, 125, 255))
        .visible(airPvpHitboxes::get)
        .build()
    );

    private final Setting<SettingColor> leadBoxColor = sgHitbox.add(new ColorSetting.Builder()
        .name("lead-hitbox-color")
        .description("Color of the predicted velocity lead box and movement vector.")
        .defaultValue(new SettingColor(80, 225, 255, 200))
        .visible(() -> airPvpHitboxes.get() && velocityLeadBox.get())
        .build()
    );

    private final Setting<SettingColor> hostileMobColor = sgHitbox.add(new ColorSetting.Builder()
        .name("hostile-hitbox-color")
        .description("Hitbox color for hostile mobs.")
        .defaultValue(new SettingColor(255, 95, 95, 210))
        .visible(() -> airPvpHitboxes.get() && targetHostiles.get())
        .build()
    );

    private final Setting<SettingColor> passiveMobColor = sgHitbox.add(new ColorSetting.Builder()
        .name("passive-hitbox-color")
        .description("Hitbox color for passive and neutral mobs.")
        .defaultValue(new SettingColor(255, 235, 110, 195))
        .visible(() -> airPvpHitboxes.get() && targetPassives.get())
        .build()
    );

    // --- 2D Tactical Combat UI ---
    private final Setting<Boolean> showCombatUi = sgUi.add(new BoolSetting.Builder()
        .name("show-combat-ui")
        .description("Displays a sleek 2D HUD panel with locked target HP, distance, Y-height diff, and cooldown.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> hideUiNoTarget = sgUi.add(new BoolSetting.Builder()
        .name("hide-ui-no-target")
        .description("Automatically hide the combat UI when no target is locked.")
        .defaultValue(true)
        .visible(showCombatUi::get)
        .build()
    );

    private final Setting<Double> combatUiX = sgUi.add(new DoubleSetting.Builder()
        .name("combat-ui-x")
        .description("Horizontal position of the combat UI (0.0 = left, 0.5 = center, 1.0 = right).")
        .defaultValue(0.50)
        .range(0.05, 0.95)
        .sliderRange(0.05, 0.95)
        .visible(showCombatUi::get)
        .build()
    );

    private final Setting<Double> combatUiY = sgUi.add(new DoubleSetting.Builder()
        .name("combat-ui-y")
        .description("Vertical position of the combat UI (0.0 = top, 1.0 = bottom).")
        .defaultValue(0.16)
        .range(0.04, 0.92)
        .sliderRange(0.04, 0.92)
        .visible(showCombatUi::get)
        .build()
    );

    private final Setting<Boolean> showStatusPanel = sgUi.add(new BoolSetting.Builder()
        .name("show-status-panel")
        .description("Displays the dynamic color-shifting Fighter & Fire-Control status card in the bottom-right corner.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> statusPanelScale = sgUi.add(new DoubleSetting.Builder()
        .name("status-panel-scale")
        .description("Scale multiplier for the bottom-right status panel.")
        .defaultValue(1.0)
        .range(0.60, 1.50)
        .sliderRange(0.65, 1.35)
        .visible(showStatusPanel::get)
        .build()
    );

    private final Setting<Boolean> showTotemPopBanner = sgUi.add(new BoolSetting.Builder()
        .name("show-totem-pop-banner")
        .description("Displays a high-end tactical combat banner & counter whenever an enemy player pops a Totem of Undying.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> sleekMinimapChat = sgUi.add(new BoolSetting.Builder()
        .name("sleek-minimap-chat")
        .description("Moves the chat box cleanly below the top-left minimap with a refined translucent glass design, compact scale, and full multi-line wrapping for long messages.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> minimapOnlyGliding = sgUi.add(new BoolSetting.Builder()
        .name("minimap-only-gliding")
        .description("Hides Xaero's Minimap on the ground and shows it automatically as soon as you take off / glide with an Elytra.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> chatBoxY = sgUi.add(new IntSetting.Builder()
        .name("chat-box-y")
        .description("Vertical Y offset (pixels from top) for flight-mode popup chat toasts (default 138, cleanly below Xaero minimap).")
        .defaultValue(138)
        .range(24, 280)
        .sliderRange(40, 220)
        .visible(sleekMinimapChat::get)
        .build()
    );

    private final Setting<Double> chatBoxScale = sgUi.add(new DoubleSetting.Builder()
        .name("chat-box-scale")
        .description("Compact font scale for flight-mode popup chat toasts (0.62 = sleek & never overlaps ALT/PIT HUD).")
        .defaultValue(0.62)
        .range(0.45, 1.00)
        .sliderRange(0.50, 0.90)
        .visible(sleekMinimapChat::get)
        .build()
    );

    // --- Aircraft Flight Attitude HUD ---
    private final Setting<Boolean> showFlightHud = sgFlightHud.add(new BoolSetting.Builder()
        .name("show-flight-hud")
        .description("Displays a fighter-jet style pitch ladder, angle readout, airspeed, and altitude HUD.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> flightHudOnlyGliding = sgFlightHud.add(new BoolSetting.Builder()
        .name("flight-hud-only-gliding")
        .description("Only show the aircraft attitude HUD while gliding with an Elytra.")
        .defaultValue(true)
        .visible(showFlightHud::get)
        .build()
    );

    private final Setting<Boolean> hideVanillaCrosshair = sgFlightHud.add(new BoolSetting.Builder()
        .name("hide-vanilla-crosshair")
        .description("Hides Minecraft's default '+' crosshair while the aircraft air-combat HUD is active.")
        .defaultValue(true)
        .visible(showFlightHud::get)
        .build()
    );

    private final Setting<Boolean> wAngleFlight = sgFlightHud.add(new BoolSetting.Builder()
        .name("override-elytra-velocity")
        .description("Fighter-Jet W-Pitch Flight Mode (press 0 anytime to toggle ON/OFF): hold W to climb/dive along your camera Y-angle; turn OFF for smokeless climb.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Keybind> fighterModeKey = sgFlightHud.add(new KeybindSetting.Builder()
        .name("fighter-mode-key")
        .description("Quick hotkey to toggle Fighter-Jet Mode (default: 0; Numpad 0 also works).")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_0))
        .build()
    );

    private final Setting<Double> wFlightSpeed = sgFlightHud.add(new DoubleSetting.Builder()
        .name("w-flight-speed")
        .description("Flight speed (blocks/tick) when holding W along your look angle (1.35 = ~27 m/s).")
        .defaultValue(1.35)
        .range(0.4, 3.5)
        .sliderRange(0.5, 2.5)
        .visible(wAngleFlight::get)
        .build()
    );

    private final Setting<Boolean> fighterAfterburner = sgFlightHud.add(new BoolSetting.Builder()
        .name("fighter-afterburner")
        .description("Automatically enables WaveXin BetterElytraFly Speed Acceleration (Afterburner) in Fighter-Jet Mode so you easily catch up to accelerated enemies.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> afterburnerMaxSpeed = sgFlightHud.add(new DoubleSetting.Builder()
        .name("afterburner-max-speed")
        .description("Maximum Fighter-Jet Afterburner speed synced to BetterElytraFly (default 2.50 = 50 m/s, super stable on 2b2t.xin with zero lagback; max 17.3).")
        .defaultValue(2.50)
        .range(1.8, 17.3)
        .sliderRange(2.0, 10.0)
        .visible(fighterAfterburner::get)
        .build()
    );

    private final Setting<Double> afterburnerAccel = sgFlightHud.add(new DoubleSetting.Builder()
        .name("afterburner-accel")
        .description("Speed increase per second while gliding in Fighter-Jet Afterburner mode (up to 10.0/s).")
        .defaultValue(0.85)
        .range(0.10, 10.0)
        .sliderRange(0.20, 4.0)
        .visible(fighterAfterburner::get)
        .build()
    );

    private final Setting<Keybind> autopilotKey = sgFlightHud.add(new KeybindSetting.Builder()
        .name("autopilot-key-grave")
        .description("Press · (`) while gliding to toggle Auto-Pilot: with NO locked target = hands-free forward cruise (locked heading & altitude); WITH a locked target = tail-pursuit pacing right behind the target!")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_GRAVE_ACCENT))
        .build()
    );

    private final Setting<Double> autopilotFollowDist = sgFlightHud.add(new DoubleSetting.Builder()
        .name("autopilot-follow-dist")
        .description("Desired tail-following distance (blocks) behind a locked target during Auto-Pilot pursuit.")
        .defaultValue(8.0)
        .range(3.0, 24.0)
        .sliderRange(4.0, 18.0)
        .build()
    );

    private final Setting<SettingColor> flightHudColor = sgFlightHud.add(new ColorSetting.Builder()
        .name("flight-hud-color")
        .description("Primary color of the aircraft pitch ladder and flight readouts.")
        .defaultValue(new SettingColor(55, 255, 175, 220))
        .visible(showFlightHud::get)
        .build()
    );

    private final Setting<Boolean> rwrWarnings = sgFlightHud.add(new BoolSetting.Builder()
        .name("rwr-warnings")
        .description("Fighter-Jet RWR Alerts: rear blind-spot enemy approach, real F-16/F-22 GPWS Break-X PULL UP, and low fuel warnings.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> obstacleAvoidance = sgFlightHud.add(new BoolSetting.Builder()
        .name("obstacle-avoidance")
        .description("Forward 3D mountain/pillar collision scanner while gliding: highlights impending impact in red and gently steers around the safest open direction while keeping full manual control (press B to toggle).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Keybind> obstacleToggleKey = sgFlightHud.add(new KeybindSetting.Builder()
        .name("obstacle-toggle-key")
        .description("Press this key anytime to toggle Forward Obstacle Avoidance ON/OFF for easy landing (default: B).")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_B))
        .build()
    );

    private final Setting<Boolean> takeoffBootAnim = sgFlightHud.add(new BoolSetting.Builder()
        .name("takeoff-boot-anim")
        .description("Plays a sleek 0.42s Fighter-Jet cockpit power-on self-test expansion animation & chime every time you spread Elytra wings and take off.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> showElytraFuel = sgFlightHud.add(new BoolSetting.Builder()
        .name("show-elytra-fuel")
        .description("Displays your Elytra durability as a Fighter-Jet Fuel Drum (油量) gauge in the top-right corner.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> showTotemCounter = sgFlightHud.add(new BoolSetting.Builder()
        .name("show-totem-counter")
        .description("Displays your total remaining Totems of Undying in the top-right corner right below the Fuel Drum.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> enemyIntentAlerts = sgFlightHud.add(new BoolSetting.Builder()
        .name("enemy-intent-alerts")
        .description("Real-time tactical intent alerts on the locked target (jousting spear, eating gapple, drawing bow, folding Elytra, switching to crystal/mace/pearl/wind charge).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> airEscapeGhost = sgFlightHud.add(new BoolSetting.Builder()
        .name("air-escape-ghost")
        .description("AIRBORNE ENEMIES ONLY: projects 3 subtle low-opacity 3D holographic ghost silhouettes + curved escape arc ahead of flying/gliding enemies (press N to toggle).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Keybind> ghostToggleKey = sgFlightHud.add(new KeybindSetting.Builder()
        .name("ghost-toggle-key")
        .description("Press this key anytime to toggle the 3D Air Escape Ghost Silhouettes ON/OFF (default: N).")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_N))
        .build()
    );

    private final Setting<Keybind> wingmanAddKey = sgFlightHud.add(new KeybindSetting.Builder()
        .name("wingman-add-key")
        .description("Hold this key for 5s while locked onto a player to grant [F] Whitelist (Green Wingman, never locked; removable in Right-Shift panel).")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_C))
        .build()
    );

    private final Setting<List<String>> wingmanWhitelist = sgFlightHud.add(new StringListSetting.Builder()
        .name("wingman-whitelist")
        .description("绿色僚机 [F] 白名单：列表内玩家不会被火控锁定，并永久显示绿色僚机标识。在此面板点击减号即可解除白名单。")
        .defaultValue(new ArrayList<>())
        .onChanged(this::onWingmanListChanged)
        .build()
    );

    private final Setting<Boolean> showAttitudeBall = sgFlightHud.add(new BoolSetting.Builder()
        .name("show-attitude-ball")
        .description("Displays a real aircraft Attitude Indicator (ADI / 斜度姿态仪) in the bottom-left corner showing live pitch, artificial horizon, and simulated turn bank/roll angle.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> showSpeedLines = sgFlightHud.add(new BoolSetting.Builder()
        .name("show-speed-lines")
        .description("Renders Fighter-Jet supersonic radial cockpit airflow lines (>22 m/s) and 3D twin Elytra wingtip vapor trails + Mach rings.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> vanillaJetExhaust = sgFlightHud.add(new BoolSetting.Builder()
        .name("vanilla-jet-exhaust")
        .description("VANILLA-VISIBLE TO ALL PLAYERS: silently fires safe non-explosive Firework Rockets for visual exhaust (OFF by default to avoid conflicting with Pursuit Firework Boost).")
        .defaultValue(false)
        .build()
    );

    private final Setting<Double> jetExhaustInterval = sgFlightHud.add(new DoubleSetting.Builder()
        .name("jet-exhaust-interval")
        .description("Seconds between automatic safe jet-exhaust firework bursts (lower = denser plume, default 0.9s).")
        .defaultValue(0.9)
        .range(0.4, 5.0)
        .sliderRange(0.5, 3.0)
        .visible(vanillaJetExhaust::get)
        .build()
    );

    private final Setting<Boolean> radarLockSound = sgFlightHud.add(new BoolSetting.Builder()
        .name("radar-lock-sound")
        .description("Plays crisp fighter-jet radar scan pings while gazing and a lock-on confirmation chime (plus RWR alert beeps).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> radarSoundVolume = sgFlightHud.add(new DoubleSetting.Builder()
        .name("radar-sound-volume")
        .description("Audio volume for radar scan pings, lock confirmation, and RWR alerts.")
        .defaultValue(0.45)
        .range(0.05, 1.0)
        .sliderRange(0.10, 1.0)
        .visible(radarLockSound::get)
        .build()
    );

    private LivingEntity currentTarget = null;    // Confirmed locked target (RED rotating box, persists off-screen!)
    private LivingEntity acquiringTarget = null;  // Target currently being gazed at (0 -> 1.5s/3.0s)
    private UUID rememberedLockUuid = null;       // Remembered target UUID for instant 0s re-lock after brief render-distance exit!
    private String rememberedLockName = "";
    private long rememberedLockLostMs = 0L;
    private Vec3d rememberedLastPos = null;
    private boolean voidPullUpActive = false;
    private boolean voidDrivingClimb = false;
    private long lastVoidWarnBeepMs = 0L;
    private double gazeAccumSec = 0.0;
    private double gazeGraceSec = 0.0;
    private boolean chargingSpear = false;
    private int chargeCounter = 0;
    private int postReleaseDelay = 0;
    private int lockedTicks = 0;
    private int lastTargetId = -1;
    private float lastLockYaw = 0f;
    private float lastLockPitch = 0f;
    private boolean hasLastLockRot = false;
    private boolean nudgingWasd = false;
    private double smoothVertVel = 0.0;
    private double smoothedSpeedBps = 0.0;
    private boolean lockPaused = false;
    private boolean middleMouseWasDown = false;
    private boolean cancelKeyWasDown = false;
    private boolean radarToggleWasDown = false;
    private boolean ghostToggleWasDown = false;
    private boolean obstacleToggleWasDown = false;
    private boolean autopilotActive = false;
    private boolean autopilotKeyWasDown = false;
    private boolean autopilotDrivingForward = false;
    private float autopilotCruiseYaw = 0f;
    private double autopilotCruiseAlt = 0.0;
    private boolean wFlightCancelled = false;
    private boolean zeroKeyWasDown = false;
    private boolean fighterDrivingHeight = false;
    private int fighterHeightDir = 0; // +1 climb, -1 dive, 0 level (hysteresis prevents jumpKey chatter!)
    private boolean wasGlidingInFighter = false;
    private int elytraRecastCooldown = 0;
    private boolean afterburnerSynced = false;
    private boolean pendingSpearRejoust = false;
    private boolean spearResetDoneForPass = false;
    private long lastSpearContactMs = 0L;
    private int lastSpearContactId = -1;
    private int passBreakTicks = 0;
    private int closeOrbitTicks = 0;
    private int totemFinishTicks = 0;
    private int lastTargetHurtTime = 0;
    private boolean lockedTargetWasGliding = false;
    private long targetFoldedElytraMs = 0L;
    private Vec3d prevTargetVel = Vec3d.ZERO;
    private Vec3d prevTargetVel2 = Vec3d.ZERO;
    private Vec3d targetAccel = Vec3d.ZERO;
    private int prevTargetVelId = -1;
    private double targetYawRateRad = 0.0;
    private double targetZigZagFactor = 0.0;
    private boolean targetEvadingActive = false;
    private Vec3d lastGhostInterceptPos = null;
    private double smoothedVertBps = 0.0;
    private double smoothedRollDeg = 0.0;
    private double smoothedGForce = 1.0;
    private double prevTickVy = 0.0;
    private boolean hasPrevTickVy = false;
    private float prevPlayerYaw = 0f;
    private boolean hasPrevYaw = false;
    private boolean wasGlidingForBoot = false;
    private int groundedTicksForBoot = 10;
    private boolean readyForBootAnim = true;
    private boolean landingShutdownArmed = false;
    private boolean landingShutdownSoundPlayed = false;
    private long takeoffBootStartMs = 0L;
    private long landingShutdownStartMs = 0L;
    private long weaponsHotBootStartMs = 0L;
    private long weaponsCoolStartMs = 0L;
    private long lockConfirmTimeMs = 0L;
    private BlockPos obstacleHitPos = null;
    private double obstacleHitDist = 0.0;
    private String obstacleAvoidHint = "";
    private boolean obstacleDrivingClimb = false;
    private boolean obstacleEvading = false;
    private boolean obstacleRecovering = false;
    private float obstacleSavedYaw = 0f;
    private float obstacleSavedPitch = 0f;
    private float obstacleLastSetYaw = 0f;
    private int obstacleClearTicks = 0;
    private String hudNoticeText = "";
    private long hudNoticeTimeMs = 0L;
    private long lastRadarPingMs = 0L;
    private long lastRwrBeepMs = 0L;
    private long lastPullUpBeepMs = 0L;
    private long lastJetExhaustMs = 0L;
    private int pullUpBeepStep = 0;
    private final Map<UUID, Integer> totemPops = new ConcurrentHashMap<>();
    private final Map<Integer, Float> trackedEntityHp = new java.util.HashMap<>();
    private final Map<Integer, Integer> trackedEntityHurt = new java.util.HashMap<>();
    private final Map<Integer, Vec3d> smoothedEnemyVel = new java.util.HashMap<>();
    private static final class DamagePopup {
        final double x, y, z;
        final float damage;
        final long createdMs;
        DamagePopup(double x, double y, double z, float damage, long createdMs) {
            this.x = x; this.y = y; this.z = z; this.damage = damage; this.createdMs = createdMs;
        }
    }
    private final Deque<DamagePopup> damagePopups = new ArrayDeque<>();
    private long lastHitMarkerMs = 0L;
    private float lastHitMarkerDmg = 0.0f;
    private final Deque<Vec3d> wingtipLeftTrail = new ArrayDeque<>();
    private final Deque<Vec3d> wingtipRightTrail = new ArrayDeque<>();
    private static final ItemStack TOTEM_ICON_STACK = new ItemStack(Items.TOTEM_OF_UNDYING);
    private String lastPopPlayerName = "";
    private int lastPopCount = 0;
    private long lastPopTimeMs = 0L;
    private final Map<Integer, Long> recentDamagedMs = new java.util.HashMap<>();
    private final java.util.Set<Integer> celebratedKillIds = new java.util.HashSet<>();
    private String lastKillTargetName = "";
    private long lastKillTimeMs = 0L;
    private int sessionKillStreak = 0;
    private final Vector3d hudTarget2d = new Vector3d();
    private final Vector3d projTemp2d = new Vector3d();
    private long lastRender2DNanos = 0L;
    private double lastFrameDtSec = 0.016;
    private double smoothLockFbX = 0.0;
    private double smoothLockFbY = 0.0;
    private double smoothLock3dX = 0.0;
    private double smoothLock3dY = 0.0;
    private double smoothLock3dZ = 0.0;
    private double smoothLockRadius = 17.5;
    private int smoothLockTargetId = -1;
    private boolean smoothLockHas3d = false;
    private float pursuitDimAlpha = 0.0f;
    private static final int MAX_WINGMEN = 5;
    private double wingmanHoldSec = 0.0;
    private int wingmanHoldTargetId = -1;
    private long lastWingmanBeepMs = 0L;
    private final List<String> prevWingmanSnapshot = new ArrayList<>();
    private String wingmanSosName = "";
    private UUID wingmanSosUuid = null;
    private String wingmanSosReason = "";
    private long wingmanSosTimeMs = 0L;
    private final Map<UUID, Long> wingmanSosCooldown = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Long> wingmanInviteCooldownMs = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Long> pendingWingmanInvites = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Long> incomingWingmanInvites = new java.util.concurrent.ConcurrentHashMap<>();
    private int prevSelfHurtTime = 0;
    private float prevSelfTotalHp = -1.0f;
    private float prevSelfHealth = -1.0f;
    private long selfHitHoneycombStartMs = 0L;
    private long lastLowHpAlarmMs = 0L;
    private boolean autopilotCruiseSpeedRestored = false;

    public SpearCombatAssist() {
        super(Bep.CATEGORY, "spear-combat-assist", "Attack range ring, Air PvP enemy hitboxes with velocity lead, and free-movement spear auto-lock thrust.");
    }

    public boolean shouldHideVanillaCrosshair() {
        return isActive()
            && showFlightHud.get()
            && hideVanillaCrosshair.get()
            && mc.player != null
            && (!flightHudOnlyGliding.get() || mc.player.isGliding());
    }

    public boolean isSleekMinimapChatActive() {
        return isActive() && sleekMinimapChat.get();
    }

    public boolean shouldHideMinimapNow() {
        if (!isActive() || !minimapOnlyGliding.get() || mc.player == null) return false;
        if (mc.player.isGliding()) return false;
        long landAge = System.currentTimeMillis() - landingShutdownStartMs;
        if (landingShutdownStartMs > 0L && landAge >= 0L && landAge < 460L) return false;
        return true;
    }

    public int getSleekChatY() {
        return chatBoxY.get();
    }

    public float getSleekChatScale() {
        return chatBoxScale.get().floatValue();
    }

    /** True only when Enemy Lock Mode (Combat Orange) is active in flight or during the seamless landing shutdown animation. */
    private boolean isCombatOrangeActive() {
        if (!autoLockThrust.get() || mc.player == null) return false;
        if (mc.player.isGliding()) return true;
        long landAge = System.currentTimeMillis() - landingShutdownStartMs;
        return takeoffBootAnim.get() && landingShutdownStartMs > 0L && landAge >= 0L && landAge < 1120L;
    }

    /** Vertical pixel offset to push vanilla top-right potion status icons cleanly below Fuel Drum + Totem Counter + Wingman Roster Card. */
    public int getStatusEffectOffsetY() {
        if (!isActive()) return 0;
        boolean fuel = showElytraFuel.get();
        boolean totem = showTotemCounter.get();
        int base = (fuel && totem) ? 78 : (fuel ? 50 : (totem ? 36 : 0));
        int wmCount = Math.min(MAX_WINGMEN, wingmanWhitelist.get().size());
        if (wmCount > 0) {
            if (base == 0) base = 8;
            int logicalH = 14 + wmCount * 13;
            int scaledH = (int) Math.ceil(logicalH * 0.72f) + 5;
            base += scaledH;
        }
        return base;
    }

    @Override
    public void onActivate() {
        // Auto-purge own name if it was ever erroneously added to wingmanWhitelist
        if (mc.player != null) {
            String myName = mc.player.getName().getString();
            List<String> cur = new ArrayList<>(wingmanWhitelist.get());
            if (cur.removeIf(n -> n == null || n.isEmpty() || n.equalsIgnoreCase(myName))) {
                wingmanWhitelist.set(cur);
            }
        }
        prevWingmanSnapshot.clear();
        prevWingmanSnapshot.addAll(wingmanWhitelist.get());
        // Disable legacy cosmetic firework exhaust & any conflicting firework-consuming modules so Pursuit Boost has exclusive control!
        if (pursuitFireworkBoost.get() && vanillaJetExhaust.get()) {
            vanillaJetExhaust.set(false);
        }
        if (Modules.get() != null) {
            for (String conflictMod : new String[] { "rocket-man", "rocket-jump", "afk-vanilla-fly", "elytra-boost", "elytra-fly" }) {
                Module m = Modules.get().get(conflictMod);
                if (m != null && m.isActive()) {
                    m.toggle();
                }
            }
        }
    }

    @Override
    public void onDeactivate() {
        stopCharge();
        releaseNudgeKeys();
        releaseFighterHeightKeys();
        releaseAutopilotKeys();
        if (autopilotActive) {
            autopilotActive = false;
            restoreBetterElytraSpeed();
        }
        currentTarget = null;
        acquiringTarget = null;
        rememberedLockUuid = null;
        rememberedLockName = "";
        rememberedLockLostMs = 0L;
        rememberedLastPos = null;
        voidPullUpActive = false;
        if (voidDrivingClimb && mc.options != null) {
            mc.options.jumpKey.setPressed(false);
            voidDrivingClimb = false;
        }
        gazeAccumSec = 0.0;
        gazeGraceSec = 0.0;
        postReleaseDelay = 0;
        lockedTicks = 0;
        lastTargetId = -1;
        hasLastLockRot = false;
        smoothVertVel = 0.0;
        lockPaused = false;
        middleMouseWasDown = false;
        cancelKeyWasDown = false;
        radarToggleWasDown = false;
        ghostToggleWasDown = false;
        obstacleToggleWasDown = false;
        wFlightCancelled = false;
        zeroKeyWasDown = false;
        fighterHeightDir = 0;
        wasGlidingInFighter = false;
        elytraRecastCooldown = 0;
        afterburnerSynced = false;
        passBreakTicks = 0;
        closeOrbitTicks = 0;
        totemFinishTicks = 0;
        lastTargetHurtTime = 0;
        hasPrevYaw = false;
        smoothedGForce = 1.0;
        prevTickVy = 0.0;
        hasPrevTickVy = false;
        wasGlidingForBoot = false;
        groundedTicksForBoot = 10;
        readyForBootAnim = true;
        landingShutdownArmed = false;
        landingShutdownSoundPlayed = false;
        weaponsHotBootStartMs = 0L;
        weaponsCoolStartMs = 0L;
        lockConfirmTimeMs = 0L;
        takeoffBootStartMs = 0L;
        landingShutdownStartMs = 0L;
        obstacleHitPos = null;
        obstacleHitDist = 0.0;
        obstacleAvoidHint = "";
        obstacleEvading = false;
        obstacleRecovering = false;
        obstacleClearTicks = 0;
        if (obstacleDrivingClimb && mc.options != null) {
            mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
            obstacleDrivingClimb = false;
        }
        lockedTargetWasGliding = false;
        targetFoldedElytraMs = 0L;
        prevTargetVel = Vec3d.ZERO;
        prevTargetVel2 = Vec3d.ZERO;
        targetAccel = Vec3d.ZERO;
        prevTargetVelId = -1;
        targetYawRateRad = 0.0;
        targetZigZagFactor = 0.0;
        targetEvadingActive = false;
        lastGhostInterceptPos = null;
        hudNoticeText = "";
        hudNoticeTimeMs = 0L;
        totemPops.clear();
        trackedEntityHp.clear();
        trackedEntityHurt.clear();
        smoothedEnemyVel.clear();
        damagePopups.clear();
        lastHitMarkerMs = 0L;
        lastHitMarkerDmg = 0.0f;
        lastSpearContactMs = 0L;
        lastSpearContactId = -1;
        wingtipLeftTrail.clear();
        wingtipRightTrail.clear();
        lastPopPlayerName = "";
        lastPopCount = 0;
        lastPopTimeMs = 0L;
        lastRender2DNanos = 0L;
        smoothLockTargetId = -1;
        smoothLockHas3d = false;
        pursuitDimAlpha = 0.0f;
        wingmanHoldSec = 0.0;
        wingmanHoldTargetId = -1;
        wingmanSosName = "";
        wingmanSosUuid = null;
        wingmanSosReason = "";
        wingmanSosTimeMs = 0L;
        wingmanSosCooldown.clear();
        pendingWingmanInvites.clear();
        incomingWingmanInvites.clear();
        prevSelfHurtTime = 0;
        prevSelfTotalHp = -1.0f;
        prevSelfHealth = -1.0f;
        pendingSpearRejoust = false;
        spearResetDoneForPass = false;
        autopilotCruiseSpeedRestored = false;
        selfHitHoneycombStartMs = 0L;
        lastLowHpAlarmMs = 0L;
        recentDamagedMs.clear();
        celebratedKillIds.clear();
        lastKillTargetName = "";
        lastKillTimeMs = 0L;
        sessionKillStreak = 0;
    }

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        if (mc.world == null || mc.player == null) return;
        if (event.packet instanceof GameMessageS2CPacket gm) {
            String raw = gm.content().getString();
            mc.execute(() -> handleIncomingWingmanChat(raw));
        } else if (event.packet instanceof ChatMessageS2CPacket cm) {
            String raw = cm.unsignedContent() != null ? cm.unsignedContent().getString() : cm.body().content();
            mc.execute(() -> handleIncomingWingmanChat(raw));
        } else if (event.packet instanceof EntityStatusS2CPacket pkt && pkt.getStatus() == 35) {
            Entity ent = pkt.getEntity(mc.world);
            if (ent instanceof PlayerEntity popped && popped != mc.player && isWingman(popped)) {
                // Wingman popped a Totem -> trigger immediate Wingman SOS alert!
                wingmanSosName = popped.getName().getString();
                wingmanSosUuid = popped.getUuid();
                wingmanSosReason = "破图腾!";
                wingmanSosTimeMs = System.currentTimeMillis();
                wingmanSosCooldown.put(popped.getUuid(), wingmanSosTimeMs);
                if (radarLockSound.get()) {
                    float vol = radarSoundVolume.get().floatValue();
                    mc.execute(() -> {
                        if (mc.getSoundManager() != null) {
                            mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), 1.55f, vol));
                            mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 1.85f, vol * 0.85f));
                        }
                    });
                }
            } else if (ent instanceof PlayerEntity popped && popped != mc.player
                && currentTarget != null && popped.getId() == currentTarget.getId()) {
                int count = totemPops.merge(popped.getUuid(), 1, Integer::sum);
                // Relentless Totem-Pop Combo Window (4.0s): stay 100% glued for back-to-back totem pops!
                totemFinishTicks = 80;
                // Only announce on HUD banner when our LOCKED target has popped >= 3 consecutive totems
                if (count >= 3) {
                    lastPopPlayerName = popped.getName().getString();
                    lastPopCount = count;
                    lastPopTimeMs = System.currentTimeMillis();
                    if (radarLockSound.get()) {
                        float vol = radarSoundVolume.get().floatValue();
                        float pitch = Math.min(2.0f, 1.35f + 0.12f * count);
                        mc.execute(() -> {
                            if (mc.getSoundManager() != null) {
                                mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), pitch, vol));
                            }
                        });
                    }
                }
            }
        }
    }

    private void releaseFighterHeightKeys() {
        if (!fighterDrivingHeight || mc.options == null) return;
        if (!voidDrivingClimb && !obstacleDrivingClimb) {
            mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
        }
        mc.options.sneakKey.setPressed(Input.isPressed(mc.options.sneakKey));
        fighterDrivingHeight = false;
    }

    private double getRequiredGazeSeconds(LivingEntity target) {
        return (target instanceof PlayerEntity) ? gazeLockSeconds.get() : mobGazeLockSeconds.get();
    }

    private void releaseAutopilotKeys() {
        if (!autopilotDrivingForward || mc.options == null) return;
        mc.options.forwardKey.setPressed(Input.isPressed(mc.options.forwardKey));
        autopilotDrivingForward = false;
    }

    /** Shuts down ALL chained flight/combat subsystems cleanly upon exiting flight mode,
     *  while preserving any locked target in radar memory for instant 0s re-lock on next takeoff!
     */
    private void shutdownChainedFlightSystemsOnExit() {
        // Preserve locked target in radar memory so next takeoff instantly re-locks!
        if (currentTarget != null && !currentTarget.isDead() && currentTarget.getHealth() > 0.0f) {
            rememberedLockUuid = currentTarget.getUuid();
            rememberedLockName = currentTarget.getName().getString();
            rememberedLockLostMs = System.currentTimeMillis();
            if (!currentTarget.isRemoved()) {
                rememberedLastPos = currentTarget.getBoundingBox().getCenter();
            }
        }
        currentTarget = null;
        acquiringTarget = null;
        gazeAccumSec = 0.0;
        gazeGraceSec = 0.0;
        passBreakTicks = 0;
        closeOrbitTicks = 0;
        totemFinishTicks = 0;
        lastTargetId = -1;
        lockedTicks = 0;

        stopCharge();
        releaseNudgeKeys();
        fighterHeightDir = 0;
        if (autopilotActive) {
            autopilotActive = false;
            releaseAutopilotKeys();
            restoreBetterElytraSpeed();
        }
        obstacleEvading = false;
        obstacleRecovering = false;
        obstacleHitPos = null;
        obstacleAvoidHint = "";
        obstacleClearTicks = 0;
        if (obstacleDrivingClimb && mc.options != null) {
            mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
            obstacleDrivingClimb = false;
        }
        voidPullUpActive = false;
        if (voidDrivingClimb && mc.options != null) {
            mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
            voidDrivingClimb = false;
        }
        releaseFighterHeightKeys();
        weaponsHotBootStartMs = 0L;
        weaponsCoolStartMs = 0L;
    }

    /** Dynamically paces built-in AirCombatElytraFly (and WaveXin BetterElytraFly if present) during Auto-Pilot tail pursuit! */
    @SuppressWarnings("unchecked")
    private void syncAutopilotPacingSpeed(double desiredSpeedBpt) {
        double clamped = MathHelper.clamp(desiredSpeedBpt, 0.55, afterburnerMaxSpeed.get());
        AirCombatElytraFly af = Modules.get().get(AirCombatElytraFly.class);
        if (af != null && af.isActive()) {
            af.speed.set(clamped);
            af.maxSpeed.set(clamped);
        }
        try {
            Module bef = Modules.get().get("better-elytra-fly");
            if (bef == null) return;
            Class<?> cls = bef.getClass();
            ((Setting<Double>) cls.getField("speed").get(bef)).set(clamped);
            ((Setting<Double>) cls.getField("maxSpeed").get(bef)).set(clamped);
        } catch (Throwable ignored) {}
    }

    /** Restores AirCombatElytraFly (and WaveXin BetterElytraFly) speed & afterburner cap after disengaging Auto-Pilot. */
    @SuppressWarnings("unchecked")
    private void restoreBetterElytraSpeed() {
        AirCombatElytraFly af = Modules.get().get(AirCombatElytraFly.class);
        if (af != null) {
            af.speed.set(1.8);
            if (fighterAfterburner.get()) {
                af.speedAcceleration.set(true);
                af.maxSpeed.set(afterburnerMaxSpeed.get());
            }
        }
        try {
            Module bef = Modules.get().get("better-elytra-fly");
            if (bef == null) return;
            Class<?> cls = bef.getClass();
            ((Setting<Double>) cls.getField("speed").get(bef)).set(1.8);
            if (fighterAfterburner.get()) {
                ((Setting<Boolean>) cls.getField("speedAcceleration").get(bef)).set(true);
                ((Setting<Double>) cls.getField("maxSpeed").get(bef)).set(afterburnerMaxSpeed.get());
            }
        } catch (Throwable ignored) {}
    }

    /** Safely syncs Fighter-Jet Afterburner directly into built-in AirCombatElytraFly AND WaveXin BetterElytraFly. */
    @SuppressWarnings("unchecked")
    private void syncBetterElytraAfterburner() {
        if (!fighterAfterburner.get()) return;
        AirCombatElytraFly af = Modules.get().get(AirCombatElytraFly.class);
        if (af != null) {
            af.speedAcceleration.set(true);
            af.maxSpeed.set(afterburnerMaxSpeed.get());
            af.speedIncreasePerSecond.set(afterburnerAccel.get());
            af.disableAccelerationWhileAscending.set(false);
            af.resetAfterLagback.set(true);
            afterburnerSynced = true;
        }
        try {
            Module bef = Modules.get().get("better-elytra-fly");
            if (bef == null) return;
            Class<?> cls = bef.getClass();
            ((Setting<Boolean>) cls.getField("speedAcceleration").get(bef)).set(true);
            ((Setting<Double>) cls.getField("maxSpeed").get(bef)).set(afterburnerMaxSpeed.get());
            ((Setting<Double>) cls.getField("speedIncreasePerSecond").get(bef)).set(afterburnerAccel.get());
            ((Setting<Boolean>) cls.getField("disableAccelerationWhileAscending").get(bef)).set(false);
            ((Setting<Boolean>) cls.getField("resetAfterLagback").get(bef)).set(true);
            afterburnerSynced = true;
        } catch (Throwable ignored) {
            // WaveXinAddon not present or different version — fail silently
        }
    }

    private void pushHudNotice(String msg) {
        hudNoticeText = msg;
        hudNoticeTimeMs = System.currentTimeMillis();
    }

    /** Safely restores WASD keys to whatever the user is physically pressing, never hijacking user input. */
    private void releaseNudgeKeys() {
        if (!nudgingWasd || mc.options == null) return;
        mc.options.forwardKey.setPressed(Input.isPressed(mc.options.forwardKey));
        mc.options.backKey.setPressed(Input.isPressed(mc.options.backKey));
        mc.options.leftKey.setPressed(Input.isPressed(mc.options.leftKey));
        mc.options.rightKey.setPressed(Input.isPressed(mc.options.rightKey));
        nudgingWasd = false;
    }

    /**
     * Parallel WASD micro-nudge: runs IN PARALLEL with user's manual WASD input.
     * Any axis the user is physically pressing is preserved 100%, while the free axis
     * is simultaneously assisted to steer smoothly into spear striking range!
     */
    private void updateWasdNudge(LivingEntity target, double dist, boolean inAttackRange) {
        if (!autoNudgeWasd.get() || target == null || inAttackRange || mc.currentScreen != null || mc.player.isGliding()) {
            releaseNudgeKeys();
            return;
        }

        double maxNudgeDist = attackRange.get() + nudgeExtraRange.get();
        double dy = Math.abs(target.getBoundingBox().getCenter().y - mc.player.getEyePos().y);
        if (dist > maxNudgeDist || dy < minNudgeYDiff.get()) {
            releaseNudgeKeys();
            return;
        }

        double dx = target.getX() - mc.player.getX();
        double dz = target.getZ() - mc.player.getZ();
        double horizDist = Math.hypot(dx, dz);
        if (horizDist < 0.35) {
            releaseNudgeKeys();
            return;
        }

        double rad = Math.toRadians(mc.player.getYaw());
        double fwdX = -Math.sin(rad);
        double fwdZ = Math.cos(rad);
        double rightX = -Math.cos(rad);
        double rightZ = -Math.sin(rad);

        double fwdDot = (dx * fwdX + dz * fwdZ) / horizDist;
        double rightDot = (dx * rightX + dz * rightZ) / horizDist;

        boolean userFwd = Input.isPressed(mc.options.forwardKey);
        boolean userBack = Input.isPressed(mc.options.backKey);
        boolean userLeft = Input.isPressed(mc.options.leftKey);
        boolean userRight = Input.isPressed(mc.options.rightKey);

        boolean userOnFwdAxis = userFwd || userBack;
        boolean userOnStrafeAxis = userLeft || userRight;

        // Parallel blend: keep user's held axis untouched, assist simultaneously on the free axis
        mc.options.forwardKey.setPressed(userOnFwdAxis ? userFwd : (fwdDot > 0.25));
        mc.options.backKey.setPressed(userOnFwdAxis ? userBack : (fwdDot < -0.25));
        mc.options.rightKey.setPressed(userOnStrafeAxis ? userRight : (rightDot > 0.25));
        mc.options.leftKey.setPressed(userOnStrafeAxis ? userLeft : (rightDot < -0.25));
        nudgingWasd = true;
    }

    private void stopCharge() {
        if (chargingSpear && mc.player != null && mc.interactionManager != null) {
            mc.interactionManager.stopUsingItem(mc.player);
            postReleaseDelay = 2; // Wait 2 ticks after releasing right-click so server doesn't drop the next attack packet
        }
        chargingSpear = false;
        chargeCounter = 0;
    }

    private boolean isHoldingSpear() {
        if (mc.player == null) return false;
        ItemStack main = mc.player.getMainHandStack();
        if (main.isEmpty()) return false;
        String path = Registries.ITEM.getId(main.getItem()).getPath();
        return path.contains("spear");
    }

    private boolean isHostileMob(LivingEntity e) {
        return e.getType().getSpawnGroup() == SpawnGroup.MONSTER;
    }

    /** Finds an online player (other than self) whose username appears in a whisper/chat line (server-format independent). */
    private String findOtherOnlinePlayerInMsg(String lowerMsg) {
        if (mc.player == null || mc.getNetworkHandler() == null) return null;
        String myLower = mc.player.getName().getString().toLowerCase(Locale.ROOT);
        String best = null;
        for (var entry : mc.getNetworkHandler().getPlayerList()) {
            if (entry.getProfile() == null || entry.getProfile().name() == null) continue;
            String n = entry.getProfile().name();
            String nl = n.toLowerCase(Locale.ROOT);
            if (nl.isEmpty() || nl.equals(myLower)) continue;
            if (lowerMsg.contains(nl)) {
                if (best == null || n.length() > best.length()) {
                    best = n;
                }
            }
        }
        return best;
    }

    /** Extracts explicit sender name from protocol tag like "[空战僚机申请|FROM:PlayerA]" or returns null. */
    private String extractProtocolSender(String cleanMsg) {
        int idx = cleanMsg.indexOf("|FROM:");
        if (idx < 0) return null;
        int start = idx + 6;
        int end = cleanMsg.indexOf(']', start);
        if (end <= start) return null;
        String name = cleanMsg.substring(start, end).trim();
        return name.isEmpty() ? null : name;
    }

    /** Binds a player into local Green Wingman [F] whitelist + Friends on the main thread, optionally sending mutual ACK. */
    private void bindWingmanOnMainThread(String rawName, boolean sendMutualAck) {
        mc.execute(() -> {
            if (mc.world == null || mc.player == null || rawName == null || rawName.isEmpty()) return;
            String myName = mc.player.getName().getString();
            if (rawName.equalsIgnoreCase(myName)) return; // NEVER bind self as own wingman!

            PlayerEntity matchedPlayer = null;
            for (PlayerEntity p : mc.world.getPlayers()) {
                if (p != mc.player && p.getName().getString().equalsIgnoreCase(rawName)) {
                    matchedPlayer = p;
                    break;
                }
            }
            String exactName = (matchedPlayer != null) ? matchedPlayer.getName().getString() : rawName;
            if (exactName.equalsIgnoreCase(myName)) return;

            List<String> curList = new ArrayList<>(wingmanWhitelist.get());
            curList.removeIf(n -> n == null || n.isEmpty() || n.equalsIgnoreCase(myName));
            boolean already = curList.stream().anyMatch(n -> n.equalsIgnoreCase(exactName));
            if (!already && curList.size() >= MAX_WINGMEN) {
                pushHudNotice("⚠ 僚机白名单已满 (5/5)，无法绑定 " + exactName);
                return;
            }
            if (!already) {
                curList.add(exactName);
                wingmanWhitelist.set(curList);
            }
            if (matchedPlayer != null && Friends.get() != null && !Friends.get().isFriend(matchedPlayer)) {
                Friends.get().add(new Friend(matchedPlayer));
            }
            if (currentTarget != null && currentTarget.getName().getString().equalsIgnoreCase(exactName)) {
                currentTarget = null;
                acquiringTarget = null;
                rememberedLockUuid = null;
                rememberedLockName = "";
                rememberedLastPos = null;
                gazeAccumSec = 0.0;
                gazeGraceSec = 0.0;
                lastTargetId = -1;
                lockedTicks = 0;
                stopCharge();
                releaseNudgeKeys();
            }
            if (sendMutualAck && mc.getNetworkHandler() != null) {
                mc.getNetworkHandler().sendChatCommand("msg " + exactName + " [空战僚机已绑定|FROM:" + myName + "] 双向绿色僚机绑定成功！双方已互相可见状态。");
            }
            pushHudNotice("✦ 双向僚机绑定成功！" + exactName + " 已加入绿色僚机 [F] (" + wingmanWhitelist.get().size() + "/5)");
            if (radarLockSound.get() && mc.getSoundManager() != null) {
                float vol = radarSoundVolume.get().floatValue();
                mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1.45f, vol));
                mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), 1.85f, vol));
            }
        });
    }

    /** Processes incoming chat/whisper messages for mutual two-way Wingman ([F]) consent & binding! */
    private void handleIncomingWingmanChat(String rawMsg) {
        if (rawMsg == null || rawMsg.isEmpty() || mc.player == null) return;
        String clean = rawMsg.replaceAll("§.", "").trim();
        String lowerMsg = clean.toLowerCase(Locale.ROOT);
        String myName = mc.player.getName().getString();
        String myLower = myName.toLowerCase(Locale.ROOT);
        boolean isSelfEcho = clean.startsWith("你") || clean.startsWith("私聊发送") || clean.startsWith("发送给")
            || lowerMsg.contains(myLower + " ->") || lowerMsg.startsWith(myLower + ":") || lowerMsg.startsWith("<" + myLower + ">");
        long now = System.currentTimeMillis();

        // 1) Incoming Wingman invite from another player
        if (clean.contains("[空战僚机申请")) {
            String protoSender = extractProtocolSender(clean);
            if (protoSender != null && protoSender.equalsIgnoreCase(myName)) return; // Our own outgoing echo!
            if (protoSender == null && isSelfEcho) return;
            String sender = (protoSender != null) ? protoSender : findOtherOnlinePlayerInMsg(lowerMsg);
            if (sender != null && !sender.equalsIgnoreCase(myName)) {
                incomingWingmanInvites.put(sender.toLowerCase(Locale.ROOT), now);
            }
            final String senderLbl = (sender != null && !sender.equalsIgnoreCase(myName)) ? sender : "玩家";
            mc.execute(() -> {
                pushHudNotice("✦ 收到 " + senderLbl + " 的僚机申请 · 私聊回复「同意」即可双向绑定!");
                if (radarLockSound.get() && mc.getSoundManager() != null) {
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_CHIME.value(), 1.55f, radarSoundVolume.get().floatValue() * 0.8f));
                }
            });
            return;
        }

        // 2) Incoming mutual bind confirmation ACK -> receiver automatically binds SENDER (never self!) so BOTH see each other's status!
        if (clean.contains("[空战僚机已绑定")) {
            String protoSender = extractProtocolSender(clean);
            if (protoSender != null && protoSender.equalsIgnoreCase(myName)) return; // Our own outgoing echo!
            if (protoSender == null && isSelfEcho) return;
            String senderToBind = protoSender;
            if (senderToBind == null) {
                for (var entry : incomingWingmanInvites.entrySet()) {
                    if (now - entry.getValue() > 90000L) continue;
                    if (lowerMsg.contains(entry.getKey())) {
                        senderToBind = entry.getKey();
                        break;
                    }
                }
                if (senderToBind == null) {
                    senderToBind = findOtherOnlinePlayerInMsg(lowerMsg);
                }
            }
            if (senderToBind != null && !senderToBind.equalsIgnoreCase(myName)) {
                incomingWingmanInvites.remove(senderToBind.toLowerCase(Locale.ROOT));
                bindWingmanOnMainThread(senderToBind, false);
            }
            return;
        }

        // 3) Sender waiting for target's "同意" reply -> bind locally AND send mutual ACK back to target!
        if (pendingWingmanInvites.isEmpty() || isSelfEcho) return;
        boolean isAccept = lowerMsg.contains("同意") || lowerMsg.contains("接受") || lowerMsg.contains("accept")
            || lowerMsg.endsWith(" yes") || lowerMsg.endsWith(":yes") || lowerMsg.endsWith("：yes")
            || lowerMsg.endsWith(" ok") || lowerMsg.endsWith(":ok") || lowerMsg.endsWith("：ok");
        if (!isAccept) return;

        String matchedKey = null;
        for (var entry : pendingWingmanInvites.entrySet()) {
            if (now - entry.getValue() > 60000L) continue;
            if (lowerMsg.contains(entry.getKey())) {
                matchedKey = entry.getKey();
                break;
            }
        }
        if (matchedKey == null) return;
        pendingWingmanInvites.remove(matchedKey);
        String exact = findOtherOnlinePlayerInMsg(lowerMsg);
        bindWingmanOnMainThread(exact != null ? exact : matchedKey, true);
    }

    /** Syncs manual removals in the Right-Shift Wingman Whitelist panel with Meteor's Friends list & enforces max 5 wingmen! */
    private void onWingmanListChanged(List<String> newList) {
        if (newList.size() > MAX_WINGMEN) {
            List<String> trimmed = new ArrayList<>(newList.subList(0, MAX_WINGMEN));
            wingmanWhitelist.set(trimmed);
            return;
        }
        for (String oldName : prevWingmanSnapshot) {
            boolean stillPresent = newList.stream().anyMatch(n -> n.equalsIgnoreCase(oldName));
            if (!stillPresent && Friends.get() != null) {
                Friend f = Friends.get().get(oldName);
                if (f != null) Friends.get().remove(f);
            }
        }
        prevWingmanSnapshot.clear();
        prevWingmanSnapshot.addAll(newList);
    }

    /** Returns true if player is an authorized Green Wingman ([F] Whitelist or Meteor Friend). */
    private boolean isWingman(PlayerEntity p) {
        if (p == null) return false;
        String name = p.getName().getString();
        for (String w : wingmanWhitelist.get()) {
            if (w != null && w.equalsIgnoreCase(name)) return true;
        }
        return ignoreFriends.get() && Friends.get() != null && Friends.get().isFriend(p);
    }

    private boolean isValidEntity(Entity e, boolean forCombatLock) {
        if (!(e instanceof LivingEntity living)) return false;
        if (living == mc.player || !living.isAlive() || living instanceof ArmorStandEntity) return false;

        if (living instanceof PlayerEntity p) {
            if (!targetPlayers.get()) return false;
            if (p.isSpectator() || p.isCreative()) return false;
            if (isWingman(p)) return false;
            return true;
        }

        if (forCombatLock && !lockMobs.get()) return false;

        if (isHostileMob(living)) {
            return targetHostiles.get();
        }
        return targetPassives.get();
    }

    /** Real per-tick displacement (much more reliable than getVelocity() on multiplayer servers). */
    private Vec3d getRealVelocity(LivingEntity target) {
        double vx = target.getX() - target.lastX;
        double vy = target.getY() - target.lastY;
        double vz = target.getZ() - target.lastZ;
        // Clamp only genuine teleports (> 6.3 blocks/tick = 126 m/s); allow fast 2b2t Elytra flyers!
        if (vx * vx + vy * vy + vz * vz > 40.0) {
            return Vec3d.ZERO;
        }
        return new Vec3d(vx, vy, vz);
    }

    /** Returns the held weapon's exact 1.21.11 AttackRangeComponent minRange (e.g. ~2.0 blocks for Spear). */
    private double getSpearMinRange() {
        if (mc.player == null) return 0.0;
        AttackRangeComponent ar = mc.player.getMainHandStack().get(DataComponentTypes.ATTACK_RANGE);
        return (ar != null) ? ar.getEffectiveMinRange(mc.player) : 0.0;
    }

    /** Exact 1.21.11 vanilla KineticWeaponComponent.usageTick damage-condition check (active ticks + look-vector projected speed!). */
    private boolean isSpearKineticReady() {
        if (mc.player == null || !isHoldingSpear() || !mc.player.isUsingItem()) return false;
        KineticWeaponComponent kw = mc.player.getMainHandStack().get(DataComponentTypes.KINETIC_WEAPON);
        if (kw == null) return false;
        int used = mc.player.getItemUseTime();
        int delay = kw.delayTicks();
        if (used < delay) return false;
        int activeTicks = used - delay;
        if (kw.damageConditions().isPresent()) {
            KineticWeaponComponent.Condition cond = kw.damageConditions().get();
            if (activeTicks > cond.maxDurationTicks()) return false;
            if (currentTarget != null && currentTarget.isAlive()) {
                Vec3d look = mc.player.getRotationVector().normalize();
                double myProj = look.dotProduct(getRealVelocity(mc.player)) * 20.0;
                double relProj = Math.max(0.0, getRelativeClosingSpeedBps(currentTarget));
                return cond.isSatisfied(activeTicks, myProj, relProj, 1.0);
            }
            return true;
        }
        return true;
    }

    /** Multi-Point Hitbox Aim: evaluates 3 interior points on the predicted hitbox (biased to lower-mid torso so spear never whiffs over head!). */
    private Vec3d selectBestHitboxPoint(Vec3d eyeOrigin, Box predictedBox, Vec3d targetVel) {
        Box inner = predictedBox.contract(0.06);
        if (inner.getLengthX() <= 0.05 || inner.getLengthY() <= 0.05 || inner.getLengthZ() <= 0.05) {
            inner = predictedBox;
        }
        double h = predictedBox.getLengthY();
        double lowY = predictedBox.minY + h * 0.25;
        double midLowY = predictedBox.minY + h * 0.40;
        double highCapY = predictedBox.minY + h * 0.52;

        Vec3d center = new Vec3d((inner.minX + inner.maxX) * 0.5, midLowY, (inner.minZ + inner.maxZ) * 0.5);
        Vec3d closest = new Vec3d(
            MathHelper.clamp(eyeOrigin.x, inner.minX, inner.maxX),
            MathHelper.clamp(eyeOrigin.y, lowY, highCapY),
            MathHelper.clamp(eyeOrigin.z, inner.minZ, inner.maxZ)
        );
        Vec3d velLeadPt = center;
        if (targetVel.lengthSquared() > 0.01) {
            Vec3d vdir = targetVel.normalize();
            velLeadPt = new Vec3d(
                MathHelper.clamp(center.x + vdir.x * 0.16, inner.minX, inner.maxX),
                MathHelper.clamp(center.y + vdir.y * 0.12, lowY, highCapY),
                MathHelper.clamp(center.z + vdir.z * 0.16, inner.minZ, inner.maxZ)
            );
        }

        Vec3d[] candidates = { center, closest, velLeadPt };
        Vec3d look = mc.player.getRotationVector().normalize();
        Vec3d best = center;
        double bestScore = -1e9;

        for (int i = 0; i < candidates.length; i++) {
            Vec3d pt = candidates[i];
            boolean clear = mc.world.raycast(new RaycastContext(
                eyeOrigin, pt, RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player
            )).getType() == HitResult.Type.MISS;
            Vec3d dir = pt.subtract(eyeOrigin);
            double len = dir.length();
            double align = (len > 1e-4) ? look.dotProduct(dir.multiply(1.0 / len)) : 1.0;
            // Strongly prefer unobstructed points, slight preference for center/closest interior
            double score = (clear ? 10.0 : 0.0) + align * 2.0 + (i == 0 ? 0.25 : (i == 1 ? 0.15 : 0.0));
            if (score > bestScore) {
                bestScore = score;
                best = pt;
            }
        }
        return best;
    }

    /** Exact distance from player's eye position to the closest point on the target's actual hitbox. */
    private double getEyeToHitboxDistance(LivingEntity target) {
        Vec3d eye = mc.player.getEyePos();
        Box box = target.getBoundingBox();
        double cx = MathHelper.clamp(eye.x, box.minX, box.maxX);
        double cy = MathHelper.clamp(eye.y, box.minY, box.maxY);
        double cz = MathHelper.clamp(eye.z, box.minZ, box.maxZ);
        return eye.distanceTo(new Vec3d(cx, cy, cz));
    }

    /** Computes angular deviation (degrees) between player's look vector and the target's center. */
    private double getAngleFromCrosshair(LivingEntity target) {
        Vec3d eye = mc.player.getEyePos();
        Vec3d toTarget = target.getBoundingBox().getCenter().subtract(eye);
        double len = toTarget.length();
        if (len < 1e-4) return 0.0;
        Vec3d dir = toTarget.multiply(1.0 / len);
        Vec3d look = mc.player.getRotationVector().normalize();
        double dot = MathHelper.clamp(look.dotProduct(dir), -1.0, 1.0);
        return Math.toDegrees(Math.acos(dot));
    }

    /** Finds the best on-screen selectable candidate closest to the crosshair within the gaze cone. */
    private LivingEntity findGazeCandidate(double maxDist, double maxConeDeg) {
        if (mc.world == null || mc.player == null) return null;
        LivingEntity best = null;
        double bestAngle = maxConeDeg;
        for (Entity e : mc.world.getEntities()) {
            if (!isValidEntity(e, true)) continue;
            LivingEntity living = (LivingEntity) e;
            if (getEyeToHitboxDistance(living) > maxDist) continue;
            double ang = getAngleFromCrosshair(living);
            if (ang <= bestAngle) {
                bestAngle = ang;
                best = living;
            }
        }
        return best;
    }

    /**
     * 2nd-order kinematic strafe & curve predictor: dP = v * t + 0.5 * a * t^2.
     * Predicts banking Elytra turns AND sharp A/D strafe reversals without overshooting on lag spikes.
     */
    /** Reads real-time server RTT latency and converts to exact one-way S2C ping lead ticks (0.50 * RTT, 0.0 .. 4.0 ticks). */
    private double getServerPingLeadTicks() {
        if (mc.player == null || mc.getNetworkHandler() == null) return 0.0;
        var entry = mc.getNetworkHandler().getPlayerListEntry(mc.player.getUuid());
        if (entry == null) return 0.0;
        int pingMs = MathHelper.clamp(entry.getLatency(), 0, 400);
        return MathHelper.clamp((pingMs * 0.5) / 50.0, 0.0, 4.0);
    }

    private Vec3d predictTargetOffset(LivingEntity target, double leadTicks) {
        Vec3d vel = smoothedEnemyVel.getOrDefault(target.getId(), getRealVelocity(target));
        if (leadTicks <= 0.01) return Vec3d.ZERO;
        boolean isTracked = (prevTargetVelId == target.getId());
        Vec3d acc = isTracked ? targetAccel : Vec3d.ZERO;
        double t = leadTicks + getServerPingLeadTicks();

        // Ghost-Guided Curved Turn + Zig-Zag Damped Evasion Predictor!
        double horizSpd = Math.hypot(vel.x, vel.z);
        if (ghostEvasionPredict.get() && isTracked && horizSpd >= 0.09) {
            double omega = targetYawRateRad;
            double ox, oz;
            if (Math.abs(omega) >= 0.022 && targetZigZagFactor < 0.55) {
                // Smoothly integrate curved Elytra banking / turning arc along Escape Ghost
                int steps = MathHelper.clamp((int) Math.ceil(t * 2.0), 2, 16);
                double dt = t / steps;
                double cvx = vel.x, cvz = vel.z;
                ox = 0.0;
                oz = 0.0;
                double curOmega = omega;
                for (int s = 0; s < steps; s++) {
                    double dAng = curOmega * dt;
                    double cs = Math.cos(dAng), sn = Math.sin(dAng);
                    double nvx = cvx * cs - cvz * sn;
                    double nvz = cvx * sn + cvz * cs;
                    ox += (cvx + nvx) * 0.5 * dt;
                    oz += (cvz + nvz) * 0.5 * dt;
                    cvx = nvx;
                    cvz = nvz;
                    // Gentle angular decay so long-horizon ghosts don't over-curl in circles
                    curOmega *= Math.pow(0.92, dt);
                }
            } else {
                double halfT2 = 0.5 * t * t;
                // Dampen acceleration when A/D zig-zagging so we don't overshoot on a fake-out
                double accScale = 1.0 - 0.70 * targetZigZagFactor;
                ox = vel.x * t + acc.x * halfT2 * accScale;
                oz = vel.z * t + acc.z * halfT2 * accScale;
            }

            // If enemy is rapidly A/D zig-zagging perpendicular to our line of sight, dampen lateral excursion
            if (targetZigZagFactor > 0.20 && mc.player != null) {
                Vec3d los = new Vec3d(target.getX() - mc.player.getX(), 0.0, target.getZ() - mc.player.getZ());
                double losLen = los.length();
                if (losLen > 0.5) {
                    Vec3d losN = los.multiply(1.0 / losLen);
                    Vec3d horizOff = new Vec3d(ox, 0.0, oz);
                    double par = horizOff.dotProduct(losN);
                    Vec3d parVec = losN.multiply(par);
                    Vec3d perpVec = horizOff.subtract(parVec);
                    double damp = 1.0 - 0.52 * targetZigZagFactor;
                    Vec3d finalH = parVec.add(perpVec.multiply(damp));
                    ox = finalH.x;
                    oz = finalH.z;
                }
            }

            double halfT2 = 0.5 * t * t;
            double oy = vel.y * t * 0.85 + acc.y * halfT2 * 0.60;
            Vec3d off = new Vec3d(ox, oy, oz);
            double maxMag = Math.max(0.75, vel.length() * t * 1.40 + 0.35);
            double mag = off.length();
            if (mag > maxMag && mag > 1e-4) {
                off = off.multiply(maxMag / mag);
            }
            return off;
        }

        double halfT2 = 0.5 * t * t;
        double ox = vel.x * t + acc.x * halfT2;
        double oy = vel.y * t * 0.85 + acc.y * halfT2 * 0.65;
        double oz = vel.z * t + acc.z * halfT2;
        Vec3d off = new Vec3d(ox, oy, oz);
        double maxMag = Math.max(0.75, vel.length() * t * 1.45 + 0.35);
        double mag = off.length();
        if (mag > maxMag && mag > 1e-4) {
            off = off.multiply(maxMag / mag);
        }
        return off;
    }

    private Vec3d getLeadAimPos(LivingEntity target, double dist, float tickDelta) {
        double ex = MathHelper.lerp(tickDelta, target.lastX, target.getX());
        double ey = MathHelper.lerp(tickDelta, target.lastY, target.getY());
        double ez = MathHelper.lerp(tickDelta, target.lastZ, target.getZ());
        Box box = target.getBoundingBox().offset(ex - target.getX(), ey - target.getY(), ez - target.getZ());
        Vec3d center = new Vec3d((box.minX + box.maxX) * 0.5, box.minY + box.getLengthY() * 0.40, (box.minZ + box.maxZ) * 0.5);
        Vec3d vel = smoothedEnemyVel.getOrDefault(target.getId(), getRealVelocity(target));
        double targetSpeed = vel.length();
        double accelMag = (prevTargetVelId == target.getId()) ? targetAccel.length() : 0.0;

        // Inside 8.0m Spear impact zone: Ghost-Guided Evasive Intercept using real Time-To-Impact!
        if (dist <= 8.0) {
            if (targetSpeed < 0.07 && accelMag < 0.04) {
                lastGhostInterceptPos = null;
                return selectBestHitboxPoint(mc.player.getEyePos(), box, vel);
            }
            double leadTicks;
            if (ghostEvasionPredict.get() && targetEvadingActive) {
                double closingBpt = Math.max(0.85, getRelativeClosingSpeedBps(target) / 20.0);
                double rawTti = dist / closingBpt;
                leadTicks = MathHelper.clamp(rawTti * 0.92, target.isGliding() ? 1.25 : 1.00, target.isGliding() ? 3.8 : 2.6);
            } else {
                leadTicks = target.isGliding() ? 1.25 : 1.05;
            }
            Vec3d predOff = predictTargetOffset(target, leadTicks);
            Box predBox = box.offset(predOff.x, predOff.y, predOff.z);
            Vec3d bestPt = selectBestHitboxPoint(mc.player.getEyePos(), predBox, vel);
            if (ghostEvasionPredict.get() && targetEvadingActive && predOff.lengthSquared() > 0.04) {
                lastGhostInterceptPos = bestPt;
            } else {
                lastGhostInterceptPos = null;
            }
            return bestPt;
        }

        // Approach / Interception (>8m): true curved Ghost-arc chord interception so our fighter cuts across their evasion!
        double mySpeed = Math.max(0.9, getRealVelocity(mc.player).length());
        double tIntercept = MathHelper.clamp(dist / mySpeed, 1.0, Math.max(1.8, aimLeadTicks.get() + 2.0));
        Vec3d predOff = predictTargetOffset(target, tIntercept * (ghostEvasionPredict.get() && targetEvadingActive ? 0.92 : 0.85));
        Vec3d interceptPt = center.add(predOff);
        if (ghostEvasionPredict.get() && targetEvadingActive && predOff.lengthSquared() > 0.09) {
            lastGhostInterceptPos = interceptPt;
        } else {
            lastGhostInterceptPos = null;
        }
        return interceptPt;
    }

    /** Computes exact 1.21.11 KineticWeapon relative closing speed (m/s) along the player-to-target axis. */
    /** Exact 1.21.11 vanilla KineticWeaponComponent look-vector projected relative speed (blocks/sec):
     *  dot(lookVec, myVel) - dot(lookVec, targetVel). Matches server-side damageConditions 100%!
     */
    private double getRelativeClosingSpeedBps(LivingEntity target) {
        if (mc.player == null || target == null) return 0.0;
        Vec3d look = mc.player.getRotationVector().normalize();
        Vec3d myVel = getRealVelocity(mc.player);
        Vec3d tgtVel = smoothedEnemyVel.getOrDefault(target.getId(), getRealVelocity(target));
        return (look.dotProduct(myVel) - look.dotProduct(tgtVel)) * 20.0;
    }

    /**
     * Stable 3D rotation computation with overhead/underneath anti-spin guard.
     * Uses smooth angular clamping while approaching, and optional instant snap when enemy is inside attack range
     * so high-speed Elytra fly-by hits land on the very first tick.
     */
    private float[] computeStableRotations(Vec3d from, Vec3d to, boolean inAttackRange) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horizDist = Math.hypot(dx, dz);

        // In visible steering mode, always blend from the player's ACTUAL current camera yaw/pitch
        // so manual mouse movement & Space/Shift height control work seamlessly together.
        float baseYaw = silentLock.get() && hasLastLockRot ? lastLockYaw : mc.player.getYaw();
        float basePitch = silentLock.get() && hasLastLockRot ? lastLockPitch : mc.player.getPitch();

        float rawYaw;
        if (horizDist < 0.25) {
            rawYaw = baseYaw;
        } else {
            rawYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        }

        float rawPitch = (float) -Math.toDegrees(Math.atan2(dy, Math.max(horizDist, 0.05)));
        rawPitch = MathHelper.clamp(rawPitch, -80.0f, 80.0f);

        float finalYaw;
        float finalPitch;
        if (silentLock.get() && inAttackRange && instantSnapInRange.get()) {
            finalYaw = rawYaw;
            finalPitch = rawPitch;
        } else if (inAttackRange && instantSnapInRange.get()) {
            // Inside the 8.0m impact / 2.0-4.5m Spear piercing zone: zero-lag dead-center lock!
            finalYaw = rawYaw;
            finalPitch = rawPitch;
        } else {
            float maxStep = maxTurnSpeed.get().floatValue();
            float yawDelta = MathHelper.wrapDegrees(rawYaw - baseYaw);
            float pitchDelta = rawPitch - basePitch;
            finalYaw = baseYaw + MathHelper.clamp(yawDelta, -maxStep, maxStep);
            finalPitch = MathHelper.clamp(basePitch + MathHelper.clamp(pitchDelta, -maxStep, maxStep), -80.0f, 80.0f);
        }

        lastLockYaw = finalYaw;
        lastLockPitch = finalPitch;
        hasLastLockRot = true;
        return new float[] { finalYaw, finalPitch };
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) {
            stopCharge();
            releaseNudgeKeys();
            releaseFighterHeightKeys();
            releaseAutopilotKeys();
            autopilotActive = false;
            autopilotCruiseSpeedRestored = false;
            if (voidDrivingClimb && mc.options != null) {
                mc.options.jumpKey.setPressed(false);
                voidDrivingClimb = false;
            }
            if (obstacleDrivingClimb && mc.options != null) {
                mc.options.jumpKey.setPressed(false);
                obstacleDrivingClimb = false;
            }
            voidPullUpActive = false;
            obstacleEvading = false;
            obstacleRecovering = false;
            obstacleClearTicks = 0;
            currentTarget = null;
            acquiringTarget = null;
            rememberedLockUuid = null;
            rememberedLastPos = null;
            lockedTicks = 0;
            lastTargetId = -1;
            prevTargetVelId = -1;
            targetEvadingActive = false;
            lastGhostInterceptPos = null;
            wasGlidingInFighter = false;
            fighterHeightDir = 0;
            passBreakTicks = 0;
            closeOrbitTicks = 0;
            pendingSpearRejoust = false;
            spearResetDoneForPass = false;
            prevSelfHurtTime = 0;
            prevSelfTotalHp = -1.0f;
            prevSelfHealth = -1.0f;
            hasPrevYaw = false;
            hasPrevTickVy = false;
            totemPops.clear();
            trackedEntityHp.clear();
            trackedEntityHurt.clear();
            smoothedEnemyVel.clear();
            damagePopups.clear();
            lastHitMarkerMs = 0L;
            lastHitMarkerDmg = 0.0f;
            lastSpearContactMs = 0L;
            lastSpearContactId = -1;
            wingtipLeftTrail.clear();
            wingtipRightTrail.clear();
            return;
        }

        if (postReleaseDelay > 0) postReleaseDelay--;

        // Sync active target-lock & relative-only anti-step-over precision cap (39 m/s ONLY on static or >44 m/s head-on passes!)
        if (Modules.get() != null) {
            AirCombatElytraFly acef = Modules.get().get(AirCombatElytraFly.class);
            if (acef != null) {
                boolean lockedNow = mc.player.isGliding() && autoLockThrust.get() && currentTarget != null && currentTarget.isAlive();
                acef.setPursuitLocked(lockedNow);
                boolean inPrecisionZone = false;
                if (lockedNow && passBreakTicks == 0 && isHoldingSpear() && mc.player.isUsingItem() && getEyeToHitboxDistance(currentTarget) <= 12.0) {
                    double tgtSpdBps = smoothedEnemyVel.getOrDefault(currentTarget.getId(), getRealVelocity(currentTarget)).length() * 20.0;
                    double relBps = getRelativeClosingSpeedBps(currentTarget);
                    // Only cap speed when target is static/slow (<8 m/s) or head-on closing (>44 m/s); keep FULL speed when tail-chasing!
                    inPrecisionZone = (tgtSpdBps < 8.0 || relBps > 44.0);
                }
                acef.setImpactPrecisionSlowdown(inPrecisionZone);
            }
        }

        // Dedicated hotkey (default Z) to toggle Fire-Control Radar ON/OFF — FLIGHT ONLY!
        if (mc.currentScreen == null && mc.player.isGliding() && radarToggleKey.get().isSet()) {
            boolean radarDown = radarToggleKey.get().isPressed();
            if (radarDown && !radarToggleWasDown) {
                radarToggleWasDown = true;
                boolean next = !autoLockThrust.get();
                autoLockThrust.set(next);
                if (!next) {
                    currentTarget = null;
                    acquiringTarget = null;
                    rememberedLockUuid = null;
                    rememberedLockName = "";
                    rememberedLastPos = null;
                    gazeAccumSec = 0.0;
                    gazeGraceSec = 0.0;
                    passBreakTicks = 0;
                    closeOrbitTicks = 0;
                    stopCharge();
                    releaseNudgeKeys();
                    weaponsHotBootStartMs = 0L;
                    weaponsCoolStartMs = System.currentTimeMillis();
                    pushHudNotice("火控雷达已关闭 · 回退巡航模式 [按Z开启]");
                    if (radarLockSound.get()) {
                        float vol = radarSoundVolume.get().floatValue();
                        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_CHIME.value(), 1.08f, vol * 0.80f));
                        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 0.82f, vol * 0.70f));
                    }
                } else {
                    lockPaused = false;
                    weaponsCoolStartMs = 0L;
                    weaponsHotBootStartMs = System.currentTimeMillis();
                    pushHudNotice("敌方锁定模式开启 · WEAPONS HOT [Z关闭]");
                    if (radarLockSound.get()) {
                        float vol = radarSoundVolume.get().floatValue();
                        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_CHIME.value(), 1.35f, vol * 0.85f));
                        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 1.75f, vol * 0.75f));
                    }
                }
            } else if (!radarDown) {
                radarToggleWasDown = false;
            }
        } else {
            radarToggleWasDown = false;
        }

        // Dedicated hotkey (default M) to toggle Auto-Pilot (Forward Cruise OR Locked Target Tail-Pursuit) — FLIGHT ONLY!
        if (mc.currentScreen == null && mc.player.isGliding() && autopilotKey.get().isSet()) {
            boolean apDown = autopilotKey.get().isPressed();
            if (apDown && !autopilotKeyWasDown) {
                autopilotKeyWasDown = true;
                autopilotActive = !autopilotActive;
                if (autopilotActive) {
                    autopilotCruiseYaw = mc.player.getYaw();
                    autopilotCruiseAlt = mc.player.getY();
                    String rawAp = autopilotKey.get().isSet() ? autopilotKey.get().toString() : "·";
                    String apLbl = (rawAp.equalsIgnoreCase("GRAVE_ACCENT") || rawAp.equals("`") || rawAp.equals("~")) ? "·" : rawAp;
                    if (currentTarget != null && currentTarget.isAlive()) {
                        pushHudNotice("自动驾驶: 尾随追踪 " + currentTarget.getName().getString() + " [" + apLbl + "关闭]");
                    } else {
                        pushHudNotice(String.format(Locale.ROOT, "自动驾驶: 定高巡航 Y=%d [%s/S关闭]", (int) Math.round(autopilotCruiseAlt), apLbl));
                    }
                    if (radarLockSound.get()) {
                        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), 1.65f, radarSoundVolume.get().floatValue() * 0.7f));
                    }
                } else {
                    releaseAutopilotKeys();
                    releaseFighterHeightKeys();
                    restoreBetterElytraSpeed();
                    pushHudNotice("自动驾驶已关闭");
                }
            } else if (!apDown) {
                autopilotKeyWasDown = false;
            }
        } else {
            autopilotKeyWasDown = false;
        }

        // Pressing S (Back) manually or landing on ground/water immediately disengages Auto-Pilot safely!
        if (autopilotActive && (mc.player.isOnGround() || mc.player.isTouchingWater() || (mc.currentScreen == null && Input.isPressed(mc.options.backKey)))) {
            autopilotActive = false;
            releaseAutopilotKeys();
            releaseFighterHeightKeys();
            restoreBetterElytraSpeed();
            pushHudNotice("自动驾驶已自动解除");
        }

        // Dedicated hotkey (default B) to toggle Forward Obstacle Avoidance ON/OFF — FLIGHT ONLY!
        if (mc.currentScreen == null && mc.player.isGliding() && obstacleToggleKey.get().isSet()) {
            boolean obDown = obstacleToggleKey.get().isPressed();
            if (obDown && !obstacleToggleWasDown) {
                obstacleToggleWasDown = true;
                boolean next = !obstacleAvoidance.get();
                obstacleAvoidance.set(next);
                if (!next) {
                    obstacleHitPos = null;
                    obstacleHitDist = 0.0;
                    obstacleAvoidHint = "";
                    obstacleEvading = false;
                    obstacleRecovering = false;
                    obstacleClearTicks = 0;
                    if (obstacleDrivingClimb && mc.options != null) {
                        mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
                        obstacleDrivingClimb = false;
                    }
                    pushHudNotice("自动避障已关闭 · 方便降落 [B开启]");
                } else {
                    pushHudNotice("自动避障已开启 [B关闭]");
                }
            } else if (!obDown) {
                obstacleToggleWasDown = false;
            }
        } else {
            obstacleToggleWasDown = false;
        }

        // Long-press C for 5.0 seconds while locked onto a player to send a two-way Wingman [F] invite (1-min per-target cooldown)!
        if (mc.currentScreen == null && currentTarget instanceof PlayerEntity lockedP && lockedP.isAlive()
            && wingmanAddKey.get().isSet() && wingmanAddKey.get().isPressed()) {
            if (wingmanHoldTargetId != lockedP.getId()) {
                wingmanHoldTargetId = lockedP.getId();
                wingmanHoldSec = 0.0;
            }
            wingmanHoldSec += 0.05;
            long nowWm = System.currentTimeMillis();
            if (radarLockSound.get() && wingmanHoldSec < 5.0 && nowWm - lastWingmanBeepMs >= 500L) {
                lastWingmanBeepMs = nowWm;
                float pct = (float) MathHelper.clamp(wingmanHoldSec / 5.0, 0.0, 1.0);
                mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_CHIME.value(), 1.0f + 0.75f * pct, radarSoundVolume.get().floatValue() * 0.65f));
            }
            if (wingmanHoldSec >= 5.0) {
                String pName = lockedP.getName().getString();
                String lowerName = pName.toLowerCase(Locale.ROOT);
                wingmanHoldSec = 0.0;
                wingmanHoldTargetId = -1;

                List<String> curList = new ArrayList<>(wingmanWhitelist.get());
                boolean alreadyIn = curList.stream().anyMatch(n -> n.equalsIgnoreCase(pName));
                long lastInviteMs = wingmanInviteCooldownMs.getOrDefault(lowerName, 0L);
                long cdRemMs = 60000L - (nowWm - lastInviteMs);

                if (alreadyIn) {
                    pushHudNotice("✦ " + pName + " 已经是你的绿色僚机 [F]");
                } else if (curList.size() >= MAX_WINGMEN) {
                    pushHudNotice("⚠ 僚机白名单已满 (5/5) · 请在右Shift面板移除后再申请");
                } else if (lastInviteMs > 0L && cdRemMs > 0L) {
                    int remSec = (int) Math.ceil(cdRemMs / 1000.0);
                    pushHudNotice("⚠ 申请冷却中: 还需 " + remSec + "s 才能再次向 " + pName + " 发起申请");
                } else {
                    wingmanInviteCooldownMs.put(lowerName, nowWm);
                    pendingWingmanInvites.put(lowerName, nowWm);
                    if (mc.getNetworkHandler() != null) {
                        mc.getNetworkHandler().sendChatCommand("msg " + pName + " [空战僚机申请|FROM:" + mc.player.getName().getString() + "] 我想将你绑定为绿色僚机，私聊回复「同意」即可确认绑定(60秒内有效)，不同意请无视。");
                    }
                    pushHudNotice("✦ 已向 " + pName + " 发送僚机申请 · 等待对方回复「同意」(60s内有效)");
                    if (radarLockSound.get()) {
                        float vol = radarSoundVolume.get().floatValue();
                        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_CHIME.value(), 1.65f, vol));
                    }
                }
            }
        } else {
            wingmanHoldSec = 0.0;
            wingmanHoldTargetId = -1;
        }

        // Dedicated hotkey (default N) to toggle 3D Air Escape Ghost Silhouettes ON/OFF — FLIGHT ONLY!
        if (mc.currentScreen == null && mc.player.isGliding() && ghostToggleKey.get().isSet()) {
            boolean ghostDown = ghostToggleKey.get().isPressed();
            if (ghostDown && !ghostToggleWasDown) {
                ghostToggleWasDown = true;
                boolean next = !airEscapeGhost.get();
                airEscapeGhost.set(next);
                pushHudNotice(next ? "对空3D虚影已开启 [按N关闭]" : "对空3D虚影已关闭 [按N开启]");
            } else if (!ghostDown) {
                ghostToggleWasDown = false;
            }
        } else {
            ghostToggleWasDown = false;
        }

        // Dedicated hotkey (default X) to immediately cancel current target tracking — FLIGHT ONLY!
        if (mc.currentScreen == null && mc.player.isGliding() && cancelLockKey.get().isSet()) {
            boolean cancelDown = cancelLockKey.get().isPressed();
            if (cancelDown && !cancelKeyWasDown) {
                cancelKeyWasDown = true;
                if (currentTarget != null || acquiringTarget != null || rememberedLockUuid != null) {
                    currentTarget = null;
                    acquiringTarget = null;
                    rememberedLockUuid = null;
                    rememberedLockName = "";
                    rememberedLastPos = null;
                    gazeAccumSec = 0.0;
                    gazeGraceSec = 0.0;
                    stopCharge();
                    releaseNudgeKeys();
                    pushHudNotice("已取消火控追踪");
                }
            } else if (!cancelDown) {
                cancelKeyWasDown = false;
            }
        } else {
            cancelKeyWasDown = false;
        }

        // Middle mouse button clears current lock / toggles lock pause cleanly — FLIGHT ONLY!
        if (middleClickToggleLock.get() && mc.currentScreen == null && mc.player.isGliding()) {
            boolean midDown = Input.isButtonPressed(GLFW.GLFW_MOUSE_BUTTON_MIDDLE);
            if (midDown && !middleMouseWasDown) {
                middleMouseWasDown = true;
                if (currentTarget != null || rememberedLockUuid != null) {
                    currentTarget = null;
                    acquiringTarget = null;
                    rememberedLockUuid = null;
                    rememberedLockName = "";
                    rememberedLastPos = null;
                    gazeAccumSec = 0.0;
                    stopCharge();
                    releaseNudgeKeys();
                    pushHudNotice("已解除当前锁定");
                } else {
                    lockPaused = !lockPaused;
                    if (lockPaused) {
                        acquiringTarget = null;
                        gazeAccumSec = 0.0;
                        stopCharge();
                        releaseNudgeKeys();
                        pushHudNotice("雷达索敌已暂停");
                    } else {
                        pushHudNotice("雷达索敌已恢复");
                    }
                }
            } else if (!midDown) {
                middleMouseWasDown = false;
            }
        } else {
            middleMouseWasDown = false;
        }

        // Detect ANY fresh self-damage (hurtTime spike, real health drop, or absorption drop during hit) -> trigger Iron-Man Red Honeycomb Rim!
        int curMyHurt = mc.player.hurtTime;
        float curMyHealth = mc.player.getHealth();
        float curMyTotalHp = curMyHealth + mc.player.getAbsorptionAmount();
        boolean hurtSpiked = curMyHurt > prevSelfHurtTime && curMyHurt >= 4;
        boolean realHealthDropped = prevSelfHealth >= 0.0f && curMyHealth < prevSelfHealth - 0.1f;
        boolean absorbHitDropped = curMyHurt > 0 && prevSelfTotalHp >= 0.0f && curMyTotalHp < prevSelfTotalHp - 0.1f;
        if (hurtSpiked || realHealthDropped || absorbHitDropped) {
            selfHitHoneycombStartMs = System.currentTimeMillis();
        }
        prevSelfHurtTime = curMyHurt;
        prevSelfHealth = curMyHealth;
        prevSelfTotalHp = curMyTotalHp;

        // Monitor Wingmen for low HP (< 8.0♥) -> trigger Wingman SOS Alert!
        if (!wingmanWhitelist.get().isEmpty()) {
            long nowSosMs = System.currentTimeMillis();
            for (PlayerEntity wp : mc.world.getPlayers()) {
                if (wp == mc.player || !wp.isAlive() || !isWingman(wp)) continue;
                float whp = wp.getHealth() + wp.getAbsorptionAmount();
                if (whp < 8.0f) {
                    long lastCd = wingmanSosCooldown.getOrDefault(wp.getUuid(), 0L);
                    if (nowSosMs - lastCd >= 6000L) {
                        wingmanSosCooldown.put(wp.getUuid(), nowSosMs);
                        wingmanSosName = wp.getName().getString();
                        wingmanSosUuid = wp.getUuid();
                        wingmanSosReason = String.format(Locale.ROOT, "%.0f♥", whp);
                        wingmanSosTimeMs = nowSosMs;
                        pushHudNotice("⚠ 僚机遇险: " + wingmanSosName + " (" + wingmanSosReason + ")");
                        if (radarLockSound.get()) {
                            float vol = radarSoundVolume.get().floatValue();
                            mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), 1.55f, vol));
                            mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 1.85f, vol * 0.85f));
                        }
                    }
                }
            }
        }

        // Update smoothed 3D airspeed & vertical climb/dive rate (blocks per second) for aircraft HUD
        double vx = mc.player.getX() - mc.player.lastX;
        double vy = mc.player.getY() - mc.player.lastY;
        double vz = mc.player.getZ() - mc.player.lastZ;
        double instBps = Math.sqrt(vx * vx + vy * vy + vz * vz) * 20.0;
        smoothedSpeedBps = MathHelper.lerp(0.25, smoothedSpeedBps, instBps);
        smoothedVertBps = MathHelper.lerp(0.25, smoothedVertBps, vy * 20.0);

        // Compute realistic Fighter-Jet bank/roll angle & dynamic G-Force load from yaw turn rate + vertical pull-up!
        float curYawNow = mc.player.getYaw();
        float yawRate = hasPrevYaw ? MathHelper.wrapDegrees(curYawNow - prevPlayerYaw) : 0.0f;
        if (hasPrevYaw) {
            double targetRoll = mc.player.isGliding()
                ? MathHelper.clamp(yawRate * 3.2, -45.0, 45.0)
                : MathHelper.clamp(yawRate * 1.4, -20.0, 20.0);
            smoothedRollDeg = MathHelper.lerp(0.22, smoothedRollDeg, targetRoll);
        }
        if (mc.player.isGliding()) {
            double turnG = smoothedSpeedBps * Math.toRadians(Math.abs(yawRate) * 20.0) / 9.81;
            double vertG = hasPrevTickVy ? ((vy - prevTickVy) * 400.0 / 9.81) : 0.0;
            double targetG = MathHelper.clamp(1.0 + Math.hypot(turnG * 0.48, Math.max(-2.0, vertG * 0.38)), 0.2, 9.5);
            smoothedGForce = MathHelper.lerp(0.22, smoothedGForce, targetG);
        } else {
            smoothedGForce = MathHelper.lerp(0.25, smoothedGForce, 1.0);
        }
        prevTickVy = vy;
        hasPrevTickVy = true;
        prevPlayerYaw = curYawNow;
        hasPrevYaw = true;

        // Vanilla-Visible Fighter-Jet Afterburner Exhaust (disabled automatically whenever Pursuit Firework Boost is enabled!)
        if (vanillaJetExhaust.get() && !pursuitFireworkBoost.get() && mc.currentScreen == null
            && mc.player.isGliding() && smoothedSpeedBps >= 18.0 && !mc.player.isUsingItem() && !pendingSpearRejoust) {
            long nowMs = System.currentTimeMillis();
            if (nowMs - lastJetExhaustMs >= (long) (jetExhaustInterval.get() * 1000.0)) {
                int safeRocketSlot = findSafeHotbarRocket();
                if (safeRocketSlot == -2) {
                    mc.interactionManager.interactItem(mc.player, Hand.OFF_HAND);
                    lastJetExhaustMs = nowMs;
                } else if (safeRocketSlot >= 0) {
                    InvUtils.swap(safeRocketSlot, true);
                    mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                    InvUtils.swapBack();
                    lastJetExhaustMs = nowMs;
                }
            }
        }

        // Trigger Iron-Man Honeycomb Boot-Up ONLY after being solidly grounded (>=10 ticks = 0.5s) and taking off fresh!
        // Trigger seamless Touchdown Hold (0..220ms) -> Visor-Collapse Shutdown (220..1120ms) + full chained-system shutdown!
        boolean glidingNow = mc.player.isGliding();
        if (!glidingNow) {
            if (landingShutdownArmed && takeoffBootAnim.get()) {
                landingShutdownArmed = false;
                landingShutdownSoundPlayed = false;
                landingShutdownStartMs = System.currentTimeMillis();
            }
            if (landingShutdownStartMs > 0L && !landingShutdownSoundPlayed
                && (System.currentTimeMillis() - landingShutdownStartMs) >= 220L) {
                landingShutdownSoundPlayed = true;
                shutdownChainedFlightSystemsOnExit();
                if (radarLockSound.get()) {
                    float vol = radarSoundVolume.get().floatValue() * 0.55f;
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_PLING.value(), 0.88f, vol));
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BASS.value(), 0.65f, vol * 0.85f));
                }
            }
            if (mc.player.isOnGround() || mc.player.isTouchingWater()) {
                if (groundedTicksForBoot < 20) groundedTicksForBoot++;
                if (groundedTicksForBoot == 4) {
                    shutdownChainedFlightSystemsOnExit();
                }
                if (groundedTicksForBoot >= 10) {
                    readyForBootAnim = true;
                }
            }
        } else {
            if (!wasGlidingForBoot && rememberedLockUuid != null) {
                // Refresh 60s quick re-lock window upon fresh takeoff so locked target before landing re-locks instantly!
                rememberedLockLostMs = System.currentTimeMillis();
            }
            groundedTicksForBoot = 0;
            landingShutdownArmed = true;
            landingShutdownSoundPlayed = false;
            landingShutdownStartMs = 0L;
            if (takeoffBootAnim.get() && readyForBootAnim) {
                readyForBootAnim = false;
                takeoffBootStartMs = System.currentTimeMillis();
                if (radarLockSound.get()) {
                    float vol = radarSoundVolume.get().floatValue() * 0.55f;
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 0.95f, vol));
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), 1.45f, vol * 0.75f));
                }
            }
        }
        wasGlidingForBoot = glidingNow;

        // Forward 3D Mountain / Pillar Obstacle Avoidance (cooperative: player can always steer manually!)
        updateForwardObstacleAvoidance();

        // End / Overworld Void-Floor Auto Pull-Up Protection (prevents accidental void death in dogfights!)
        updateVoidFloorPullUp();

        // Clean Dual Elytra Wingtip Glide Lines (>=8 m/s while gliding, one crisp line per wingtip!)
        if (showSpeedLines.get() && mc.player.isGliding() && smoothedSpeedBps >= 8.0) {
            Vec3d vel3 = getRealVelocity(mc.player);
            Vec3d fwd = (vel3.lengthSquared() > 0.01) ? vel3.normalize() : mc.player.getRotationVector().normalize();
            Vec3d worldUp = Math.abs(fwd.y) > 0.92 ? new Vec3d(1.0, 0.0, 0.0) : new Vec3d(0.0, 1.0, 0.0);
            Vec3d rightV = fwd.crossProduct(worldUp).normalize();
            Vec3d basePt = new Vec3d(mc.player.getX(), mc.player.getY() + 0.34, mc.player.getZ()).subtract(fwd.multiply(0.32));
            wingtipLeftTrail.addLast(basePt.subtract(rightV.multiply(0.62)));
            wingtipRightTrail.addLast(basePt.add(rightV.multiply(0.62)));
            while (wingtipLeftTrail.size() > 24) wingtipLeftTrail.removeFirst();
            while (wingtipRightTrail.size() > 24) wingtipRightTrail.removeFirst();
        } else {
            if (!wingtipLeftTrail.isEmpty()) {
                wingtipLeftTrail.removeFirst();
                if (!wingtipLeftTrail.isEmpty()) wingtipLeftTrail.removeFirst();
            }
            if (!wingtipRightTrail.isEmpty()) {
                wingtipRightTrail.removeFirst();
                if (!wingtipRightTrail.isEmpty()) wingtipRightTrail.removeFirst();
            }
        }

        // Press '0' (top row, numpad 0, or custom fighterModeKey) to quickly toggle Fighter-Jet Mode ON/OFF — FLIGHT ONLY!
        if (mc.currentScreen == null && mc.player.isGliding()) {
            boolean zeroDown = (fighterModeKey.get().isSet() && fighterModeKey.get().isPressed())
                || Input.isKeyPressed(GLFW.GLFW_KEY_0)
                || Input.isKeyPressed(GLFW.GLFW_KEY_KP_0);
            if (zeroDown && !zeroKeyWasDown) {
                zeroKeyWasDown = true;
                boolean next = !wAngleFlight.get();
                wAngleFlight.set(next);
                wFlightCancelled = false;
                pushHudNotice(next ? "战机模式已开启 (W沿视角升降)" : "战机模式已关闭 (无烟滑翔)");
            } else if (!zeroDown) {
                zeroKeyWasDown = false;
            }
        } else {
            zeroKeyWasDown = false;
        }

        // Sync Fighter-Jet Afterburner (Speed Acceleration) to WaveXin BetterElytraFly cleanly (paused while Auto-Pilot paces speed)
        if (!autopilotActive && fighterAfterburner.get() && (!afterburnerSynced || (mc.player.age % 40 == 0))) {
            syncBetterElytraAfterburner();
        }

        // Auto-Pilot Execution (M key):
        // - Locked Target -> holds W, matches altitude, and dynamically paces speed to stay smoothly behind target!
        // - No Target     -> holds W, holds cruise heading & altitude hands-free!
        if (autopilotActive && !voidPullUpActive && mc.currentScreen == null && mc.player.isGliding()) {
            mc.options.forwardKey.setPressed(true);
            autopilotDrivingForward = true;

            boolean physJump = Input.isPressed(mc.options.jumpKey);
            boolean physSneak = Input.isPressed(mc.options.sneakKey);
            if (currentTarget != null && currentTarget.isAlive()) {
                // Tail-Pursuit Pacing Mode: stay smoothly behind locked target!
                double distToT = getEyeToHitboxDistance(currentTarget);
                double targetSpdBpt = Math.max(0.65, getRealVelocity(currentTarget).length());
                double desiredGap = autopilotFollowDist.get();
                double desiredSpd;
                if (distToT > desiredGap + 8.0) {
                    desiredSpd = afterburnerMaxSpeed.get(); // Full afterburner catch-up
                } else if (distToT > desiredGap) {
                    desiredSpd = targetSpdBpt + (distToT - desiredGap) * 0.14;
                } else {
                    desiredSpd = Math.max(0.60, targetSpdBpt * (0.75 + 0.25 * (distToT / Math.max(1.0, desiredGap))));
                }
                syncAutopilotPacingSpeed(desiredSpd);

                if (physJump || physSneak) {
                    fighterHeightDir = 0;
                    releaseFighterHeightKeys();
                } else {
                    Box tb = currentTarget.getBoundingBox();
                    double targetNextY = tb.minY + tb.getLengthY() * 0.38 + getRealVelocity(currentTarget).y;
                    double dyToT = targetNextY - mc.player.getEyePos().y;
                    if (fighterHeightDir == 1) {
                        if (dyToT < 0.18) fighterHeightDir = 0;
                    } else if (fighterHeightDir == -1) {
                        if (dyToT > -0.18) fighterHeightDir = 0;
                    } else {
                        if (dyToT > 0.58) fighterHeightDir = 1;
                        else if (dyToT < -0.58) fighterHeightDir = -1;
                    }
                    if (fighterHeightDir == 1) {
                        mc.options.jumpKey.setPressed(true);
                        mc.options.sneakKey.setPressed(false);
                        fighterDrivingHeight = true;
                    } else if (fighterHeightDir == -1) {
                        mc.options.sneakKey.setPressed(true);
                        mc.options.jumpKey.setPressed(false);
                        fighterDrivingHeight = true;
                    } else {
                        releaseFighterHeightKeys();
                    }
                }
                autopilotCruiseSpeedRestored = false;
            } else {
                // Hands-Free Forward Cruise Mode: lock heading (yielding to Obstacle Avoidance!) & hold altitude!
                if (!obstacleEvading && !obstacleRecovering) {
                    mc.player.setYaw(autopilotCruiseYaw);
                }
                if (!autopilotCruiseSpeedRestored) {
                    restoreBetterElytraSpeed();
                    autopilotCruiseSpeedRestored = true;
                }
                if (obstacleDrivingClimb) {
                    fighterHeightDir = 0;
                } else if (physJump || physSneak) {
                    autopilotCruiseAlt = mc.player.getY(); // Manual Space/Shift updates cruise altitude!
                    fighterHeightDir = 0;
                    releaseFighterHeightKeys();
                } else {
                    double dyAlt = autopilotCruiseAlt - mc.player.getY();
                    if (fighterHeightDir == 1) {
                        if (dyAlt < 0.40) fighterHeightDir = 0;
                    } else if (fighterHeightDir == -1) {
                        if (dyAlt > -0.40) fighterHeightDir = 0;
                    } else {
                        if (dyAlt > 1.40) fighterHeightDir = 1;
                        else if (dyAlt < -1.40) fighterHeightDir = -1;
                    }
                    if (fighterHeightDir == 1) {
                        mc.options.jumpKey.setPressed(true);
                        mc.options.sneakKey.setPressed(false);
                        fighterDrivingHeight = true;
                    } else if (fighterHeightDir == -1) {
                        mc.options.sneakKey.setPressed(true);
                        mc.options.jumpKey.setPressed(false);
                        fighterDrivingHeight = true;
                    } else {
                        releaseFighterHeightKeys();
                    }
                }
            }
        } else {
            releaseAutopilotKeys();
        }

        // Fighter-Jet Mode (toggled with 0): cooperates 100% with WaveXin BetterElytraFly!
        // CRITICAL 1.21.11 FIX:
        // In Minecraft 1.21.2+, a rising edge (false -> true) on jumpKey while gliding cancels Elytra flight!
        // 1) Use Schmitt-trigger hysteresis so jumpKey NEVER chatters ON/OFF around the threshold.
        // 2) If Elytra glide ever drops unexpectedly mid-air while Fighter Mode is driving height, immediately recast glide!
        if (elytraRecastCooldown > 0) elytraRecastCooldown--;
        if (mc.player.isOnGround() || mc.player.isTouchingWater()) {
            wasGlidingInFighter = false;
        } else if (wAngleFlight.get() && mc.player.isGliding()) {
            wasGlidingInFighter = true;
        } else if (wAngleFlight.get() && wasGlidingInFighter && !mc.player.isGliding() && elytraRecastCooldown == 0 && mc.getNetworkHandler() != null) {
            ItemStack chestElytra = mc.player.getEquippedStack(EquipmentSlot.CHEST);
            if (chestElytra.isOf(Items.ELYTRA) && chestElytra.getMaxDamage() - chestElytra.getDamage() > 1) {
                releaseFighterHeightKeys();
                mc.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(mc.player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
                mc.player.startGliding();
                elytraRecastCooldown = 5;
            }
        }

        if (!autopilotActive && !voidPullUpActive && wAngleFlight.get() && !wFlightCancelled && mc.currentScreen == null && mc.player.isGliding() && Input.isPressed(mc.options.forwardKey)) {
            boolean physJump = Input.isPressed(mc.options.jumpKey);
            boolean physSneak = Input.isPressed(mc.options.sneakKey);
            if (physJump || physSneak) {
                fighterHeightDir = 0;
                releaseFighterHeightKeys();
            } else if (passBreakTicks == 0 && currentTarget != null && currentTarget.isAlive()) {
                // Air-Chase Altitude Lock aligned to lower-mid torso (0.38*H) with tight Schmitt-trigger hysteresis
                Vec3d tVel = getRealVelocity(currentTarget);
                Box tb = currentTarget.getBoundingBox();
                double targetNextY = tb.minY + tb.getLengthY() * 0.38 + tVel.y * 1.0;
                double dyToTarget = targetNextY - mc.player.getEyePos().y;
                if (fighterHeightDir == 1) {
                    if (dyToTarget < 0.18) fighterHeightDir = 0;
                } else if (fighterHeightDir == -1) {
                    if (dyToTarget > -0.18) fighterHeightDir = 0;
                } else {
                    if (dyToTarget > 0.55) fighterHeightDir = 1;
                    else if (dyToTarget < -0.55) fighterHeightDir = -1;
                }

                if (fighterHeightDir == 1) {
                    mc.options.jumpKey.setPressed(true);
                    mc.options.sneakKey.setPressed(false);
                    fighterDrivingHeight = true;
                } else if (fighterHeightDir == -1) {
                    mc.options.sneakKey.setPressed(true);
                    mc.options.jumpKey.setPressed(false);
                    fighterDrivingHeight = true;
                } else {
                    releaseFighterHeightKeys();
                }
            } else {
                double nosePitch = -mc.player.getPitch(); // +deg = looking up, -deg = looking down
                if (fighterHeightDir == 1) {
                    if (nosePitch < 7.0) fighterHeightDir = 0;
                } else if (fighterHeightDir == -1) {
                    if (nosePitch > -7.0) fighterHeightDir = 0;
                } else {
                    if (nosePitch > 14.0) fighterHeightDir = 1;
                    else if (nosePitch < -14.0) fighterHeightDir = -1;
                }

                if (fighterHeightDir == 1) {
                    mc.options.jumpKey.setPressed(true);
                    mc.options.sneakKey.setPressed(false);
                    fighterDrivingHeight = true;
                } else if (fighterHeightDir == -1) {
                    mc.options.sneakKey.setPressed(true);
                    mc.options.jumpKey.setPressed(false);
                    fighterDrivingHeight = true;
                } else {
                    releaseFighterHeightKeys();
                }
            }
        } else if (!autopilotActive) {
            fighterHeightDir = 0;
            releaseFighterHeightKeys();
        }
        smoothVertVel = 0.0;

        // Overhauled 1.21.11 Spear Kinetic Window Pipeline:
        // 1) Immediately resets spear charge once upon separating past 6m after a pass (prevents stale knockback-only windows!)
        // 2) Pre-refreshes before impact if the current damageConditions window has expired or will expire before TTI arrives!
        if (passBreakTicks == 0) {
            spearResetDoneForPass = false;
        }
        if (pendingSpearRejoust) {
            pendingSpearRejoust = false;
            if (mc.currentScreen == null && isHoldingSpear() && Input.isPressed(mc.options.useKey) && !mc.player.isUsingItem()) {
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            }
        } else if (mc.currentScreen == null && isHoldingSpear() && mc.player.isUsingItem() && Input.isPressed(mc.options.useKey)) {
            KineticWeaponComponent kw = mc.player.getMainHandStack().get(DataComponentTypes.KINETIC_WEAPON);
            if (kw != null) {
                int delay = kw.delayTicks();
                int maxDur = kw.damageConditions().map(KineticWeaponComponent.Condition::maxDurationTicks).orElse(60);
                int expireTick = delay + maxDur;
                int used = mc.player.getItemUseTime();
                double distToLock = (currentTarget != null && currentTarget.isAlive()) ? getEyeToHitboxDistance(currentTarget) : 99.0;
                double closingBps = (currentTarget != null && currentTarget.isAlive()) ? Math.max(8.0, getRelativeClosingSpeedBps(currentTarget)) : 20.0;
                double ttiTicks = MathHelper.clamp((distToLock - 3.0) / (closingBps / 20.0), 0.0, 30.0);

                // Ping-Safe Close-Range Combo Window Reset (NEVER resets inside <18m while approaching so delayTicks never causes 0-dmg pokes!):
                // 1) Window already expired -> reset immediately at ANY distance (never get stuck dealing 0-dmg knockback!)
                boolean expiredReset = used >= expireTick - 2;
                // 2) Enemy is currently in confirmed i-frames (hurtTime >= 7) and our window is running low -> reset during i-frames!
                boolean iframeSyncReset = currentTarget != null && currentTarget.isAlive()
                    && currentTarget.hurtTime >= 7 && used >= delay + 4 && (expireTick - used) <= 16;
                // 3) Window will expire before TTI reaches target -> ONLY pre-refresh when >= 18.0m away so delayTicks + ping completes before impact!
                boolean predictiveReset = (used + ttiTicks + getServerPingLeadTicks() >= expireTick - 2) && used > delay + 8 && distToLock >= 18.0;

                if (expiredReset || iframeSyncReset || predictiveReset) {
                    mc.interactionManager.stopUsingItem(mc.player);
                    pendingSpearRejoust = true;
                    if (expiredReset) {
                        pushHudNotice("举矛窗口过期 · 已瞬间重置出伤窗");
                    }
                }

                // Track server 10-tick (0.5s) piercing contact cooldown whenever grazing target with active spear
                if (currentTarget != null && currentTarget.isAlive() && used >= delay && distToLock <= attackRange.get() + 0.35) {
                    long nowC = System.currentTimeMillis();
                    long cdMs = kw.contactCooldownTicks() * 50L;
                    if (currentTarget.getId() != lastSpearContactId || nowC - lastSpearContactMs >= cdMs) {
                        lastSpearContactId = currentTarget.getId();
                        lastSpearContactMs = nowC;
                    }
                }

                // Terminal Attack Vector Alignment (3.8m..13.0m): gently converge flight yaw onto predicted intercept point
                // to eliminate lateral slip so dot(lookVec, myVel) converts ~100% of airspeed into Spear kinetic damage!
                if (mc.player.isGliding() && autoLockThrust.get() && autoSteerCamera.get() && !lockPaused && !(silentLock.get() && autoAttack.get())
                    && passBreakTicks == 0 && !voidPullUpActive && !obstacleEvading
                    && currentTarget != null && currentTarget.isAlive()
                    && distToLock >= 3.8 && distToLock <= 13.0
                    && !Input.isPressed(mc.options.leftKey) && !Input.isPressed(mc.options.rightKey)) {
                    Vec3d eye = mc.player.getEyePos();
                    double tLead = MathHelper.clamp(distToLock / Math.max(12.0, smoothedSpeedBps) * 20.0, 1.0, 6.0);
                    Vec3d aimPt = currentTarget.getBoundingBox().getCenter().add(predictTargetOffset(currentTarget, tLead));
                    float desiredYaw = (float) (Math.toDegrees(Math.atan2(aimPt.z - eye.z, aimPt.x - eye.x)) - 90.0);
                    float yawErr = MathHelper.wrapDegrees(desiredYaw - mc.player.getYaw());
                    if (Math.abs(yawErr) > 1.2f && Math.abs(yawErr) < 42.0f) {
                        mc.player.setYaw(mc.player.getYaw() + MathHelper.clamp(yawErr * 0.45f, -11.0f, 11.0f));
                    }
                }
            }
        }

        // Update smoothed velocity cache for airborne enemies BEFORE the fire-control early return,
        // so 3D Escape Ghosts work smoothly in BOTH cruise mode and fire-control mode!
        boolean smoothedVelUpdatedInGhostLoop = false;
        if (mc.player.isGliding() && airEscapeGhost.get()) {
            smoothedVelUpdatedInGhostLoop = true;
            for (Entity e : mc.world.getEntities()) {
                if (!(e instanceof LivingEntity le) || le == mc.player || !le.isAlive() || le instanceof ArmorStandEntity) continue;
                if (mc.player.squaredDistanceTo(le) > 160.0 * 160.0) continue;
                Vec3d rawV = getRealVelocity(le);
                Vec3d prevV = smoothedEnemyVel.get(le.getId());
                if (rawV.lengthSquared() > 0.002) {
                    Vec3d sm = (prevV == null) ? rawV : prevV.lerp(rawV, 0.45);
                    smoothedEnemyVel.put(le.getId(), sm);
                } else if (prevV != null) {
                    Vec3d decayed = prevV.multiply(0.82);
                    if (decayed.lengthSquared() < 0.001) smoothedEnemyVel.remove(le.getId());
                    else smoothedEnemyVel.put(le.getId(), decayed);
                }
            }
            if (mc.player.age % 80 == 0 && smoothedEnemyVel.size() > 64) {
                smoothedEnemyVel.clear();
            }
        }

        if (!autoLockThrust.get() || lockPaused) {
            stopCharge();
            releaseNudgeKeys();
            acquiringTarget = null;
            gazeAccumSec = 0.0;
            lockedTicks = 0;
            return;
        }

        // Keep existing locked target PERSISTENT even if it leaves the screen or temporarily leaves client render distance!
        // CRITICAL: LivingEntity.isAlive() is (!isRemoved() && getHealth() > 0)!
        // So we MUST check genuine death (isDead() || getHealth() <= 0) separately from isRemoved() (left render distance)!
        double maxPersistDist = Math.max(lockRange.get() * 2.5, 256.0);
        boolean droppedToMemoryThisTick = false;
        if (currentTarget != null) {
            if (currentTarget.isDead() || currentTarget.getHealth() <= 0.0f) {
                // Target genuinely died — trigger Kill Confirmation level-up fanfare, then clear lock/memory
                triggerKillConfirmation(currentTarget);
                currentTarget = null;
                rememberedLockUuid = null;
                rememberedLockName = "";
                rememberedLastPos = null;
                lastTargetId = -1;
                lockedTicks = 0;
            } else if (currentTarget.isRemoved() || getEyeToHitboxDistance(currentTarget) > maxPersistDist) {
                // Temporarily left client entity-tracking range during high-speed pass — remember UUID & exact 3D beacon pos for 0s re-lock!
                rememberedLockUuid = currentTarget.getUuid();
                rememberedLockName = currentTarget.getName().getString();
                rememberedLockLostMs = System.currentTimeMillis();
                if (!currentTarget.isRemoved()) {
                    rememberedLastPos = currentTarget.getBoundingBox().getCenter();
                } else if (rememberedLastPos == null) {
                    rememberedLastPos = currentTarget.getBoundingBox().getCenter();
                }
                currentTarget = null;
                lastTargetId = -1;
                lockedTicks = 0;
                droppedToMemoryThisTick = true;
                pushHudNotice("目标暂离视距 · 已标记失踪信标(回视野秒重锁)");
            } else {
                // Continuously update last-known 3D coordinates while target is tracked
                rememberedLastPos = currentTarget.getBoundingBox().getCenter();
            }
        }

        // Instant 0s Radar Memory Re-Lock (60s window, FLIGHT ONLY, with 4m hysteresis to prevent same-tick ping-pong!):
        if (!droppedToMemoryThisTick && currentTarget == null && rememberedLockUuid != null) {
            if (System.currentTimeMillis() - rememberedLockLostMs > 60000L) {
                rememberedLockUuid = null;
                rememberedLockName = "";
                rememberedLastPos = null;
            } else if (mc.player.isGliding()) {
                LivingEntity found = null;
                PlayerEntity foundPlayer = mc.world.getPlayerByUuid(rememberedLockUuid);
                if (foundPlayer != null && !foundPlayer.isRemoved() && !foundPlayer.isDead() && foundPlayer.getHealth() > 0.0f) {
                    found = foundPlayer;
                } else {
                    for (Entity e : mc.world.getEntities()) {
                        if (e instanceof LivingEntity le && !le.isRemoved() && !le.isDead() && le.getHealth() > 0.0f && e.getUuid().equals(rememberedLockUuid)) {
                            found = le;
                            break;
                        }
                    }
                }
                if (found != null && isValidEntity(found, true) && getEyeToHitboxDistance(found) <= maxPersistDist - 4.0) {
                    currentTarget = found;
                    rememberedLastPos = found.getBoundingBox().getCenter();
                    acquiringTarget = null;
                    gazeAccumSec = 0.0;
                    gazeGraceSec = 0.0;
                    lastTargetId = found.getId();
                    lockedTicks = 0;
                    lockConfirmTimeMs = System.currentTimeMillis();
                    pushHudNotice("雷达自动秒重锁: " + found.getName().getString());
                    if (radarLockSound.get()) {
                        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 1.95f, radarSoundVolume.get().floatValue()));
                    }
                }
            }
        }

        // Clean up totem pop counts for players who died
        if (!totemPops.isEmpty()) {
            totemPops.entrySet().removeIf(entry -> {
                PlayerEntity p = mc.world.getPlayerByUuid(entry.getKey());
                return p != null && !p.isAlive();
            });
        }

        // Detect fresh hits dealt to locked / nearby targets (triggers Hit Marker + floating damage + 3D impact sparks!)
        long nowHitMs = System.currentTimeMillis();
        for (Entity e : mc.world.getEntities()) {
            if (!(e instanceof LivingEntity le) || le == mc.player || !le.isAlive() || le instanceof ArmorStandEntity) continue;
            double d = mc.player.distanceTo(le);
            int id = le.getId();
            boolean isLocked = currentTarget != null && id == currentTarget.getId();
            if (!isLocked && d > 10.5) continue;

            float totalHp = le.getHealth() + le.getAbsorptionAmount();
            int curHurt = le.hurtTime;
            Float prevHp = trackedEntityHp.put(id, totalHp);
            Integer prevHurt = trackedEntityHurt.put(id, curHurt);

            boolean freshHurt = curHurt >= 8 && (prevHurt == null || prevHurt < 8);
            float dmg = (prevHp != null) ? Math.max(0.0f, prevHp - totalHp) : 0.0f;
            if ((freshHurt && d <= 12.0) || (dmg >= 0.5f && d <= 9.0 && curHurt >= 6)) {
                lastHitMarkerMs = nowHitMs;
                lastHitMarkerDmg = dmg;
                if (isLocked) {
                    lastSpearContactId = id;
                    lastSpearContactMs = nowHitMs;
                }
                recentDamagedMs.put(id, nowHitMs);
                Vec3d hitCenter = le.getBoundingBox().getCenter();
                damagePopups.addLast(new DamagePopup(hitCenter.x, hitCenter.y + 0.45, hitCenter.z, dmg, nowHitMs));
                while (damagePopups.size() > 12) damagePopups.removeFirst();

                // 3D Impact Spark Burst at target torso
                for (int k = 0; k < 10; k++) {
                    double vx2 = (Math.random() - 0.5) * 0.45;
                    double vy2 = (Math.random() - 0.2) * 0.38;
                    double vz2 = (Math.random() - 0.5) * 0.45;
                    mc.world.addParticleClient(k < 5 ? ParticleTypes.CRIT : (k < 8 ? ParticleTypes.ELECTRIC_SPARK : ParticleTypes.FIREWORK),
                        true, false, hitCenter.x, hitCenter.y, hitCenter.z, vx2, vy2, vz2);
                }
                if (radarLockSound.get()) {
                    float hitPitch = dmg >= 10.0f ? 1.85f : 1.45f;
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, hitPitch, radarSoundVolume.get().floatValue() * 0.65f));
                }
            }
        }
        if (mc.player.age % 60 == 0 && trackedEntityHp.size() > 64) {
            trackedEntityHp.clear();
            trackedEntityHurt.clear();
        }
        // Check if any recently damaged target just died (catches unlocked / follow-up kills too!)
        if (!recentDamagedMs.isEmpty()) {
            var it = recentDamagedMs.entrySet().iterator();
            while (it.hasNext()) {
                var entry = it.next();
                if (nowHitMs - entry.getValue() > 6000L) {
                    it.remove();
                    continue;
                }
                Entity deadCheck = mc.world.getEntityById(entry.getKey());
                if (deadCheck instanceof LivingEntity dle && (dle.isDead() || dle.getHealth() <= 0.0f)) {
                    triggerKillConfirmation(dle);
                    it.remove();
                }
            }
        }
        if (mc.player.age % 200 == 0 && celebratedKillIds.size() > 64) {
            celebratedKillIds.clear();
        }

        // Gaze-to-Lock acquisition: ONLY active while gliding!
        if (!mc.player.isGliding()) {
            acquiringTarget = null;
            gazeAccumSec = 0.0;
            gazeGraceSec = 0.0;
            return;
        }
        double tickSec = 0.05;
        LivingEntity gazeCand = findGazeCandidate(lockRange.get(), gazeConeDegrees.get());
        if (gazeCand != null && (currentTarget == null || gazeCand.getId() != currentTarget.getId())) {
            if (acquiringTarget != null && acquiringTarget.getId() == gazeCand.getId()) {
                gazeAccumSec += tickSec;
                gazeGraceSec = 0.0;
            } else {
                acquiringTarget = gazeCand;
                gazeAccumSec = tickSec;
                gazeGraceSec = 0.0;
            }
            double reqSec = getRequiredGazeSeconds(acquiringTarget);
            if (radarLockSound.get() && gazeAccumSec < reqSec) {
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastRadarPingMs >= 290L) {
                    lastRadarPingMs = nowMs;
                    float pct = (float) MathHelper.clamp(gazeAccumSec / Math.max(0.1, reqSec), 0.0, 1.0);
                    float vol = radarSoundVolume.get().floatValue() * 0.75f;
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 1.05f + 0.65f * pct, vol));
                }
            }
            if (gazeAccumSec >= reqSec) {
                currentTarget = acquiringTarget;
                rememberedLockUuid = currentTarget.getUuid();
                rememberedLockName = currentTarget.getName().getString();
                acquiringTarget = null;
                gazeAccumSec = 0.0;
                gazeGraceSec = 0.0;
                lastTargetId = currentTarget.getId();
                lockedTicks = 0;
                lockConfirmTimeMs = System.currentTimeMillis();
                pushHudNotice("火控已锁定: " + currentTarget.getName().getString());
                if (radarLockSound.get()) {
                    float vol = radarSoundVolume.get().floatValue();
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 1.95f, vol));
                    mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), 1.75f, vol * 0.85f));
                }
            }
        } else if (acquiringTarget != null) {
            // Brief 0.35s turbulence grace before resetting gaze timer
            gazeGraceSec += tickSec;
            if (gazeGraceSec > 0.35 || !acquiringTarget.isAlive()) {
                acquiringTarget = null;
                gazeAccumSec = 0.0;
                gazeGraceSec = 0.0;
            }
        }

        if (currentTarget == null) {
            stopCharge();
            releaseNudgeKeys();
            lockedTicks = 0;
            passBreakTicks = 0;
            lastTargetId = -1;
            hasLastLockRot = false;
            prevTargetVelId = -1;
            targetYawRateRad = 0.0;
            targetZigZagFactor = 0.0;
            targetEvadingActive = false;
            lastGhostInterceptPos = null;
            return;
        }

        lockedTicks++;

        double dist = getEyeToHitboxDistance(currentTarget);
        boolean inAttackRange = dist <= attackRange.get();
        boolean inImpactZone = dist <= 8.0;

        // Update locked target smoothed velocity (packet-gap immune on 2b2t!) without double-updating if ghost loop already ran
        Vec3d curTargetVelNow;
        if (smoothedVelUpdatedInGhostLoop && mc.player.squaredDistanceTo(currentTarget) <= 160.0 * 160.0) {
            curTargetVelNow = smoothedEnemyVel.getOrDefault(currentTarget.getId(), Vec3d.ZERO);
        } else {
            Vec3d rawTargetVelNow = getRealVelocity(currentTarget);
            Vec3d cachedSmoothedVel = smoothedEnemyVel.get(currentTarget.getId());
            if (rawTargetVelNow.lengthSquared() > 0.002) {
                curTargetVelNow = (cachedSmoothedVel == null) ? rawTargetVelNow : cachedSmoothedVel.lerp(rawTargetVelNow, 0.45);
                smoothedEnemyVel.put(currentTarget.getId(), curTargetVelNow);
            } else if (cachedSmoothedVel != null) {
                curTargetVelNow = cachedSmoothedVel.multiply(0.82);
                smoothedEnemyVel.put(currentTarget.getId(), curTargetVelNow);
            } else {
                curTargetVelNow = Vec3d.ZERO;
            }
        }
        // Track sudden mid-air Elytra folding on the locked target (Enemy Intent Predictor)
        boolean curGliding = currentTarget.isGliding();
        if (lockedTargetWasGliding && !curGliding && !currentTarget.isOnGround() && curTargetVelNow.y < -0.25) {
            targetFoldedElytraMs = System.currentTimeMillis();
        }
        lockedTargetWasGliding = curGliding;
        if (prevTargetVelId != currentTarget.getId()) {
            prevTargetVel = curTargetVelNow;
            prevTargetVel2 = curTargetVelNow;
            targetAccel = Vec3d.ZERO;
            targetYawRateRad = 0.0;
            targetZigZagFactor = 0.0;
            targetEvadingActive = false;
            lastGhostInterceptPos = null;
            prevTargetVelId = currentTarget.getId();
        } else {
            Vec3d a1 = curTargetVelNow.subtract(prevTargetVel);
            Vec3d a2 = prevTargetVel.subtract(prevTargetVel2);
            Vec3d smoothAcc = a1.multiply(0.65).add(a2.multiply(0.35));
            double aLen = smoothAcc.length();
            // Clamp extreme teleport spikes while preserving crisp strafe/banking acceleration
            if (aLen > 0.32) {
                smoothAcc = smoothAcc.multiply(0.32 / aLen);
            }
            targetAccel = smoothAcc;

            // Track horizontal turn-rate (banking curve) & A/D zig-zag evasion state
            double hNow = Math.hypot(curTargetVelNow.x, curTargetVelNow.z);
            double hPrev = Math.hypot(prevTargetVel.x, prevTargetVel.z);
            if (hNow > 0.09 && hPrev > 0.09) {
                double angNow = Math.atan2(curTargetVelNow.z, curTargetVelNow.x);
                double angPrev = Math.atan2(prevTargetVel.z, prevTargetVel.x);
                double dAng = angNow - angPrev;
                while (dAng > Math.PI) dAng -= 2.0 * Math.PI;
                while (dAng < -Math.PI) dAng += 2.0 * Math.PI;
                dAng = MathHelper.clamp(dAng, -0.28, 0.28);
                targetYawRateRad = targetYawRateRad * 0.55 + dAng * 0.45;
            } else {
                targetYawRateRad *= 0.72;
            }

            // Detect lateral dodge speed & A/D strafe-reversal (acceleration opposing lateral velocity)
            Vec3d losH = new Vec3d(currentTarget.getX() - mc.player.getX(), 0.0, currentTarget.getZ() - mc.player.getZ());
            double losLen = losH.length();
            double lateralSpd = 0.0;
            if (losLen > 0.5) {
                Vec3d losN = losH.multiply(1.0 / losLen);
                Vec3d vH = new Vec3d(curTargetVelNow.x, 0.0, curTargetVelNow.z);
                Vec3d aH = new Vec3d(smoothAcc.x, 0.0, smoothAcc.z);
                Vec3d vPerp = vH.subtract(losN.multiply(vH.dotProduct(losN)));
                Vec3d aPerp = aH.subtract(losN.multiply(aH.dotProduct(losN)));
                lateralSpd = vPerp.length();
                if (vPerp.dotProduct(aPerp) < -0.004 && aPerp.length() > 0.04) {
                    targetZigZagFactor = Math.min(1.0, targetZigZagFactor + 0.35);
                } else {
                    targetZigZagFactor = Math.max(0.0, targetZigZagFactor - 0.12);
                }
            } else {
                targetZigZagFactor = Math.max(0.0, targetZigZagFactor - 0.15);
            }
            targetEvadingActive = (lateralSpd >= 0.11 || Math.abs(targetYawRateRad) >= 0.032 || targetZigZagFactor >= 0.30);
        }

        // UNIVERSAL ANTI-ORBIT 10.5m MICRO-PENDULUM (for BOTH airborne & stationary targets!):
        // Never lets you get stuck in a 90° zero-damage circle around ANY enemy, while still avoiding the old slow 20m break-off!
        // At 40 m/s, zipping straight out 10.5m takes only ~0.25s (5 ticks) — right inside the target's 0.5s i-frames —
        // then snaps straight back 180° for back-to-back full-speed combo strikes!
        if (totemFinishTicks > 0) totemFinishTicks--;
        double relClose = getRelativeClosingSpeedBps(currentTarget);
        int curHurt = currentTarget.hurtTime;
        boolean justLandedHit = curHurt >= 8 && lastTargetHurtTime < 8 && dist < 7.0;
        lastTargetHurtTime = curHurt;

        if (mc.player.isGliding()) {
            if (dist < 7.5 && relClose < 6.0 && smoothedSpeedBps >= 10.0) {
                closeOrbitTicks++;
            } else {
                closeOrbitTicks = 0;
            }
            if (passBreakTicks > 0) {
                passBreakTicks--;
                if (dist >= 10.5) {
                    passBreakTicks = 0;
                } else if (autoSteerCamera.get() && !voidPullUpActive && !obstacleEvading && mc.currentScreen == null) {
                    // Fly cleanly straight outward along radial line (breaks orbit instantly!)
                    Vec3d away = mc.player.getEyePos().subtract(currentTarget.getBoundingBox().getCenter());
                    double hAway = Math.hypot(away.x, away.z);
                    if (hAway > 0.25) {
                        float outYaw = (float) (Math.toDegrees(Math.atan2(away.z, away.x)) - 90.0);
                        float curY = mc.player.getYaw();
                        float diffY = MathHelper.wrapDegrees(outYaw - curY);
                        mc.player.setYaw(curY + MathHelper.clamp(diffY, -35.0f, 35.0f));
                    }
                }
            } else if (justLandedHit || (dist >= 4.8 && dist < 8.5 && relClose < -6.0) || closeOrbitTicks >= 4) {
                // PING-SAFE: Only break off AFTER server confirms hit OR after clearing >= 4.8m past target!
                // Never snap yaw away at 2.0m-4.5m while delayed server hit-tick is still evaluating our raycast!
                passBreakTicks = 9;
                closeOrbitTicks = 0;
            }
        } else {
            passBreakTicks = 0;
            closeOrbitTicks = 0;
        }

        // ElytraTarget-Style Safe Pursuit Firework Boost (Ping-Safe!):
        // Hotbar firework swap interrupts isUsingItem() and restarts delayTicks (5 ticks + ping) -> ONLY allow hotbar swap
        // when NOT jousting OR dist >= 22.0m! Offhand firework (-2) never interrupts Spear so it works down to 8.0m.
        boolean activelyPursuing = Input.isPressed(mc.options.forwardKey) || autopilotActive || (isHoldingSpear() && mc.player.isUsingItem());
        if (pursuitFireworkBoost.get() && activelyPursuing && smoothedSpeedBps >= 5.0
            && passBreakTicks == 0 && mc.player.isGliding() && mc.currentScreen == null && !pendingSpearRejoust
            && dist >= 8.0 && dist <= 72.0 && (!mc.player.isUsingItem() || isHoldingSpear())) {
            boolean needsBoost = smoothedSpeedBps < pursuitFireworkMinSpeed.get()
                || (relClose < 10.0 && dist > 14.0)
                || (totemFinishTicks > 0 && smoothedSpeedBps < 36.0);
            if (needsBoost) {
                long nowFwMs = System.currentTimeMillis();
                long cdMs = (long) (pursuitFireworkCooldown.get() * 1000.0);
                if (nowFwMs - lastJetExhaustMs >= cdMs) {
                    int safeSlot = findSafeHotbarRocket();
                    if (safeSlot == -2) {
                        mc.interactionManager.interactItem(mc.player, Hand.OFF_HAND);
                        lastJetExhaustMs = nowFwMs;
                        pushHudNotice("🚀 追敌烟花加力推进");
                    } else if (safeSlot >= 0 && (!mc.player.isUsingItem() || dist >= 22.0)) {
                        boolean wasUsingSpear = mc.player.isUsingItem() && isHoldingSpear();
                        if (wasUsingSpear) {
                            mc.interactionManager.stopUsingItem(mc.player);
                        }
                        InvUtils.swap(safeSlot, true);
                        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                        InvUtils.swapBack();
                        lastJetExhaustMs = nowFwMs;
                        if (wasUsingSpear) {
                            pendingSpearRejoust = true;
                        }
                        pushHudNotice("🚀 追敌烟花加力推进");
                    }
                }
            }
        }

        Vec3d aimPos = getLeadAimPos(currentTarget, dist, 1.0f);
        prevTargetVel2 = prevTargetVel;
        prevTargetVel = curTargetVelNow;

        // CRITICAL FIX: TickEvent.Pre runs BEFORE tickMovement() & sendMovementPackets()!
        // At high Elytra speed (1.5-2.0 blocks/tick), aiming from current pos misses at server pos (pos + vel).
        // Predict our post-movement eye position so the server raycast pierces dead-center through the hitbox!
        Vec3d myEye = mc.player.getEyePos();
        Vec3d myVel = getRealVelocity(mc.player);
        Vec3d predictedEye = myEye.add(myVel);
        Vec3d aimOrigin = (inImpactZone && predictedEye.distanceTo(aimPos) > 0.45) ? predictedEye : myEye;
        float[] rots = computeStableRotations(aimOrigin, aimPos, inAttackRange || inImpactZone);

        // Inside the close impact zone (<=8m), snap dead-center on tick for zero-miss server hit registration;
        // Outside 8m, let per-frame onRender() (144/240 FPS) steer camera smoothly so lateral/altitude pursuit NEVER stutters at 20Hz!
        if (inImpactZone && passBreakTicks == 0 && !voidPullUpActive && !obstacleEvading && autoSteerCamera.get() && !(silentLock.get() && autoAttack.get()) && mc.currentScreen == null) {
            mc.player.setYaw(rots[0]);
            mc.player.setPitch(rots[1]);
        }

        // Only run optional WASD nudge & auto-attack if spear/key conditions pass
        if (onlyWithSpear.get() && !isHoldingSpear()) {
            stopCharge();
            releaseNudgeKeys();
            return;
        }

        Keybind holdKey = thrustHoldKey.get();
        if (holdKey.isSet() && (!holdKey.isPressed() || mc.currentScreen != null)) {
            stopCharge();
            releaseNudgeKeys();
            return;
        }

        updateWasdNudge(currentTarget, dist, inAttackRange);

        // Apply optional auto-attack (OFF by default) and optional camera steering (OFF by default — NEVER forces camera!)
        Runnable aimAction = () -> {};
        if (autoAttack.get()) {
            ThrustMode mode = thrustMode.get();

            boolean aimReady = !silentLock.get() || instantSnapInRange.get() || lockedTicks >= 1;
            boolean cooldownReady = mc.player.getAttackCooldownProgress(0.0f) >= minCooldown.get().floatValue();

            if (mode == ThrustMode.Jab) {
                stopCharge();
                if (inAttackRange && aimReady && postReleaseDelay == 0 && cooldownReady && !mc.player.isUsingItem()) {
                    final LivingEntity targetToHit = currentTarget;
                    aimAction = () -> {
                        mc.interactionManager.attackEntity(mc.player, targetToHit);
                        mc.player.swingHand(Hand.MAIN_HAND);
                    };
                }
            } else if (mode == ThrustMode.Joust) {
                if (!chargingSpear && dist <= lockRange.get() && postReleaseDelay == 0) {
                    aimAction = () -> {
                        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                        chargingSpear = true;
                        chargeCounter = 0;
                    };
                } else if (chargingSpear) {
                    chargeCounter++;
                    if (chargeCounter >= chargeTicks.get() + 25) {
                        aimAction = this::stopCharge;
                    }
                }
            } else {
                if (inAttackRange) {
                    if (chargingSpear) {
                        aimAction = this::stopCharge;
                    } else if (aimReady && postReleaseDelay == 0 && cooldownReady && !mc.player.isUsingItem()) {
                        final LivingEntity targetToHit = currentTarget;
                        aimAction = () -> {
                            mc.interactionManager.attackEntity(mc.player, targetToHit);
                            mc.player.swingHand(Hand.MAIN_HAND);
                        };
                    }
                } else if (!chargingSpear && dist <= lockRange.get() && postReleaseDelay == 0) {
                    aimAction = () -> {
                        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                        chargingSpear = true;
                        chargeCounter = 0;
                    };
                } else if (chargingSpear) {
                    chargeCounter++;
                    if (chargeCounter >= chargeTicks.get() + 18) {
                        stopCharge();
                    }
                }
            }
        } else {
            stopCharge();
        }

        if (silentLock.get() && autoAttack.get()) {
            Rotations.rotate(rots[0], rots[1], 50, aimAction);
        } else if (!autoAttack.get() && antiWeaveCounterStrike.get() && inAttackRange && postReleaseDelay == 0) {
            // SEAMLESS DUAL-MODE COMBO STRIKE (Right-Click Kinetic Joust + Left-Click Piercing Jab):
            // 1) Respect Spear's AttackRangeComponent minRange (~2.0m): NEVER swing inside <minRange where only visuals play with 0 dmg!
            // 2) Respect target i-frames (hurtTime <= 2): fire the exact tick invulnerability ends for relentless 0.5s combos!
            // 3) Keep Right-Click kinetic joust whenever high-speed & kinetic damage window is ready & off contactCooldown;
            //    otherwise (low-speed turn fight OR contactCooldown gap), seamlessly fire a Left-Click Piercing Jab and re-raise spear!
            double minRng = getSpearMinRange();
            boolean outsideMinBlindspot = dist >= Math.max(0.0, minRng - 0.05);
            boolean targetVulnerable = currentTarget.hurtTime <= 2;
            boolean inContactCd = (currentTarget.getId() == lastSpearContactId)
                && (System.currentTimeMillis() - lastSpearContactMs < 460L);
            boolean kineticJoustReady = mc.player.isUsingItem() && relClose >= 5.5 && outsideMinBlindspot && !inContactCd && isSpearKineticReady();
            boolean cdReady = mc.player.getAttackCooldownProgress(0.0f) >= minCooldown.get().floatValue();
            if (!kineticJoustReady && outsideMinBlindspot && targetVulnerable && cdReady) {
                boolean wasUsing = mc.player.isUsingItem();
                if (wasUsing) {
                    mc.interactionManager.stopUsingItem(mc.player);
                    pendingSpearRejoust = true;
                }
                Vec3d eyeNow = mc.player.getEyePos();
                Vec3d predOff = predictTargetOffset(currentTarget, currentTarget.isGliding() ? 1.15 : 0.90);
                Box predHitBox = currentTarget.getBoundingBox().offset(predOff.x, predOff.y, predOff.z);
                Vec3d bestPt = selectBestHitboxPoint(eyeNow, predHitBox, getRealVelocity(currentTarget));
                double ddx = bestPt.x - eyeNow.x;
                double ddy = bestPt.y - eyeNow.y;
                double ddz = bestPt.z - eyeNow.z;
                float hitYaw = (float) (Math.toDegrees(Math.atan2(ddz, ddx)) - 90.0);
                float hitPitch = MathHelper.clamp((float) -Math.toDegrees(Math.atan2(ddy, Math.max(Math.hypot(ddx, ddz), 0.05))), -85.0f, 85.0f);
                final LivingEntity targetToHit = currentTarget;
                Rotations.rotate(hitYaw, hitPitch, 55, () -> {
                    mc.interactionManager.attackEntity(mc.player, targetToHit);
                    mc.player.swingHand(Hand.MAIN_HAND);
                });
            } else {
                aimAction.run();
            }
        } else {
            aimAction.run();
        }
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.player == null || mc.world == null) return;

        // Per-frame delta time (seconds), clamped for stability
        double dt = MathHelper.clamp(event.frameTime, 0.001, 0.05);

        // Only steer camera if user explicitly opted into autoSteerCamera (OFF by default — never forces camera!)
        boolean holdingRise = spaceShiftHeight.get() && mc.currentScreen == null && Input.isPressed(mc.options.jumpKey);
        boolean holdingDescend = spaceShiftHeight.get() && mc.currentScreen == null && Input.isPressed(mc.options.sneakKey);
        boolean manualHeightActive = mc.player.isGliding() && (holdingRise ^ holdingDescend);

        if (passBreakTicks == 0 && !voidPullUpActive && !obstacleEvading && mc.player.isGliding() && autoSteerCamera.get() && !lockPaused && !(silentLock.get() && autoAttack.get()) && autoLockThrust.get() && currentTarget != null && currentTarget.isAlive() && mc.currentScreen == null) {
            {
                double dist = getEyeToHitboxDistance(currentTarget);
                boolean inImpactZone = dist <= 8.0;
                boolean jousting = mc.player.isUsingItem();
                Vec3d aimPos = getLeadAimPos(currentTarget, dist, event.tickDelta);

                double px = MathHelper.lerp(event.tickDelta, mc.player.lastX, mc.player.getX());
                double py = MathHelper.lerp(event.tickDelta, mc.player.lastY, mc.player.getY()) + mc.player.getEyeHeight(mc.player.getPose());
                double pz = MathHelper.lerp(event.tickDelta, mc.player.lastZ, mc.player.getZ());

                double dx = aimPos.x - px;
                double dy = aimPos.y - py;
                double dz = aimPos.z - pz;
                double horizDist = Math.hypot(dx, dz);

                float curYaw = mc.player.getYaw();
                float curPitch = mc.player.getPitch();

                if (inImpactZone && instantSnapInRange.get()) {
                    // Zero-lag dead-center lock inside 8.0m impact zone (prevents high-speed pass-by angular lag!)
                    if (horizDist >= 0.25) {
                        float rawYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
                        mc.player.setYaw(rawYaw);
                    }
                    float rawPitch = MathHelper.clamp((float) -Math.toDegrees(Math.atan2(dy, Math.max(horizDist, 0.05))), -80.0f, 80.0f);
                    mc.player.setPitch(rawPitch);
                } else {
                    double maxDegPerSec = maxTurnSpeed.get() * 20.0;
                    if (jousting && instantSnapInRange.get()) {
                        maxDegPerSec = Math.max(maxDegPerSec, 720.0);
                    }
                    double maxFrameStep = maxDegPerSec * dt;
                    double stiffness = jousting ? 24.0 : 14.0;
                    double smoothFactor = 1.0 - Math.exp(-stiffness * dt);

                    if (horizDist >= 0.25) {
                        float rawYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
                        float yawDelta = MathHelper.wrapDegrees(rawYaw - curYaw);
                        double yawMove = MathHelper.clamp(yawDelta * smoothFactor * 2.2, -maxFrameStep, maxFrameStep);
                        mc.player.setYaw((float) (curYaw + yawMove));
                    }

                    if (!manualHeightActive) {
                        float rawPitch = MathHelper.clamp((float) -Math.toDegrees(Math.atan2(dy, Math.max(horizDist, 0.05))), -78.0f, 78.0f);
                        float pitchDelta = rawPitch - curPitch;
                        double pitchMove = MathHelper.clamp(pitchDelta * smoothFactor * 2.2, -maxFrameStep, maxFrameStep);
                        mc.player.setPitch(MathHelper.clamp((float) (curPitch + pitchMove), -78.0f, 78.0f));
                    }
                }
            }
        }

        double px = MathHelper.lerp(event.tickDelta, mc.player.lastX, mc.player.getX());
        double py = MathHelper.lerp(event.tickDelta, mc.player.lastY, mc.player.getY());
        double pz = MathHelper.lerp(event.tickDelta, mc.player.lastZ, mc.player.getZ());

        boolean anyEnemyInRange = false;
        double atkRange = attackRange.get();
        double atkRangeSq = atkRange * atkRange;
        double hbRangeSq = hitboxRange.get() * hitboxRange.get();

        // 1. Enhanced Air PvP & Mob Hitboxes + Velocity Lead Box (also hidden when Fire-Control Radar is toggled OFF with Z)
        if (airPvpHitboxes.get() && autoLockThrust.get()) {
            for (Entity e : mc.world.getEntities()) {
                if (!isValidEntity(e, false)) continue;
                LivingEntity target = (LivingEntity) e;
                double distSq = mc.player.squaredDistanceTo(target);
                if (distSq > hbRangeSq) continue;

                boolean inRange = getEyeToHitboxDistance(target) <= atkRange;
                if (inRange) anyEnemyInRange = true;

                double ex = MathHelper.lerp(event.tickDelta, target.lastX, target.getX());
                double ey = MathHelper.lerp(event.tickDelta, target.lastY, target.getY());
                double ez = MathHelper.lerp(event.tickDelta, target.lastZ, target.getZ());

                Box rawBox = target.getBoundingBox().offset(ex - target.getX(), ey - target.getY(), ez - target.getZ());

                SettingColor sc;
                if (inRange) {
                    sc = inRangeEnemyColor.get();
                } else if (target instanceof PlayerEntity p) {
                    sc = p.isGliding() ? glidingEnemyColor.get() : normalEnemyColor.get();
                } else if (isHostileMob(target)) {
                    sc = hostileMobColor.get();
                } else {
                    sc = passiveMobColor.get();
                }

                boolean isLockedTarget = currentTarget != null && target.getId() == currentTarget.getId();
                Color line;
                Color side;
                if (isLockedTarget) {
                    // Confirmed locked target: vibrant RED
                    line = new Color(255, 42, 60, 255);
                    side = new Color(255, 42, 60, 24);
                } else {
                    // Selectable radar candidate: ORANGE box
                    line = new Color(255, 152, 0, 225);
                    side = new Color(255, 152, 0, 18);
                }

                BoxStyle style = hitboxStyle.get();
                if (style == BoxStyle.Corners) {
                    drawCornerBox(event, rawBox, line);
                } else if (style == BoxStyle.FullLines) {
                    event.renderer.box(rawBox, side, line, ShapeMode.Lines, 0);
                } else {
                    event.renderer.box(rawBox, side, line, ShapeMode.Sides, 0);
                    drawCornerBox(event, rawBox, line);
                }

                // Rotating 3D RED square frame around the confirmed locked target!
                if (targetReticle.get() && isLockedTarget) {
                    Vec3d c = rawBox.getCenter();
                    double r = Math.max(0.45, (rawBox.maxX - rawBox.minX) * 0.72);
                    double ang = (System.currentTimeMillis() / 1000.0) * 2.6; // smooth continuous spin
                    Color redSpin = new Color(255, 38, 56, 255);
                    double[] rx = new double[4];
                    double[] rz = new double[4];
                    for (int k = 0; k < 4; k++) {
                        double a = ang + k * (Math.PI / 2.0);
                        rx[k] = c.x + Math.cos(a) * r;
                        rz[k] = c.z + Math.sin(a) * r;
                    }
                    for (int k = 0; k < 4; k++) {
                        int nk = (k + 1) % 4;
                        event.renderer.line(rx[k], c.y, rz[k], rx[nk], c.y, rz[nk], redSpin);
                    }
                    // Vertical spinning ring accent
                    double hHalf = (rawBox.maxY - rawBox.minY) * 0.48;
                    event.renderer.line(c.x, c.y - hHalf, c.z, c.x, c.y + hHalf, c.z, redSpin);

                    // Ghost-Guided Evasion Intercept Marker: golden 3D diamond on the exact predicted post-evasion point!
                    if (ghostEvasionPredict.get() && targetEvadingActive && lastGhostInterceptPos != null) {
                        Vec3d ip = lastGhostInterceptPos;
                        Color goldLine = new Color(255, 215, 45, 240);
                        Color goldFill = new Color(255, 185, 30, 52);
                        Box ipBox = new Box(ip.x - 0.24, ip.y - 0.24, ip.z - 0.24, ip.x + 0.24, ip.y + 0.24, ip.z + 0.24);
                        event.renderer.box(ipBox, goldFill, goldLine, ShapeMode.Both, 0);
                        event.renderer.line(c.x, c.y, c.z, ip.x, ip.y, ip.z, new Color(255, 200, 40, 210));
                    }
                }

                // Predicted velocity lead hitbox for fast-moving / gliding targets (unified with Ghost curve!)
                if (velocityLeadBox.get() && !(isLockedTarget && ghostEvasionPredict.get() && targetEvadingActive && lastGhostInterceptPos != null)) {
                    Vec3d vel = smoothedEnemyVel.getOrDefault(target.getId(), getRealVelocity(target));
                    double speedSq = vel.x * vel.x + vel.y * vel.y + vel.z * vel.z;
                    if (speedSq > 0.008) {
                        double ticks = leadBoxTicks.get();
                        Vec3d off = ghostEvasionPredict.get() ? predictTargetOffset(target, ticks) : vel.multiply(ticks);
                        Box leadBox = rawBox.offset(off.x, off.y, off.z);
                        SettingColor lc = leadBoxColor.get();
                        Color leadLine = new Color(lc.r, lc.g, lc.b, lc.a);
                        Color leadSide = new Color(lc.r, lc.g, lc.b, 18);
                        event.renderer.box(leadBox, leadSide, leadLine, ShapeMode.Lines, 0);

                        Vec3d c1 = rawBox.getCenter();
                        Vec3d c2 = leadBox.getCenter();
                        event.renderer.line(c1.x, c1.y, c1.z, c2.x, c2.y, c2.z, leadLine);
                    }
                }
            }
        } else {
            anyEnemyInRange = currentTarget != null && currentTarget.isAlive() && getEyeToHitboxDistance(currentTarget) <= atkRange;
        }

        // 1b. Predicted 3D Airborne Escape Ghost Silhouettes (works in BOTH cruise & fire-control modes while gliding!)
        if (airEscapeGhost.get() && mc.player.isGliding()) {
            double ghostRangeSq = Math.max(hbRangeSq, 128.0 * 128.0);
            for (Entity e : mc.world.getEntities()) {
                if (!isValidEntity(e, false)) continue;
                LivingEntity target = (LivingEntity) e;
                if (mc.player.squaredDistanceTo(target) > ghostRangeSq) continue;
                if (!isAirborneEnemy(target)) continue;
                double ex = MathHelper.lerp(event.tickDelta, target.lastX, target.getX());
                double ey = MathHelper.lerp(event.tickDelta, target.lastY, target.getY());
                double ez = MathHelper.lerp(event.tickDelta, target.lastZ, target.getZ());
                Box gBox = target.getBoundingBox().offset(ex - target.getX(), ey - target.getY(), ez - target.getZ());
                boolean isLockedTarget = currentTarget != null && target.getId() == currentTarget.getId();
                renderAirEscapeGhost3D(event, target, gBox, isLockedTarget);
            }
        }

        // 1c. Permanent Green 3D Corner Box for Authorized Wingmen ([F] Whitelist)
        for (PlayerEntity wp : mc.world.getPlayers()) {
            if (wp == mc.player || !wp.isAlive() || !isWingman(wp)) continue;
            if (mc.player.squaredDistanceTo(wp) > 256.0 * 256.0) continue;
            double wx = MathHelper.lerp(event.tickDelta, wp.lastX, wp.getX());
            double wy = MathHelper.lerp(event.tickDelta, wp.lastY, wp.getY());
            double wz = MathHelper.lerp(event.tickDelta, wp.lastZ, wp.getZ());
            Box wBox = wp.getBoundingBox().offset(wx - wp.getX(), wy - wp.getY(), wz - wp.getZ());
            drawCornerBox(event, wBox, new Color(43, 255, 136, 235));
        }

        // 2. Smooth 3D Attack Range Ring around player
        if (showAttackRange.get()) {
            SettingColor rc = anyEnemyInRange ? rangeInRangeColor.get() : rangeIdleColor.get();
            Color ringCol = new Color(rc.r, rc.g, rc.b, rc.a);
            double ry = py + ringYOffset.get();
            int segments = 48;
            for (int i = 0; i < segments; i++) {
                double a1 = (2.0 * Math.PI * i) / segments;
                double a2 = (2.0 * Math.PI * (i + 1)) / segments;
                double x1 = px + Math.cos(a1) * atkRange;
                double z1 = pz + Math.sin(a1) * atkRange;
                double x2 = px + Math.cos(a2) * atkRange;
                double z2 = pz + Math.sin(a2) * atkRange;
                event.renderer.line(x1, ry, z1, x2, ry, z2, ringCol);
            }
        }

        // 3. Clean Dual Elytra Wingtip Glide Lines (left & right wingtip contrails)
        if (showSpeedLines.get()) {
            if (wingtipLeftTrail.size() >= 2) renderWingtipTrail3D(event, wingtipLeftTrail, -1);
            if (wingtipRightTrail.size() >= 2) renderWingtipTrail3D(event, wingtipRightTrail, 1);
        }

        // 4. Forward Obstacle Impact Highlight Box (red pulsing warning on impending mountain/pillar!)
        if (obstacleAvoidance.get() && obstacleHitPos != null) {
            Box obBox = new Box(obstacleHitPos).expand(0.15);
            Color obLine = new Color(255, 45, 60, 245);
            Color obSide = new Color(255, 45, 60, 55);
            event.renderer.box(obBox, obSide, obLine, ShapeMode.Both, 0);
        }

        // 5. Last-Known Position 3D Holographic Beacon (guides you straight back to trigger 0s instant re-lock!)
        if (mc.player.isGliding() && autoLockThrust.get() && currentTarget == null
            && rememberedLockUuid != null && rememberedLastPos != null) {
            long remAge = System.currentTimeMillis() - rememberedLockLostMs;
            if (remAge >= 0L && remAge <= 60000L) {
                double bx = rememberedLastPos.x;
                double by = rememberedLastPos.y;
                double bz = rememberedLastPos.z;
                double pulse = 0.5 + 0.5 * Math.sin(System.currentTimeMillis() / 160.0);
                int alphaMain = (int) (175 + 75 * pulse);
                Color beaconCore = new Color(255, 68, 52, alphaMain);
                Color beaconGold = new Color(255, 196, 56, alphaMain);

                // Pulsing 3D horizontal crosshair & rotating holographic diamond ring at exact last-known center (no vertical beam!)
                double ringR = 1.35 + 0.35 * pulse;
                double spin = (System.currentTimeMillis() / 1000.0) * 1.8;
                for (int k = 0; k < 4; k++) {
                    double a1 = spin + k * (Math.PI / 2.0);
                    double a2 = spin + (k + 1) * (Math.PI / 2.0);
                    event.renderer.line(
                        bx + Math.cos(a1) * ringR, by, bz + Math.sin(a1) * ringR,
                        bx + Math.cos(a2) * ringR, by, bz + Math.sin(a2) * ringR,
                        beaconGold
                    );
                }
                event.renderer.line(bx - 2.2, by, bz, bx + 2.2, by, bz, beaconCore);
                event.renderer.line(bx, by, bz - 2.2, bx, by, bz + 2.2, beaconCore);

                Box marker = new Box(bx - 0.45, by - 0.45, bz - 0.45, bx + 0.45, by + 0.45, bz + 0.45);
                event.renderer.box(marker, new Color(255, 65, 52, 35), beaconCore, ShapeMode.Both, 0);
            }
        }
    }

    /** End / Overworld Void-Floor Auto Pull-Up Protection:
     *  Automatically pops Elytra & pulls nose up cleanly when diving dangerously close to the Void!
     *  Fully cooperative: releases climb immediately once safely above recovery altitude.
     */
    private void updateVoidFloorPullUp() {
        if (mc.player == null || mc.world == null || mc.player.isOnGround() || mc.player.isCreative() || mc.player.isSpectator()) {
            voidPullUpActive = false;
            if (voidDrivingClimb && mc.options != null) {
                mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
                voidDrivingClimb = false;
            }
            return;
        }

        ItemStack chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        boolean usableElytra = chest.isOf(Items.ELYTRA) && (chest.getMaxDamage() - chest.getDamage()) > 1;
        if (!usableElytra) {
            voidPullUpActive = false;
            if (voidDrivingClimb && mc.options != null) {
                mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
                voidDrivingClimb = false;
            }
            return;
        }

        // ONLY trigger Void-Floor Auto Pull-Up in The End (never in Overworld bedrock caves!)
        if (mc.world.getRegistryKey() != World.END) {
            voidPullUpActive = false;
            if (voidDrivingClimb && mc.options != null) {
                mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
                voidDrivingClimb = false;
            }
            return;
        }

        double y = mc.player.getY();
        double triggerY = 18.0;
        double safeY = 25.0;
        double hardEmergencyY = 8.0;
        double vy = mc.player.getY() - mc.player.lastY;

        boolean userForcingDive = mc.currentScreen == null && Input.isPressed(mc.options.sneakKey) && y > hardEmergencyY;
        boolean shouldEngage = !userForcingDive && (
            (y < triggerY && (vy < -0.04 || mc.player.getPitch() > -12.0f || !mc.player.isGliding()))
            || y < hardEmergencyY
            || (voidPullUpActive && y < safeY)
        );

        if (!shouldEngage) {
            voidPullUpActive = false;
            if (voidDrivingClimb && mc.options != null && !fighterDrivingHeight && !obstacleDrivingClimb) {
                mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
                voidDrivingClimb = false;
            }
            return;
        }

        voidPullUpActive = true;

        // 1) If Elytra closed while falling toward Void, immediately re-deploy on both server & client!
        if (!mc.player.isGliding() && mc.getNetworkHandler() != null && elytraRecastCooldown <= 0) {
            mc.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(mc.player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
            mc.player.startGliding();
            elytraRecastCooldown = 2;
        }

        // 2) Smoothly pull nose up toward -34° climb attitude + assist climb via jumpKey
        float curPitch = mc.player.getPitch();
        float targetPitch = -34.0f;
        if (curPitch > targetPitch) {
            float step = (y < hardEmergencyY) ? 14.0f : 9.5f;
            mc.player.setPitch(Math.max(targetPitch, curPitch - step));
        }
        if (mc.options != null) {
            mc.options.jumpKey.setPressed(true);
            voidDrivingClimb = true;
        }

        long now = System.currentTimeMillis();
        if (radarLockSound.get() && now - lastVoidWarnBeepMs >= 650L) {
            lastVoidWarnBeepMs = now;
            float vol = radarSoundVolume.get().floatValue() * 0.85f;
            mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 1.65f, vol));
        }
    }

    /** Volumetric 5-ray forward mountain/pillar collision scanner with cooperative auto-avoidance
     *  and smooth automatic return to original heading once clear of the obstacle!
     */
    private void updateForwardObstacleAvoidance() {
        obstacleHitPos = null;
        obstacleHitDist = 0.0;
        obstacleAvoidHint = "";

        if (!obstacleAvoidance.get() || mc.player == null || mc.world == null || !mc.player.isGliding()
            || smoothedSpeedBps < 10.0 || mc.currentScreen != null) {
            obstacleEvading = false;
            obstacleRecovering = false;
            obstacleClearTicks = 0;
            if (obstacleDrivingClimb && mc.options != null) {
                mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
                obstacleDrivingClimb = false;
            }
            return;
        }

        double scanDist = MathHelper.clamp(smoothedSpeedBps * 0.90, 15.0, 34.0);
        Vec3d eye = mc.player.getEyePos();
        Vec3d vel = getRealVelocity(mc.player);
        Vec3d fwd = (vel.lengthSquared() > 0.02) ? vel.normalize() : mc.player.getRotationVector().normalize();

        // Build perpendicular right vector for 5-ray volumetric body/wingtip corridor scan
        double yawRad = Math.toRadians(mc.player.getYaw());
        Vec3d right = new Vec3d(-Math.cos(yawRad), 0.0, -Math.sin(yawRad));
        Vec3d[] rayOrigins = {
            eye,
            eye.add(right.multiply(-0.78)),       // Left wingtip
            eye.add(right.multiply(0.78)),        // Right wingtip
            eye.add(0.0, 0.55, 0.0),              // Upper canopy / ceiling
            eye.add(0.0, -0.45, 0.0)              // Lower belly / ridge
        };

        HitResult closestHit = null;
        double closestDist = scanDist + 1.0;
        for (Vec3d origin : rayOrigins) {
            HitResult hr = mc.world.raycast(new RaycastContext(
                origin, origin.add(fwd.multiply(scanDist)),
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player
            ));
            if (hr.getType() == HitResult.Type.BLOCK) {
                double d = origin.distanceTo(hr.getPos());
                if (d < closestDist) {
                    closestDist = d;
                    closestHit = hr;
                }
            }
        }

        float curYaw = mc.player.getYaw();
        float curPitch = mc.player.getPitch();
        boolean userSteeringLat = Input.isPressed(mc.options.leftKey) || Input.isPressed(mc.options.rightKey);
        boolean userSteeringVert = Input.isPressed(mc.options.jumpKey) || Input.isPressed(mc.options.sneakKey);

        // If user manually moved their mouse significantly while evading/recovering, yield & adopt their new heading!
        if ((obstacleEvading || obstacleRecovering) && Math.abs(MathHelper.wrapDegrees(curYaw - obstacleLastSetYaw)) > 16.0f) {
            obstacleEvading = false;
            obstacleRecovering = false;
            obstacleClearTicks = 0;
        }

        if (closestHit == null) {
            // Forward 5-ray corridor is CLEAR!
            if (obstacleDrivingClimb && mc.options != null && !fighterDrivingHeight && !voidDrivingClimb) {
                mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
                obstacleDrivingClimb = false;
            }
            if (obstacleEvading) {
                obstacleClearTicks++;
                // Wait a tiny 4-tick (~0.2s) clearance margin AND verify the original heading ray is completely clear before turning back!
                double origClear = probeCorridorClearance(eye, right, obstacleSavedYaw, obstacleSavedPitch, Math.min(scanDist, 22.0));
                if (obstacleClearTicks >= 4 && origClear >= Math.min(scanDist, 22.0)) {
                    obstacleRecovering = true;
                }
                if (obstacleRecovering) {
                    if (userSteeringLat || (currentTarget != null && autoSteerCamera.get())) {
                        // Yield recovery immediately if user steers manually or Fire-Control is locked onto an enemy
                        obstacleEvading = false;
                        obstacleRecovering = false;
                        obstacleClearTicks = 0;
                    } else {
                        float yawErr = MathHelper.wrapDegrees(obstacleSavedYaw - curYaw);
                        float pitchErr = obstacleSavedPitch - curPitch;
                        if (Math.abs(yawErr) <= 2.0f && Math.abs(pitchErr) <= 2.0f) {
                            mc.player.setYaw(obstacleSavedYaw);
                            mc.player.setPitch(obstacleSavedPitch);
                            obstacleEvading = false;
                            obstacleRecovering = false;
                            obstacleClearTicks = 0;
                        } else {
                            float nextYaw = curYaw + MathHelper.clamp(yawErr, -6.5f, 6.5f);
                            float nextPitch = MathHelper.clamp(curPitch + MathHelper.clamp(pitchErr, -4.5f, 4.5f), -65.0f, 65.0f);
                            mc.player.setYaw(nextYaw);
                            if (!userSteeringVert) mc.player.setPitch(nextPitch);
                            obstacleLastSetYaw = nextYaw;
                            obstacleAvoidHint = "✓ 避障完成 · 自动回正原航向";
                        }
                    }
                }
            }
            return;
        }

        // Impending obstacle detected on one or more of the 5 volumetric rays!
        if (!obstacleEvading) {
            obstacleSavedYaw = autopilotActive ? autopilotCruiseYaw : curYaw;
            obstacleSavedPitch = curPitch;
            obstacleEvading = true;
        }
        obstacleRecovering = false;
        obstacleClearTicks = 0;
        obstacleHitPos = BlockPos.ofFloored(closestHit.getPos());
        obstacleHitDist = closestDist;

        // Probe 5 escape corridors (Left -30°, Hard Left -55°, Right +30°, Hard Right +55°, Up -24°)
        double leftClear = probeCorridorClearance(eye, right, curYaw - 30.0f, curPitch, scanDist);
        double hardLeftClear = probeCorridorClearance(eye, right, curYaw - 55.0f, curPitch, scanDist);
        double rightClear = probeCorridorClearance(eye, right, curYaw + 30.0f, curPitch, scanDist);
        double hardRightClear = probeCorridorClearance(eye, right, curYaw + 55.0f, curPitch, scanDist);
        double upClear = probeCorridorClearance(eye, right, curYaw, Math.max(-44.0f, curPitch - 24.0f), scanDist);

        double bestLeft = Math.max(leftClear, hardLeftClear * 0.92);
        double bestRight = Math.max(rightClear, hardRightClear * 0.92);
        float urgency = (float) MathHelper.clamp(1.30 - (closestDist / scanDist), 0.40, 1.0);

        if (upClear >= bestLeft && upClear >= bestRight && upClear > closestDist + 5.0) {
            obstacleAvoidHint = String.format(Locale.ROOT, "⚠ 前方障碍 %.0fm · 自动拉升 ↑", closestDist);
            if (!userSteeringVert) {
                mc.options.jumpKey.setPressed(true);
                obstacleDrivingClimb = true;
                mc.player.setPitch(MathHelper.clamp(curPitch - 6.0f * urgency, -45.0f, 60.0f));
            } else if (obstacleDrivingClimb && mc.options != null && !fighterDrivingHeight && !voidDrivingClimb) {
                mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
                obstacleDrivingClimb = false;
            }
            obstacleLastSetYaw = curYaw;
        } else if (bestLeft >= bestRight) {
            if (obstacleDrivingClimb && mc.options != null && !fighterDrivingHeight && !voidDrivingClimb) {
                mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
                obstacleDrivingClimb = false;
            }
            obstacleAvoidHint = String.format(Locale.ROOT, "⚠ 前方障碍 %.0fm · 自动左绕 ◀", closestDist);
            if (!userSteeringLat) {
                float step = 9.5f * urgency;
                float nextYaw = curYaw - step;
                mc.player.setYaw(nextYaw);
                obstacleLastSetYaw = nextYaw;
            }
        } else {
            if (obstacleDrivingClimb && mc.options != null && !fighterDrivingHeight && !voidDrivingClimb) {
                mc.options.jumpKey.setPressed(Input.isPressed(mc.options.jumpKey));
                obstacleDrivingClimb = false;
            }
            obstacleAvoidHint = String.format(Locale.ROOT, "⚠ 前方障碍 %.0fm · 自动右绕 ▶", closestDist);
            if (!userSteeringLat) {
                float step = 9.5f * urgency;
                float nextYaw = curYaw + step;
                mc.player.setYaw(nextYaw);
                obstacleLastSetYaw = nextYaw;
            }
        }
    }

    /** Volumetric 3-ray clearance probe along a candidate escape yaw/pitch (center + left/right wingtip). */
    private double probeCorridorClearance(Vec3d eye, Vec3d right, float yawDeg, float pitchDeg, double maxDist) {
        Vec3d dir = Vec3d.fromPolar(pitchDeg, yawDeg).normalize();
        double minClear = maxDist + 10.0;
        Vec3d[] pts = { eye, eye.add(right.multiply(-0.65)), eye.add(right.multiply(0.65)) };
        for (Vec3d p : pts) {
            HitResult hr = mc.world.raycast(new RaycastContext(
                p, p.add(dir.multiply(maxDist)),
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player
            ));
            if (hr.getType() == HitResult.Type.BLOCK) {
                double d = p.distanceTo(hr.getPos());
                if (d < minClear) minClear = d;
            }
        }
        return minClear;
    }

    /** Spawns dramatic Fighter-Jet afterburner flames, electric wingtip vortices, and Mach shockwave rings! */
    private void spawnJetAfterburnerParticles(Vec3d leftPt, Vec3d rightPt, Vec3d centerPt,
                                              double rightX, double rightZ, double backX, double backZ) {
        if (mc.world == null) return;
        double jetPush = 0.28;
        // 1) Center supersonic blue-gold jet afterburner exhaust
        for (int i = 0; i < 3; i++) {
            double jx = (Math.random() - 0.5) * 0.18;
            double jy = (Math.random() - 0.5) * 0.18;
            double jz = (Math.random() - 0.5) * 0.18;
            mc.world.addParticleClient(ParticleTypes.SOUL_FIRE_FLAME, true, false,
                centerPt.x + jx, centerPt.y + jy, centerPt.z + jz,
                backX * jetPush + jx * 0.3, jy * 0.25, backZ * jetPush + jz * 0.3);
        }
        mc.world.addParticleClient(ParticleTypes.FLAME, true, false,
            centerPt.x, centerPt.y, centerPt.z, backX * 0.22, 0.0, backZ * 0.22);
        mc.world.addParticleClient(ParticleTypes.FIREWORK, true, false,
            centerPt.x, centerPt.y, centerPt.z, backX * 0.35, (Math.random() - 0.5) * 0.08, backZ * 0.35);

        // 2) Twin wingtip aerodynamic condensation vortices (spiraling white/electric sparks)
        double spin = (mc.player.age * 0.9);
        double vySpin = Math.sin(spin) * 0.08;
        double vrSpin = Math.cos(spin) * 0.08;
        mc.world.addParticleClient(ParticleTypes.END_ROD, true, false,
            leftPt.x, leftPt.y, leftPt.z, -rightX * vrSpin, vySpin, -rightZ * vrSpin);
        mc.world.addParticleClient(ParticleTypes.END_ROD, true, false,
            rightPt.x, rightPt.y, rightPt.z, rightX * vrSpin, -vySpin, rightZ * vrSpin);
        mc.world.addParticleClient(ParticleTypes.CLOUD, true, false,
            leftPt.x, leftPt.y, leftPt.z, backX * 0.05, 0.0, backZ * 0.05);
        mc.world.addParticleClient(ParticleTypes.CLOUD, true, false,
            rightPt.x, rightPt.y, rightPt.z, backX * 0.05, 0.0, backZ * 0.05);

        // 3) Expanding Mach Shockwave Cone Ring every 5 ticks at >= 28 m/s!
        if (smoothedSpeedBps >= 28.0 && (mc.player.age % 5 == 0)) {
            int ringPts = 14;
            double ringR = 0.75;
            for (int k = 0; k < ringPts; k++) {
                double a = (2.0 * Math.PI * k) / ringPts;
                double ca = Math.cos(a);
                double sa = Math.sin(a);
                double px = centerPt.x + rightX * ca * ringR;
                double py = centerPt.y + sa * ringR;
                double pz = centerPt.z + rightZ * ca * ringR;
                mc.world.addParticleClient(k % 2 == 0 ? ParticleTypes.END_ROD : ParticleTypes.ELECTRIC_SPARK,
                    true, false, px, py, pz, rightX * ca * 0.14, sa * 0.14, rightZ * ca * 0.14);
            }
        }
    }

    /** Finds a safe (non-explosive, 0 self-damage) Firework Rocket in offhand (-2) or hotbar (0..8), or -1 if none. */
    private int findSafeHotbarRocket() {
        if (mc.player == null) return -1;
        if (isSafeJetRocket(mc.player.getOffHandStack())) return -2;
        var inv = mc.player.getInventory();
        for (int i = 0; i < 9; i++) {
            if (isSafeJetRocket(inv.getStack(i))) return i;
        }
        return -1;
    }

    private boolean isSafeJetRocket(ItemStack stack) {
        if (stack.isEmpty() || !stack.isOf(Items.FIREWORK_ROCKET)) return false;
        FireworksComponent fw = stack.get(DataComponentTypes.FIREWORKS);
        return fw == null || fw.explosions().isEmpty();
    }

    private void renderWingtipTrail3D(Render3DEvent event, Deque<Vec3d> trail, int wingSide) {
        int n = trail.size();
        if (n < 2) return;
        boolean combatOrange = isCombatOrangeActive();
        java.util.ArrayList<Vec3d> pts = new java.util.ArrayList<>(n + 1);
        pts.addAll(trail);
        // Smoothly bridge the tip to the player's live tickDelta Elytra wingtip position
        if (mc.player != null && mc.player.isGliding() && smoothedSpeedBps >= 8.0) {
            double px = MathHelper.lerp(event.tickDelta, mc.player.lastX, mc.player.getX());
            double py = MathHelper.lerp(event.tickDelta, mc.player.lastY, mc.player.getY()) + 0.34;
            double pz = MathHelper.lerp(event.tickDelta, mc.player.lastZ, mc.player.getZ());
            Vec3d vel3 = getRealVelocity(mc.player);
            Vec3d fwd = (vel3.lengthSquared() > 0.01) ? vel3.normalize() : mc.player.getRotationVector().normalize();
            Vec3d worldUp = Math.abs(fwd.y) > 0.92 ? new Vec3d(1.0, 0.0, 0.0) : new Vec3d(0.0, 1.0, 0.0);
            Vec3d rightV = fwd.crossProduct(worldUp).normalize();
            Vec3d livePt = new Vec3d(px, py, pz).subtract(fwd.multiply(0.32)).add(rightV.multiply(wingSide * 0.62));
            if (livePt.squaredDistanceTo(pts.get(pts.size() - 1)) < 64.0) {
                pts.add(livePt);
            }
        }
        int total = pts.size();
        Vec3d prev = null;
        for (int idx = 0; idx < total; idx++) {
            Vec3d pt = pts.get(idx);
            if (prev != null && prev.squaredDistanceTo(pt) < 100.0) {
                float t = (float) idx / (float) (total - 1); // 0 = oldest tail, 1 = freshest wingtip
                float fade = (float) Math.pow(t, 1.35);
                int coreAlpha = MathHelper.clamp((int) (fade * 255.0f), 24, 255);
                int glowAlpha = MathHelper.clamp((int) (fade * 205.0f), 14, 215);

                // Crisp, clean single glide line per Elytra wingtip
                Color coreCol = combatOrange
                    ? new Color(255, (int) (215 + 40 * t), (int) (130 + 115 * t), coreAlpha)
                    : new Color((int) (210 + 45 * t), 252, 255, coreAlpha);
                Color edgeCol = combatOrange
                    ? new Color(255, 148, 32, glowAlpha)
                    : new Color(40, 232, 255, glowAlpha);

                event.renderer.line(prev.x, prev.y, prev.z, pt.x, pt.y, pt.z, coreCol);
                event.renderer.line(prev.x, prev.y + 0.022, prev.z, pt.x, pt.y + 0.022, pt.z, edgeCol);
                event.renderer.line(prev.x, prev.y - 0.022, prev.z, pt.x, pt.y - 0.022, pt.z, edgeCol);
            }
            prev = pt;
        }
    }

    /** Returns true ONLY for airborne / gliding enemies (never ground/walking targets). */
    private boolean isAirborneEnemy(LivingEntity target) {
        if (target.isGliding()) return true;
        if (target.isOnGround() || target.isTouchingWater()) return false;
        if (mc.world == null) return false;
        BlockPos pos = target.getBlockPos();
        return mc.world.getBlockState(pos.down(1)).isAir() && mc.world.getBlockState(pos.down(2)).isAir();
    }

    /** Renders 3 cascading 3D holographic Ghost Silhouettes ("虚影") + curved escape trajectory arc ahead of an airborne enemy! */
    private void renderAirEscapeGhost3D(Render3DEvent event, LivingEntity target, Box currentBox, boolean isLocked) {
        Vec3d vel = smoothedEnemyVel.getOrDefault(target.getId(), getRealVelocity(target));
        if (vel.lengthSquared() < 0.004) {
            // Fallback to enemy's look direction while gliding/hovering so ghosts remain clearly visible between server packets!
            if (target.isGliding()) {
                vel = target.getRotationVector().normalize().multiply(0.95);
            } else {
                return;
            }
        }

        Vec3d baseCenter = currentBox.getCenter();
        // 1) Draw glowing curved predicted escape trajectory arc (12 smooth segments out to 16 ticks = 0.8s)
        Vec3d prevPt = baseCenter;
        int arcSteps = 12;
        double maxTicks = 16.0;
        for (int s = 1; s <= arcSteps; s++) {
            double t = (maxTicks * s) / arcSteps;
            Vec3d off = (isLocked ? predictTargetOffset(target, t) : vel.multiply(t));
            if (off.lengthSquared() < 0.01) off = vel.multiply(t);
            Vec3d pt = baseCenter.add(off);
            float frac = 1.0f - (float) s / (float) arcSteps;
            int a = MathHelper.clamp((int) (frac * (isLocked ? 175.0f : 135.0f)), 28, 185);
            Color arcCol = isLocked
                ? new Color((int) (55 + 175 * (1.0f - frac)), (int) (240 * frac + 95 * (1.0f - frac)), 255, a)
                : new Color(255, (int) (190 * frac + 100 * (1.0f - frac)), 60, a);
            event.renderer.line(prevPt.x, prevPt.y, prevPt.z, pt.x, pt.y, pt.z, arcCol);
            prevPt = pt;
        }

        // 2) Project 3 translucent 3D Ghost Silhouettes (torso + outstretched Elytra wings!) at 5, 10, 16 ticks
        double[] ghostTicks = isLocked ? new double[] { 5.0, 10.0, 16.0 } : new double[] { 7.0, 14.0 };
        float yawRad = (float) Math.atan2(vel.z, vel.x) - (float) (Math.PI / 2.0);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);
        double backX = Math.sin(yawRad);
        double backZ = -Math.cos(yawRad);

        for (int g = 0; g < ghostTicks.length; g++) {
            double t = ghostTicks[g];
            Vec3d off = (isLocked ? predictTargetOffset(target, t) : vel.multiply(t));
            if (off.lengthSquared() < 0.01) off = vel.multiply(t);
            Box ghostBody = currentBox.offset(off.x, off.y, off.z);
            Vec3d gc = ghostBody.getCenter();

            float fade = 1.0f - (g * 0.24f);
            int lineAlpha = MathHelper.clamp((int) ((isLocked ? 168 : 132) * fade), 42, 178);
            int fillAlpha = MathHelper.clamp((int) ((isLocked ? 30 : 22) * fade), 8, 36);

            Color lineCol;
            Color fillCol;
            if (isLocked) {
                if (g == 0) {
                    lineCol = new Color(40, 245, 255, lineAlpha);
                    fillCol = new Color(40, 245, 255, fillAlpha);
                } else if (g == 1) {
                    lineCol = new Color(125, 175, 255, lineAlpha);
                    fillCol = new Color(125, 175, 255, fillAlpha);
                } else {
                    lineCol = new Color(210, 95, 255, lineAlpha);
                    fillCol = new Color(210, 95, 255, fillAlpha);
                }
            } else {
                lineCol = new Color(255, 175, 45, lineAlpha);
                fillCol = new Color(255, 175, 45, fillAlpha);
            }

            // Translucent holographic torso silhouette
            event.renderer.box(ghostBody, fillCol, lineCol, ShapeMode.Both, 0);

            // Holographic outstretched Elytra wing-delta silhouette (clearly looks like a flying ghost!)
            double wingSpan = 1.15;
            double wingSweep = 0.75;
            Vec3d nose = new Vec3d(gc.x - backX * 0.35, gc.y + 0.08, gc.z - backZ * 0.35);
            Vec3d lWing = new Vec3d(gc.x - rightX * wingSpan + backX * wingSweep, gc.y - 0.05, gc.z - rightZ * wingSpan + backZ * wingSweep);
            Vec3d rWing = new Vec3d(gc.x + rightX * wingSpan + backX * wingSweep, gc.y - 0.05, gc.z + rightZ * wingSpan + backZ * wingSweep);
            Vec3d tail = new Vec3d(gc.x + backX * 0.55, gc.y, gc.z + backZ * 0.55);

            event.renderer.line(nose.x, nose.y, nose.z, lWing.x, lWing.y, lWing.z, lineCol);
            event.renderer.line(nose.x, nose.y, nose.z, rWing.x, rWing.y, rWing.z, lineCol);
            event.renderer.line(lWing.x, lWing.y, lWing.z, tail.x, tail.y, tail.z, lineCol);
            event.renderer.line(rWing.x, rWing.y, rWing.z, tail.x, tail.y, tail.z, lineCol);
            event.renderer.line(lWing.x, lWing.y, lWing.z, rWing.x, rWing.y, rWing.z, new Color(lineCol.r, lineCol.g, lineCol.b, lineAlpha / 2));
        }
    }

    /** Computes real-time tactical intent alert for the locked target (returns {label, hexArgb} or null). */
    private String[] detectEnemyIntent(LivingEntity target) {
        if (target == null || !target.isAlive()) return null;
        ItemStack main = target.getMainHandStack();
        ItemStack off = target.getOffHandStack();
        String mainPath = main.isEmpty() ? "" : Registries.ITEM.getId(main.getItem()).getPath();
        String offPath = off.isEmpty() ? "" : Registries.ITEM.getId(off.getItem()).getPath();

        // 1. Enemy jousting with Spear right at you (highest threat!)
        if ((mainPath.contains("spear") || offPath.contains("spear")) && target.isUsingItem()) {
            return new String[] { "⚠ 敌方举矛对冲!", "FFFF2E44" };
        }
        // 2. Enemy eating Enchanted Golden Apple / Golden Apple
        if (target.isUsingItem() && (main.isOf(Items.ENCHANTED_GOLDEN_APPLE) || off.isOf(Items.ENCHANTED_GOLDEN_APPLE))) {
            return new String[] { "⚠ 敌方吃附魔金苹果!", "FFFF55FF" };
        }
        if (target.isUsingItem() && (main.isOf(Items.GOLDEN_APPLE) || off.isOf(Items.GOLDEN_APPLE))) {
            return new String[] { "⚠ 敌方吃金苹果回血!", "FFFFD84A" };
        }
        // 3. Enemy suddenly folded Elytra mid-air to drop & ground-fight
        if (System.currentTimeMillis() - targetFoldedElytraMs < 2200L) {
            return new String[] { "⚠ 敌方收翅急速下坠!", "FF45E8FF" };
        }
        // 4. Enemy drawing Bow or Crossbow
        if (target.isUsingItem() && (main.isOf(Items.BOW) || main.isOf(Items.CROSSBOW) || off.isOf(Items.BOW) || off.isOf(Items.CROSSBOW))) {
            return new String[] { "⚠ 敌方拉弓瞄准!", "FFFFA830" };
        }
        // 5. High-threat PvP item swaps (Mace, End Crystal, Wind Charge, Ender Pearl)
        if (main.isOf(Items.MACE)) {
            return new String[] { "⚠ 敌方切重锤砸击!", "FFFF5252" };
        }
        if (main.isOf(Items.END_CRYSTAL) || off.isOf(Items.END_CRYSTAL)) {
            return new String[] { "⚠ 敌方切末影水晶!", "FFFF60E8" };
        }
        if (main.isOf(Items.WIND_CHARGE) || off.isOf(Items.WIND_CHARGE)) {
            return new String[] { "⚠ 敌方切风弹机动!", "FF80F0FF" };
        }
        if (main.isOf(Items.ENDER_PEARL) || off.isOf(Items.ENDER_PEARL)) {
            return new String[] { "⚠ 敌方准备丢珍珠!", "FF50FFB8" };
        }
        return null;
    }

    /** Renders sleek 3D tactical corner brackets on all 8 corners of a bounding box (no messy clutter). */
    private void drawCornerBox(Render3DEvent event, Box b, Color col) {
        double lx = Math.min(0.28, (b.maxX - b.minX) * 0.30);
        double ly = Math.min(0.32, (b.maxY - b.minY) * 0.25);
        double lz = Math.min(0.28, (b.maxZ - b.minZ) * 0.30);

        double[] xs = { b.minX, b.maxX };
        double[] ys = { b.minY, b.maxY };
        double[] zs = { b.minZ, b.maxZ };

        for (int ix = 0; ix < 2; ix++) {
            double x = xs[ix];
            double dx = (ix == 0) ? lx : -lx;
            for (int iy = 0; iy < 2; iy++) {
                double y = ys[iy];
                double dy = (iy == 0) ? ly : -ly;
                for (int iz = 0; iz < 2; iz++) {
                    double z = zs[iz];
                    double dz = (iz == 0) ? lz : -lz;
                    event.renderer.line(x, y, z, x + dx, y, z, col);
                    event.renderer.line(x, y, z, x, y + dy, z, col);
                    event.renderer.line(x, y, z, x, y, z + dz, col);
                }
            }
        }
    }

    /** Renders both the Aircraft Attitude HUD (pitch ladder, angle, airspeed, altitude) and the 2D Combat Card. */
    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (mc.player == null || mc.world == null || event.drawContext == null || mc.options.hudHidden) return;
        DrawContext ctx = event.drawContext;
        int sw = ctx.getScaledWindowWidth();
        int sh = ctx.getScaledWindowHeight();

        // Frame-rate-independent dt (seconds) for silky-smooth 144/240 FPS animations
        long nowNanos = System.nanoTime();
        double dtSec = (lastRender2DNanos == 0L) ? 0.016 : MathHelper.clamp((nowNanos - lastRender2DNanos) / 1_000_000_000.0, 0.001, 0.05);
        lastRender2DNanos = nowNanos;
        lastFrameDtSec = dtSec;

        // --- A00. Pursuit-Mode Peripheral Background Dimming (smoothly fades outer scenery so locked target pops out!) ---
        boolean inPursuitFocus = mc.player.isGliding() && autoLockThrust.get() && currentTarget != null && currentTarget.isAlive();
        float targetDim = inPursuitFocus ? 1.0f : 0.0f;
        float dimLerp = (float) (1.0 - Math.exp(-dtSec * (inPursuitFocus ? 6.5 : 5.5)));
        pursuitDimAlpha += (targetDim - pursuitDimAlpha) * dimLerp;
        if (pursuitDimAlpha > 0.01f) {
            renderPursuitFocusDim2D(ctx, sw, sh, pursuitDimAlpha);
        }

        // --- A0. Supersonic 2D Cockpit Radial Airflow Lines (>=18 m/s while gliding) ---
        if (showSpeedLines.get() && mc.player.isGliding() && smoothedSpeedBps >= 18.0) {
            renderSupersonicSpeedLines2D(sw, sh);
        }

        // --- A0b. Dynamic High-G Outer-Edge Vignette (>=4.0G while gliding, never blocks center view!) ---
        if (mc.player.isGliding() && smoothedGForce >= 4.0) {
            renderGForceVignette2D(ctx, sw, sh);
        }

        // --- A0c. Self-Damage Red Hexagonal Honeycomb Perimeter Impact Ring + Low-HP "战机受损" Alert ---
        renderSelfDamageAlerts2D(ctx, sw, sh);

        long nowFrameMs = System.currentTimeMillis();
        long landAgeEarly = nowFrameMs - landingShutdownStartMs;
        boolean landingHoldOrCollapse = !mc.player.isGliding() && takeoffBootAnim.get() && landingShutdownStartMs > 0L && landAgeEarly >= 0L && landAgeEarly < 1120L;

        // --- A. Fire-Control Radar 2D Overlay (FLIGHT ONLY + brief touchdown hold!) ---
        if (autoLockThrust.get() && (mc.player.isGliding() || (landingHoldOrCollapse && landAgeEarly < 220L))) {
            renderFireControlRadar2D(ctx, sw, sh, event.tickDelta);
        }

        // --- A2. Permanent Green Wingman ([F]) Markers & 5s C-Hold Authorization Bar ---
        renderWingmen2D(ctx, sw, sh, event.tickDelta);

        // --- B. Bottom-Right Dynamic Color-Shifting Status HUD (FLIGHT ONLY + seamless touchdown hold/collapse!) ---
        if (showStatusPanel.get() && (mc.player.isGliding() || (landingHoldOrCollapse && landAgeEarly < 460L))) {
            if (landingHoldOrCollapse && landAgeEarly >= 220L) {
                float st = (landAgeEarly - 220.0f) / 240.0f;
                float sScaleY = Math.max(0.04f, 1.0f - 0.96f * st * st);
                ctx.getMatrices().pushMatrix();
                ctx.getMatrices().translate(sw - 80.0f, sh - 22.0f);
                ctx.getMatrices().scale(1.0f, sScaleY);
                ctx.getMatrices().translate(-(sw - 80.0f), -(sh - 22.0f));
                renderBottomRightStatusHud(ctx, sw, sh);
                ctx.getMatrices().popMatrix();
            } else {
                renderBottomRightStatusHud(ctx, sw, sh);
            }
        }

        // --- B0. Bottom-Left Real Aircraft Attitude Indicator (ADI / 战机斜度姿态仪, stays intact during touchdown hold!) ---
        if (showAttitudeBall.get() && (mc.player.isGliding() || (landingHoldOrCollapse && landAgeEarly < 460L))) {
            if (landingHoldOrCollapse && landAgeEarly >= 220L) {
                float at = (landAgeEarly - 220.0f) / 240.0f;
                float aScaleY = Math.max(0.04f, 1.0f - 0.96f * at * at);
                ctx.getMatrices().pushMatrix();
                ctx.getMatrices().translate(43.0f, sh - 49.0f);
                ctx.getMatrices().scale(1.0f, aScaleY);
                ctx.getMatrices().translate(-43.0f, -(sh - 49.0f));
                renderAttitudeIndicator2D(ctx, sw, sh);
                ctx.getMatrices().popMatrix();
            } else {
                renderAttitudeIndicator2D(ctx, sw, sh);
            }
        }

        // --- B1. Top-Right Fighter-Jet Oil Drum Fuel Gauge (Elytra Durability = 油量%) ---
        if (showElytraFuel.get()) {
            renderElytraFuelGauge2D(ctx, sw, sh);
        }

        // --- B1b. Top-Right Totem of Undying Remaining Counter ---
        if (showTotemCounter.get()) {
            renderTotemCounter2D(ctx, sw, sh);
        }

        // --- B1c. Ultra-Compact Top-Right Wingman ([F]) Status Card right below Totem (max 5, tiny screen footprint!) ---
        if (!wingmanWhitelist.get().isEmpty()) {
            renderWingmanRosterCard2D(ctx, sw, sh);
        }

        // --- B2. Fighter-Jet RWR Warnings (Rear Threat, Real GPWS Break-X PULL UP, Low Fuel) ---
        if (rwrWarnings.get()) {
            renderRwrWarnings2D(ctx, sw, sh);
        }

        // --- B3. High-End Tactical Totem Pop Banner ---
        if (showTotemPopBanner.get()) {
            renderTotemPopBanner2D(ctx, sw, sh);
        }

        // --- B4. Hit Marker & Floating Damage Numbers ---
        renderHitEffects2D(ctx, sw, sh);

        // --- C. Fighter-Jet Cockpit HUD (with Iron-Man Hexagonal Honeycomb Power-On / Weapons-Hot / Retract Animations!) ---
        long nowBootMs = System.currentTimeMillis();
        long weaponsAge = nowBootMs - weaponsHotBootStartMs;
        long coolAge = nowBootMs - weaponsCoolStartMs;
        boolean weaponsHoneycombActive = mc.player.isGliding() && takeoffBootAnim.get() && weaponsHotBootStartMs > 0L && weaponsAge >= 0L && weaponsAge < 1050L;
        boolean coolHoneycombActive = mc.player.isGliding() && !weaponsHoneycombActive && takeoffBootAnim.get() && weaponsCoolStartMs > 0L && coolAge >= 0L && coolAge < 1050L;

        if (showFlightHud.get() && (!flightHudOnlyGliding.get() || mc.player.isGliding())) {
            long bootAge = nowBootMs - takeoffBootStartMs;
            boolean bootingHud = takeoffBootAnim.get() && takeoffBootStartMs > 0L && bootAge >= 0L && bootAge < 520L;
            boolean weaponsPulseHud = weaponsHoneycombActive && weaponsAge < 420L;
            boolean coolPulseHud = coolHoneycombActive && coolAge < 420L;
            if (bootingHud || weaponsPulseHud || coolPulseHud) {
                float hudScale;
                if (bootingHud) {
                    float t = bootAge / 520.0f;
                    float ease = 1.0f - (1.0f - t) * (1.0f - t) * (1.0f - t);
                    hudScale = 0.35f + 0.65f * ease;
                } else if (weaponsPulseHud) {
                    float t = weaponsAge / 420.0f;
                    float ease = 1.0f - (1.0f - t) * (1.0f - t) * (1.0f - t);
                    hudScale = 0.88f + 0.12f * ease;
                } else {
                    float t = coolAge / 420.0f;
                    float ease = 1.0f - (1.0f - t) * (1.0f - t) * (1.0f - t);
                    hudScale = 1.08f - 0.08f * ease;
                }
                ctx.getMatrices().pushMatrix();
                ctx.getMatrices().translate(sw / 2.0f, sh / 2.0f);
                ctx.getMatrices().scale(hudScale, hudScale);
                ctx.getMatrices().translate(-sw / 2.0f, -sh / 2.0f);
                renderAircraftHud(ctx, sw, sh, event.tickDelta);
                ctx.getMatrices().popMatrix();
            } else {
                renderAircraftHud(ctx, sw, sh, event.tickDelta);
            }

            // Iron-Man J.A.R.V.I.S. Hexagonal Honeycomb Ripple Wave on Takeoff (0.00s -> 1.05s)
            if (!weaponsHoneycombActive && !coolHoneycombActive && takeoffBootAnim.get() && takeoffBootStartMs > 0L && bootAge >= 0L && bootAge < 1050L) {
                renderIronManHoneycombBoot2D(ctx, sw, sh, bootAge, autoLockThrust.get(), false);
            }
        }

        // Combat-Orange Iron-Man Honeycomb Wave when enabling Enemy Lock Mode (Z ON) OR Reverse-Retract Wave when disabling (Z OFF)
        if (weaponsHoneycombActive) {
            renderIronManHoneycombBoot2D(ctx, sw, sh, weaponsAge, true, false);
        } else if (coolHoneycombActive) {
            renderIronManHoneycombBoot2D(ctx, sw, sh, coolAge, false, true);
        }

        // Seamless Touchdown Hold (0..220ms: fighter HUD stays 100% intact!) -> Visor-Collapse Power-Down (220..1120ms)
        if (landingHoldOrCollapse) {
            if (landAgeEarly < 220L) {
                // Keep Fighter-Jet HUD 100% visible at the exact moment of touchdown — ZERO blank gap!
                if (showFlightHud.get() && flightHudOnlyGliding.get()) {
                    renderAircraftHud(ctx, sw, sh, event.tickDelta);
                }
            } else {
                long animAge = landAgeEarly - 220L;
                // Squeeze the still-visible cockpit HUD vertically into the center horizon line during first 420ms
                if (showFlightHud.get() && animAge < 420L) {
                    float lt = animAge / 420.0f;
                    float lEase = lt * lt;
                    float scaleY = Math.max(0.03f, 1.0f - 0.97f * lEase);
                    float scaleX = 1.0f + 0.08f * lEase;
                    ctx.getMatrices().pushMatrix();
                    ctx.getMatrices().translate(sw / 2.0f, sh / 2.0f);
                    ctx.getMatrices().scale(scaleX, scaleY);
                    ctx.getMatrices().translate(-sw / 2.0f, -sh / 2.0f);
                    renderAircraftHud(ctx, sw, sh, event.tickDelta);
                    ctx.getMatrices().popMatrix();
                }
                renderLandingShutdown2D(ctx, sw, sh, animAge);
            }
        }

        // --- D. Tactical Target Combat Card ---
        if (!showCombatUi.get()) return;

        LivingEntity t = (currentTarget != null && currentTarget.isAlive()) ? currentTarget : null;
        if (t == null && hideUiNoTarget.get()) return;

        int panelW = 198;
        int panelH = (t != null) ? 60 : 22;
        int x = MathHelper.clamp((int) Math.round(sw * combatUiX.get() - panelW / 2.0), 4, Math.max(4, sw - panelW - 4));
        int y = MathHelper.clamp((int) Math.round(sh * combatUiY.get() - panelH / 2.0), 4, Math.max(4, sh - panelH - 4));

        // Translucent dark card + crisp thin border
        ctx.fill(x, y, x + panelW, y + panelH, 0xB810141C);
        ctx.fill(x, y, x + panelW, y + 1, 0x55FFFFFF);
        ctx.fill(x, y + panelH - 1, x + panelW, y + panelH, 0x44000000);
        ctx.fill(x + panelW - 1, y, x + panelW, y + panelH, 0x33FFFFFF);

        if (t == null) {
            ctx.fill(x, y, x + 3, y + panelH, 0xFF00D7FF);
            String idle = "长矛辅助就绪 | 等待锁定目标";
            ctx.drawText(mc.textRenderer, idle, x + 9, y + 7, 0xFFD8E6F2, true);
            return;
        }

        double dist = getEyeToHitboxDistance(t);
        boolean inRange = dist <= attackRange.get();
        double dy = t.getBoundingBox().getCenter().y - mc.player.getEyePos().y;
        int accent = inRange ? 0xFF2DFF7D : 0xFF00D7FF;

        // Left accent bar
        ctx.fill(x, y, x + 3, y + panelH, accent);

        // Row 1: Target tag + name + status badge
        String tag;
        int tagCol;
        if (t instanceof PlayerEntity p) {
            tag = p.isGliding() ? "[鞘翅]" : "[玩家]";
            tagCol = p.isGliding() ? 0xFFFFA826 : 0xFFFF75DE;
        } else if (isHostileMob(t)) {
            tag = "[怪物]";
            tagCol = 0xFFFF6060;
        } else {
            tag = "[生物]";
            tagCol = 0xFFFFEA6E;
        }
        String rawName = t.getName().getString();
        if (rawName.length() > 11) rawName = rawName.substring(0, 11) + "..";
        String status = lockPaused ? "⏸ 暂停" : (inRange ? "● 可出矛" : "○ 锁定");
        int statusW = mc.textRenderer.getWidth(status);

        ctx.drawText(mc.textRenderer, tag, x + 8, y + 4, tagCol, true);
        int tagW = mc.textRenderer.getWidth(tag);
        ctx.drawText(mc.textRenderer, rawName, x + 11 + tagW, y + 4, 0xFFFFFFFF, true);
        ctx.drawText(mc.textRenderer, status, x + panelW - statusW - 7, y + 4, lockPaused ? 0xFFFFB84D : accent, true);

        // Row 2: Smooth HP progress bar (+ golden absorption overlay) + exact HP value
        float maxHp = Math.max(1.0f, t.getMaxHealth());
        float abs = Math.max(0.0f, t.getAbsorptionAmount());
        float hp = MathHelper.clamp(t.getHealth(), 0.0f, maxHp);
        float hpRatio = MathHelper.clamp(hp / maxHp, 0.0f, 1.0f);
        int hpBarCol = hpRatio > 0.6f ? 0xFF34E88A : (hpRatio > 0.3f ? 0xFFFFC83D : 0xFFFF4D5A);

        int barX = x + 8;
        int barY = y + 16;
        int barW = panelW - 64;
        int barH = 5;
        ctx.fill(barX, barY, barX + barW, barY + barH, 0x88242B38);
        ctx.fill(barX, barY, barX + Math.round(barW * hpRatio), barY + barH, hpBarCol);
        if (abs > 0.1f) {
            float absRatio = MathHelper.clamp(abs / maxHp, 0.0f, 1.0f);
            ctx.fill(barX, barY + barH - 2, barX + Math.round(barW * absRatio), barY + barH, 0xFFFFD84A);
        }

        String hpText = abs > 0.1f
            ? String.format(Locale.ROOT, "%.0f+%.0f", hp, abs)
            : String.format(Locale.ROOT, "%.1f HP", hp);
        ctx.drawText(mc.textRenderer, hpText, barX + barW + 5, y + 14, abs > 0.1f ? 0xFFFFE066 : 0xFFE8F0F8, true);

        // Row 3: Ultra-compact 6-slot Equipment Strip (0.68x icons) + Target Status Badges on the SAME row!
        EquipmentSlot[] slots = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET,
            EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND
        };
        int eqX = x + 8;
        int eqY = y + 25;
        float iconScale = 0.68f;
        int slotStep = 13;
        for (int i = 0; i < slots.length; i++) {
            int sx = eqX + i * slotStep;
            // Subtle tiny 12x12 slot backdrop
            ctx.fill(sx, eqY, sx + 12, eqY + 12, 0x661C2430);
            ctx.fill(sx, eqY + 11, sx + 12, eqY + 12, 0x44FFFFFF);
            ItemStack st = t.getEquippedStack(slots[i]);
            if (!st.isEmpty()) {
                ctx.getMatrices().pushMatrix();
                ctx.getMatrices().translate(sx + 0.5f, eqY + 0.5f);
                ctx.getMatrices().scale(iconScale, iconScale);
                ctx.drawItem(st, 0, 0);
                ctx.drawStackOverlay(mc.textRenderer, st, 0, 0);
                ctx.getMatrices().popMatrix();
            }
        }

        // Compact Status Badges to the right of the 6 equipment slots (x + 89 .. x + 193)
        int badgeX = eqX + slots.length * slotStep + 4;
        int maxBadgeX = x + panelW - 5;
        java.util.List<String[]> badges = buildCompactTargetStatusBadges(t);
        if (badges.isEmpty()) {
            ctx.drawText(mc.textRenderer, "状态:正常", badgeX, eqY + 2, 0xFF8CA0B8, true);
        } else {
            for (String[] b : badges) {
                String lbl = b[0];
                int bCol = Integer.parseUnsignedInt(b[1], 16);
                int bw = mc.textRenderer.getWidth(lbl) + 4;
                if (badgeX + bw > maxBadgeX) break;
                ctx.fill(badgeX, eqY + 1, badgeX + bw, eqY + 11, (bCol & 0x00FFFFFF) | 0x38000000);
                ctx.drawText(mc.textRenderer, lbl, badgeX + 2, eqY + 2, bCol, true);
                badgeX += bw + 2;
            }
        }

        // Row 4: Distance + Y height diff hint + Spear cooldown
        String dyHint = dy > 0.8 ? "↑空格" : (dy < -0.8 ? "↓Shift" : "平齐");
        int cdPct = Math.round(mc.player.getAttackCooldownProgress(0.0f) * 100.0f);
        String infoLine = String.format(Locale.ROOT, "距 %.1fm | Y %+.1f(%s) | 蓄 %d%%", dist, dy, dyHint, cdPct);
        ctx.drawText(mc.textRenderer, infoLine, x + 8, y + 45, 0xFFB8CCE0, true);
    }

    /** Builds ultra-compact Chinese status badges (combat states + synced potion effects) without bloating the HUD. */
    private java.util.List<String[]> buildCompactTargetStatusBadges(LivingEntity t) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        if (t instanceof PlayerEntity) {
            int pops = totemPops.getOrDefault(t.getUuid(), 0);
            if (pops > 0) out.add(new String[] { "破×" + pops, "FFFFD84A" });
        }
        if (t.isGliding()) out.add(new String[] { "滑翔", "FFFFB03A" });
        if (t.isBlocking()) out.add(new String[] { "举盾", "FF55D6FF" });
        if (t.isUsingItem() && !t.isBlocking()) out.add(new String[] { "用物", "FFFFD84A" });
        if (t.isOnFire()) out.add(new String[] { "着火", "FFFF5A36" });
        if (t.isInvisible()) out.add(new String[] { "隐身", "FFB8C4D4" });
        if (t.isSneaking()) out.add(new String[] { "潜行", "FFA0B8CC" });

        // Also append synced potion effects (short Chinese names)
        for (StatusEffectInstance eff : t.getStatusEffects()) {
            if (out.size() >= 4) break;
            String id = eff.getEffectType().getIdAsString();
            String shortName = switch (id) {
                case "minecraft:strength" -> "力";
                case "minecraft:speed" -> "速";
                case "minecraft:resistance" -> "抗";
                case "minecraft:regeneration" -> "回";
                case "minecraft:fire_resistance" -> "抗火";
                case "minecraft:slow_falling" -> "缓降";
                case "minecraft:weakness" -> "虚弱";
                case "minecraft:slowness" -> "迟缓";
                case "minecraft:poison" -> "毒";
                case "minecraft:wither" -> "凋零";
                case "minecraft:absorption" -> "吸收";
                case "minecraft:invisibility" -> "隐";
                default -> null;
            };
            if (shortName != null) {
                int lvl = eff.getAmplifier() + 1;
                String lbl = (lvl > 1) ? (shortName + lvl) : shortName;
                boolean debuff = id.contains("weak") || id.contains("slowness") || id.contains("poison") || id.contains("wither");
                out.add(new String[] { lbl, debuff ? "FFFF5268" : "FF52FF9A" });
            }
        }
        return out;
    }

    /** Draws a crisp F-22 / Ace Combat style Fighter-Jet Cockpit HUD:
     *  - Top scrolling Compass Heading Tape with enemy bearing caret
     *  - Center Waterline + Gun Pipper + Scrolling Pitch Ladder & Horizon
     *  - Left scrolling Airspeed Tape (SPD + KILL SPD indicator)
     *  - Right scrolling Altitude Tape (ALT + VSI climb/dive rate)
     *  - On-screen 2D Target Lock-On Bracket ([LOCK] / [SHOOT])
     *  - Bottom avionics telemetry strip
     */
    private void renderAircraftHud(DrawContext ctx, int sw, int sh, float tickDelta) {
        int cx = sw / 2;
        int cy = sh / 2;

        double nosePitch = -mc.player.getPitch(); // +deg = climb, -deg = dive
        double curYawDeg = (((mc.player.getYaw()) % 360.0) + 360.0) % 360.0;
        double pxPerDeg = 2.1;
        int ladderHalfH = 56;
        int innerGap = 38;
        int tickLen = 16;

        boolean combatOrange = isCombatOrangeActive();
        SettingColor fc = flightHudColor.get();
        int mainCol = combatOrange ? 0xFFFF941C : ((fc.a << 24) | (fc.r << 16) | (fc.g << 8) | fc.b);
        int dimCol = combatOrange ? 0xCCFF8418 : (((Math.max(90, fc.a * 2 / 3)) << 24) | (fc.r << 16) | (fc.g << 8) | fc.b);
        int faintCol = combatOrange ? 0x66FF7410 : (((Math.max(45, fc.a / 3)) << 24) | (fc.r << 16) | (fc.g << 8) | fc.b);
        int horizonCol = combatOrange ? 0xFFFFCE3A : 0xFF00E5FF;
        int warnCol = 0xFFFF5252;
        int goldCol = 0xFFFFD84A;

        // ============================================================
        // 1. TOP SCROLLING COMPASS HEADING TAPE (HDG + Minecraft +X/-X/+Z/-Z Axes)
        // ============================================================
        int compY = 12;
        int compHalfW = Math.min(136, Math.max(96, sw / 4));
        double compPxPerDeg = 2.4;
        // Subtle dark translucent tape backdrop + crisp 2px baseline
        ctx.fill(cx - compHalfW, compY - 4, cx + compHalfW, compY + 15, 0x66081018);
        ctx.fill(cx - compHalfW, compY + 14, cx + compHalfW, compY + 16, mainCol);
        // End caps
        ctx.fill(cx - compHalfW, compY + 8, cx - compHalfW + 1, compY + 16, mainCol);
        ctx.fill(cx + compHalfW - 1, compY + 8, cx + compHalfW, compY + 16, mainCol);

        int baseDeg = ((int) Math.floor(curYawDeg / 15.0)) * 15;
        for (int off = -60; off <= 75; off += 15) {
            int degVal = ((baseDeg + off) % 360 + 360) % 360;
            double diff = MathHelper.wrapDegrees((float) (degVal - curYawDeg));
            int tx = cx + (int) Math.round(diff * compPxPerDeg);
            if (tx < cx - compHalfW + 6 || tx > cx + compHalfW - 6) continue;

            boolean cardinal = (degVal % 90 == 0);
            boolean major = (degVal % 45 == 0);
            int tickTop = cardinal ? (compY + 6) : (major ? (compY + 8) : (compY + 10));
            ctx.fill(tx, tickTop, tx + (cardinal ? 2 : 1), compY + 15, cardinal ? horizonCol : (major ? mainCol : dimCol));
            if (major) {
                // Exact Minecraft yaw -> world axis mapping: 0=+Z(S), 90=-X(W), 180=-Z(N), 270=+X(E)
                String dirLbl = switch (degVal) {
                    case 0 -> "+Z";
                    case 45 -> "+X+Z";
                    case 90 -> "+X";
                    case 135 -> "+X-Z";
                    case 180 -> "-Z";
                    case 225 -> "-X-Z";
                    case 270 -> "-X";
                    case 315 -> "-X+Z";
                    default -> String.valueOf(degVal);
                };
                int lw = mc.textRenderer.getWidth(dirLbl);
                ctx.drawText(mc.textRenderer, dirLbl, tx - lw / 2, compY - 3, cardinal ? horizonCol : mainCol, true);
            }
        }
        // Larger center digital heading box + center pointer
        String hdgBoxStr = String.format(Locale.ROOT, "%03d°", (int) Math.round(curYawDeg) % 360);
        int hbw = 34;
        ctx.fill(cx - 1, compY + 13, cx + 1, compY + 17, horizonCol);
        ctx.fill(cx - hbw / 2, compY + 17, cx + hbw / 2, compY + 29, 0xB8081018);
        drawBoxOutline(ctx, cx - hbw / 2, compY + 17, hbw, 12, mainCol);
        ctx.drawText(mc.textRenderer, hdgBoxStr, cx - mc.textRenderer.getWidth(hdgBoxStr) / 2, compY + 19, horizonCol, true);

        // Enemy bearing caret on compass tape
        if (currentTarget != null && currentTarget.isAlive()) {
            Vec3d eye = mc.player.getEyePos();
            Vec3d tc = currentTarget.getBoundingBox().getCenter();
            double tYaw = Math.toDegrees(Math.atan2(tc.z - eye.z, tc.x - eye.x)) - 90.0;
            double yawDiff = MathHelper.wrapDegrees((float) (tYaw - mc.player.getYaw()));
            int bx = MathHelper.clamp(cx + (int) Math.round(yawDiff * compPxPerDeg), cx - compHalfW + 3, cx + compHalfW - 3);
            ctx.drawText(mc.textRenderer, "▲", bx - 3, compY + 14, goldCol, true);
        }

        // ============================================================
        // 2. CENTER FIGHTER WATERLINE & GUN PIPPER (-v- + brackets)
        // ============================================================
        // Winged waterline symbol: --\_/--
        ctx.fill(cx - 14, cy, cx - 5, cy + 1, mainCol);
        ctx.fill(cx - 5, cy, cx - 4, cy + 4, mainCol);
        ctx.fill(cx - 4, cy + 3, cx - 1, cy + 4, mainCol);
        ctx.fill(cx, cy, cx + 1, cy + 1, horizonCol); // crisp 1px center dot
        ctx.fill(cx + 2, cy + 3, cx + 5, cy + 4, mainCol);
        ctx.fill(cx + 4, cy, cx + 5, cy + 4, mainCol);
        ctx.fill(cx + 5, cy, cx + 15, cy + 1, mainCol);

        // ============================================================
        // 3. SCROLLING PITCH LADDER (-75° to +75°)
        // ============================================================
        for (int deg = -75; deg <= 75; deg += 15) {
            int y = cy - (int) Math.round((deg - nosePitch) * pxPerDeg);
            if (y < cy - ladderHalfH || y > cy + ladderHalfH) continue;

            if (deg == 0) {
                // Wide glowing 0° Artificial Horizon bar
                ctx.fill(cx - innerGap - 30, y, cx - innerGap + 4, y + 1, horizonCol);
                ctx.fill(cx + innerGap - 4, y, cx + innerGap + 30, y + 1, horizonCol);
                ctx.drawText(mc.textRenderer, "0°", cx + innerGap + 33, y - 4, horizonCol, true);
            } else {
                int len = (deg % 30 == 0) ? tickLen + 6 : tickLen;
                int col = (Math.abs(deg) >= 45) ? 0xFFFFB03A : dimCol;
                int hookDir = (deg > 0) ? 4 : -4;

                if (deg < 0) {
                    // Fighter-jet convention: negative (dive) rungs are DASHED!
                    for (int sx = 0; sx < len; sx += 6) {
                        int seg = Math.min(4, len - sx);
                        ctx.fill(cx - innerGap - sx - seg, y, cx - innerGap - sx, y + 1, col);
                        ctx.fill(cx + innerGap + sx, y, cx + innerGap + sx + seg, y + 1, col);
                    }
                } else {
                    // Positive (climb) rungs are SOLID!
                    ctx.fill(cx - innerGap - len, y, cx - innerGap, y + 1, col);
                    ctx.fill(cx + innerGap, y, cx + innerGap + len, y + 1, col);
                }
                // Horizon-pointing inner hooks
                ctx.fill(cx - innerGap, Math.min(y, y + hookDir), cx - innerGap + 1, Math.max(y, y + hookDir) + 1, col);
                ctx.fill(cx + innerGap, Math.min(y, y + hookDir), cx + innerGap + 1, Math.max(y, y + hookDir) + 1, col);

                if (deg % 30 == 0) {
                    String lbl = (deg > 0 ? "+" : "") + deg;
                    ctx.drawText(mc.textRenderer, lbl, cx + innerGap + len + 4, y - 4, col, true);
                }
            }
        }

        // Target elevation chevron on pitch ladder
        if (currentTarget != null && currentTarget.isAlive()) {
            Vec3d eye = mc.player.getEyePos();
            Vec3d tc = currentTarget.getBoundingBox().getCenter();
            double hDist = Math.hypot(tc.x - eye.x, tc.z - eye.z);
            double targetNosePitch = Math.toDegrees(Math.atan2(tc.y - eye.y, Math.max(hDist, 0.05)));
            int ty = MathHelper.clamp(cy - (int) Math.round((targetNosePitch - nosePitch) * pxPerDeg), cy - ladderHalfH, cy + ladderHalfH);
            ctx.drawText(mc.textRenderer, "◀", cx + innerGap + 2, ty - 4, goldCol, true);
            ctx.drawText(mc.textRenderer, "▶", cx - innerGap - 8, ty - 4, goldCol, true);
        }

        // ============================================================
        // 4. LEFT VERTICAL AIRSPEED TAPE (IAS) + KILL SPEED INDICATOR
        // ============================================================
        int tapeH = 92;
        int tapeTop = cy - tapeH / 2;
        int tapeBot = cy + tapeH / 2;
        int spdX = cx - innerGap - 54;
        ctx.fill(spdX, tapeTop, spdX + 1, tapeBot, dimCol);
        ctx.fill(spdX - 4, tapeTop, spdX + 1, tapeTop + 1, mainCol);
        ctx.fill(spdX - 4, tapeBot - 1, spdX + 1, tapeBot, mainCol);

        double spdPxPerUnit = 3.2;
        int baseSpd = ((int) Math.floor(smoothedSpeedBps / 5.0)) * 5;
        for (int off = -20; off <= 25; off += 5) {
            int sv = baseSpd + off;
            if (sv < 0) continue;
            int ty = cy - (int) Math.round((sv - smoothedSpeedBps) * spdPxPerUnit);
            if (ty < tapeTop + 3 || ty > tapeBot - 3) continue;
            boolean maj = (sv % 10 == 0);
            ctx.fill(spdX - (maj ? 6 : 3), ty, spdX, ty + 1, maj ? mainCol : faintCol);
            if (maj && Math.abs(ty - cy) > 10) {
                String s = String.valueOf(sv);
                ctx.drawText(mc.textRenderer, s, spdX - 9 - mc.textRenderer.getWidth(s), ty - 4, dimCol, true);
            }
        }
        // Center boxed digital Airspeed readout
        boolean killSpd = smoothedSpeedBps >= 18.0;
        int spdBoxCol = killSpd ? horizonCol : mainCol;
        ctx.fill(spdX - 46, cy - 8, spdX - 2, cy + 8, 0xB8081018);
        drawBoxOutline(ctx, spdX - 46, cy - 8, 44, 16, spdBoxCol);
        String spdTxt = String.format(Locale.ROOT, "%.1f", smoothedSpeedBps);
        ctx.drawText(mc.textRenderer, spdTxt, spdX - 42, cy - 4, spdBoxCol, true);
        ctx.drawText(mc.textRenderer, "SPD", spdX - 46, tapeTop - 10, dimCol, true);
        if (killSpd) {
            ctx.drawText(mc.textRenderer, "KILL SPD", spdX - 46, tapeBot + 3, horizonCol, true);
        }
        // Live Fighter-Jet G-Force Load Readout below SPD tape
        boolean highG = smoothedGForce >= 5.8;
        boolean medG = smoothedGForce >= 3.8;
        int gCol = highG ? warnCol : (medG ? goldCol : dimCol);
        String gLine = String.format(Locale.ROOT, "G %.1fG%s", smoothedGForce, highG ? "!" : "");
        ctx.drawText(mc.textRenderer, gLine, spdX - 46, tapeBot + 13, gCol, true);

        // ============================================================
        // 5. RIGHT VERTICAL ALTITUDE TAPE (ALT) + PITCH + VSI
        // ============================================================
        int altX = cx + innerGap + 54;
        ctx.fill(altX, tapeTop, altX + 1, tapeBot, dimCol);
        ctx.fill(altX, tapeTop, altX + 5, tapeTop + 1, mainCol);
        ctx.fill(altX, tapeBot - 1, altX + 5, tapeBot, mainCol);

        double curAlt = mc.player.getY();
        double altPxPerBlock = 2.0;
        int baseAlt = ((int) Math.floor(curAlt / 10.0)) * 10;
        for (int off = -30; off <= 30; off += 10) {
            int av = baseAlt + off;
            int ty = cy - (int) Math.round((av - curAlt) * altPxPerBlock);
            if (ty < tapeTop + 3 || ty > tapeBot - 3) continue;
            boolean maj = (av % 20 == 0);
            ctx.fill(altX, ty, altX + (maj ? 6 : 3), ty + 1, maj ? mainCol : faintCol);
            if (maj && Math.abs(ty - cy) > 10) {
                ctx.drawText(mc.textRenderer, String.valueOf(av), altX + 8, ty - 4, dimCol, true);
            }
        }
        // Center boxed digital Altitude readout
        ctx.fill(altX + 3, cy - 8, altX + 49, cy + 8, 0xB8081018);
        drawBoxOutline(ctx, altX + 3, cy - 8, 46, 16, mainCol);
        String altTxt = String.format(Locale.ROOT, "%d", (int) Math.floor(curAlt));
        ctx.drawText(mc.textRenderer, altTxt, altX + 8, cy - 4, mainCol, true);
        ctx.drawText(mc.textRenderer, "ALT", altX + 3, tapeTop - 10, dimCol, true);

        // Live Pitch angle & Vertical Speed (VSI) below ALT tape
        int pitchCol = Math.abs(nosePitch) > 45.0 ? warnCol : (Math.abs(nosePitch) < 10.0 ? horizonCol : mainCol);
        String pitchLine = String.format(Locale.ROOT, "PIT %+.1f°", nosePitch);
        String vsiLine = String.format(Locale.ROOT, "VSI %+.1f", smoothedVertBps);
        ctx.drawText(mc.textRenderer, pitchLine, altX + 3, tapeBot + 3, pitchCol, true);
        ctx.drawText(mc.textRenderer, vsiLine, altX + 3, tapeBot + 13, dimCol, true);

        // ============================================================
        // 6. BOTTOM COCKPIT AVIONICS TELEMETRY STRIP
        // ============================================================
        String cancelHint = cancelLockKey.get().isSet() ? cancelLockKey.get().toString() : "中键";
        String lockState = lockPaused ? "LOCK:OFF(中键)" : (currentTarget != null ? "LOCK:ON[" + cancelHint + "取消]" : "SCAN");
        String fighterState = wAngleFlight.get() ? "战机:ON" : "战机:OFF";
        String strip = "[ " + fighterState + " | " + lockState + " ]";
        int stripW = mc.textRenderer.getWidth(strip);
        int stripCol = wAngleFlight.get() ? horizonCol : (lockPaused ? 0xFFFFB03A : mainCol);
        ctx.drawText(mc.textRenderer, strip, cx - stripW / 2, cy + ladderHalfH + 8, stripCol, true);
    }

    /** Always-on Fire-Control 2D Radar Overlay:
     *  - Shows ALL valid targets currently inside your screen in ORANGE boxes
     *  - Shows live 1.5s gaze acquisition countdown bar
     *  - Turns RED ROTATING square frame once locked (>= 1.5s)
     *  - Keeps tracking locked target off-screen with RED edge directional arrow
     */
    private void renderFireControlRadar2D(DrawContext ctx, int sw, int sh, float tickDelta) {
        int cx = sw / 2;
        int cy = sh / 2;
        double scaleFac = mc.getWindow().getScaleFactor();
        double maxRadarRange = Math.max(lockRange.get(), hitboxRange.get());

        // 1) Draw ORANGE selectable boxes for ALL valid targets currently inside the screen
        for (Entity e : mc.world.getEntities()) {
            if (!isValidEntity(e, true)) continue;
            LivingEntity cand = (LivingEntity) e;
            if (currentTarget != null && cand.getId() == currentTarget.getId()) continue;
            double d = getEyeToHitboxDistance(cand);
            if (d > maxRadarRange) continue;

            double ex = MathHelper.lerp(tickDelta, cand.lastX, cand.getX());
            double ey = MathHelper.lerp(tickDelta, cand.lastY, cand.getY()) + cand.getHeight() * 0.5;
            double ez = MathHelper.lerp(tickDelta, cand.lastZ, cand.getZ());
            projTemp2d.set(ex, ey, ez);
            if (!NametagUtils.to2D(projTemp2d, 1.0, false)) continue;

            int sx = (int) Math.round(projTemp2d.x / scaleFac);
            int sy = (int) Math.round(projTemp2d.y / scaleFac);
            if (sx < 6 || sx > sw - 6 || sy < 6 || sy > sh - 6) continue;

            boolean isAcquiring = acquiringTarget != null && acquiringTarget.getId() == cand.getId();
            double acqPct = 0.0;
            double reqSec = 1.5;
            if (isAcquiring) {
                reqSec = Math.max(0.1, getRequiredGazeSeconds(cand));
                acqPct = MathHelper.clamp(gazeAccumSec / reqSec, 0.0, 1.0);
            }
            int orangeCol = isAcquiring ? (acqPct > 0.72 ? 0xFFFF5828 : 0xFFFFB820) : 0xFFFF8C00;
            // Contracting tactical brackets while acquiring (22px -> 11px)
            int r = isAcquiring ? (int) Math.round(22.0 - 11.0 * acqPct) : 11;
            int arm = isAcquiring ? 6 : 5;
            int thick = (isAcquiring && acqPct > 0.55) ? 2 : 1;
            // Crisp ORANGE corner brackets for every on-screen target
            ctx.fill(sx - r, sy - r, sx - r + arm, sy - r + thick, orangeCol);
            ctx.fill(sx - r, sy - r, sx - r + thick, sy - r + arm, orangeCol);
            ctx.fill(sx + r - arm, sy - r, sx + r, sy - r + thick, orangeCol);
            ctx.fill(sx + r - thick, sy - r, sx + r, sy - r + arm, orangeCol);
            ctx.fill(sx - r, sy + r - thick, sx - r + arm, sy + r, orangeCol);
            ctx.fill(sx - r, sy + r - arm, sx - r + thick, sy + r, orangeCol);
            ctx.fill(sx + r - arm, sy + r - thick, sx + r, sy + r, orangeCol);
            ctx.fill(sx + r - thick, sy + r - arm, sx + r, sy + r, orangeCol);

            if (isAcquiring) {
                // Circular radial gaze-lock progress arc around the target (0° -> 360°)
                double fbxA = projTemp2d.x;
                double fbyA = projTemp2d.y;
                double arcR = (r + 3.5) * scaleFac;
                int totalSegs = 28;
                int litSegs = Math.max(1, (int) Math.round(totalSegs * acqPct));
                Color trackCol = new Color(255, 145, 30, 75);
                Color progCol = new Color(255, (int) (185 - 115 * acqPct), 30, 245);
                Renderer2D.COLOR.begin();
                for (int k = 0; k < totalSegs; k++) {
                    double a1 = -Math.PI / 2.0 + (2.0 * Math.PI * k) / totalSegs;
                    double a2 = -Math.PI / 2.0 + (2.0 * Math.PI * (k + 1)) / totalSegs;
                    Color segC = (k < litSegs) ? progCol : trackCol;
                    Renderer2D.COLOR.line(
                        fbxA + Math.cos(a1) * arcR, fbyA + Math.sin(a1) * arcR,
                        fbxA + Math.cos(a2) * arcR, fbyA + Math.sin(a2) * arcR,
                        segC
                    );
                }
                Renderer2D.COLOR.render();

                String acqLbl = String.format(Locale.ROOT, "锁定中 %.1fs", Math.max(0.0, reqSec - gazeAccumSec));
                ctx.drawText(mc.textRenderer, acqLbl, sx - mc.textRenderer.getWidth(acqLbl) / 2, sy - r - 12, 0xFFFFC840, true);
            }
        }

        // 2) Draw SILKY-SMOOTH RED ROTATING RETICLE for confirmed locked target (3D world-space smoothing = ZERO lateral/altitude lag!)
        if (currentTarget != null && currentTarget.isAlive()) {
            double rawTx = MathHelper.lerp(tickDelta, currentTarget.lastX, currentTarget.getX());
            double rawTy = MathHelper.lerp(tickDelta, currentTarget.lastY, currentTarget.getY()) + currentTarget.getHeight() * 0.5;
            double rawTz = MathHelper.lerp(tickDelta, currentTarget.lastZ, currentTarget.getZ());
            double dist = getEyeToHitboxDistance(currentTarget);
            boolean inRng = dist <= attackRange.get();

            // Smooth in 3D WORLD SPACE instead of 2D screen space:
            // eliminates 20 TPS multiplayer packet jumps AND completely removes camera-pan / lateral-strafe / altitude lag!
            double dt = lastFrameDtSec;
            double jump3dSq = (rawTx - smoothLock3dX) * (rawTx - smoothLock3dX)
                + (rawTy - smoothLock3dY) * (rawTy - smoothLock3dY)
                + (rawTz - smoothLock3dZ) * (rawTz - smoothLock3dZ);
            if (smoothLockTargetId != currentTarget.getId() || !smoothLockHas3d || jump3dSq > 64.0) {
                smoothLock3dX = rawTx;
                smoothLock3dY = rawTy;
                smoothLock3dZ = rawTz;
                smoothLockRadius = inRng ? 14.5 : 17.5;
                smoothLockTargetId = currentTarget.getId();
                smoothLockHas3d = true;
            } else {
                double posLerp = 1.0 - Math.exp(-dt * 28.0);
                smoothLock3dX += (rawTx - smoothLock3dX) * posLerp;
                smoothLock3dY += (rawTy - smoothLock3dY) * posLerp;
                smoothLock3dZ += (rawTz - smoothLock3dZ) * posLerp;
                double targetRad = inRng ? 14.5 : 17.5;
                double radLerp = 1.0 - Math.exp(-dt * 14.0);
                smoothLockRadius += (targetRad - smoothLockRadius) * radLerp;
            }

            double tx = smoothLock3dX;
            double ty = smoothLock3dY;
            double tz = smoothLock3dZ;
            hudTarget2d.set(tx, ty, tz);
            boolean projected = NametagUtils.to2D(hudTarget2d, 1.0, false);
            int sx = (int) Math.round(hudTarget2d.x / scaleFac);
            int sy = (int) Math.round(hudTarget2d.y / scaleFac);
            boolean onScreen = projected && sx >= 12 && sx <= sw - 12 && sy >= 12 && sy <= sh - 12;

            if (onScreen) {
                // Upgraded Tactical Lock-On Icon (microsecond-smooth nanosecond clock):
                // 0.32s over-scale snap-in (2.2x -> 1.0x) + dual counter-rotating diamonds + 4 inward crosshair lock ticks + center pip
                long nowNano = System.nanoTime();
                long nowLockMs = System.currentTimeMillis();
                double nowSec = nowNano / 1_000_000_000.0;
                float snapAge = MathHelper.clamp((nowLockMs - lockConfirmTimeMs) / 320.0f, 0.0f, 1.0f);
                float snapEase = 1.0f - (1.0f - snapAge) * (1.0f - snapAge) * (1.0f - snapAge);
                double snapScale = (lockConfirmTimeMs > 0L && snapAge < 1.0f) ? (2.20 - 1.20 * snapEase) : 1.0;

                double spinOuter = nowSec * 2.2;
                double spinInner = -nowSec * 3.1;
                double baseR = smoothLockRadius * snapScale * scaleFac;
                double innerR = baseR * 0.60;
                double tickIn = baseR * 0.34;
                double tickOut = baseR * 1.18;
                double fbx = hudTarget2d.x;
                double fby = hudTarget2d.y;

                Color redCol = new Color(255, 36, 52, 255);
                Color redGlow = new Color(255, 115, 70, 225);
                Color goldCol2 = new Color(255, 206, 58, 240);

                Renderer2D.COLOR.begin();
                // 1) Outer clockwise-rotating RED diamond (double-stroke weight)
                double[] vx2 = new double[4];
                double[] vy2 = new double[4];
                for (int k = 0; k < 4; k++) {
                    double a = spinOuter + k * (Math.PI / 2.0);
                    vx2[k] = fbx + Math.cos(a) * baseR;
                    vy2[k] = fby + Math.sin(a) * baseR;
                }
                for (int k = 0; k < 4; k++) {
                    int nk = (k + 1) % 4;
                    Renderer2D.COLOR.line(vx2[k], vy2[k], vx2[nk], vy2[nk], redCol);
                    Renderer2D.COLOR.line(vx2[k] + 1.0, vy2[k] + 1.0, vx2[nk] + 1.0, vy2[nk] + 1.0, redGlow);
                }

                // 2) Inner counter-rotating GOLD/ORANGE diamond
                double[] ivx = new double[4];
                double[] ivy = new double[4];
                for (int k = 0; k < 4; k++) {
                    double a = spinInner + k * (Math.PI / 2.0) + Math.PI / 4.0;
                    ivx[k] = fbx + Math.cos(a) * innerR;
                    ivy[k] = fby + Math.sin(a) * innerR;
                }
                for (int k = 0; k < 4; k++) {
                    int nk = (k + 1) % 4;
                    Renderer2D.COLOR.line(ivx[k], ivy[k], ivx[nk], ivy[nk], goldCol2);
                }

                // 3) 4 Fixed inward-pointing crosshair lock ticks (N/S/E/W)
                Renderer2D.COLOR.line(fbx, fby - tickOut, fbx, fby - tickIn, redCol);
                Renderer2D.COLOR.line(fbx, fby + tickIn, fbx, fby + tickOut, redCol);
                Renderer2D.COLOR.line(fbx - tickOut, fby, fbx - tickIn, fby, redCol);
                Renderer2D.COLOR.line(fbx + tickIn, fby, fbx + tickOut, fby, redCol);
                Renderer2D.COLOR.render();

                // 4) Crisp center lock pip
                ctx.fill(sx - 1, sy - 1, sx + 1, sy + 1, 0xFFFFE040);

                // 5) Compact Spear Contact-Cooldown (0.5s) & Sweet-Spot Micro-Bar below crosshair
                if (isHoldingSpear()) {
                    KineticWeaponComponent kwBar = mc.player.getMainHandStack().get(DataComponentTypes.KINETIC_WEAPON);
                    long cdTotalMs = (kwBar != null ? kwBar.contactCooldownTicks() : 10) * 50L;
                    long cdElapsed = (currentTarget.getId() == lastSpearContactId) ? (nowLockMs - lastSpearContactMs) : cdTotalMs;
                    boolean onCd = cdElapsed >= 0L && cdElapsed < cdTotalMs;
                    double minR = getSpearMinRange();
                    boolean inSweet = !onCd && dist >= minR && dist <= attackRange.get() && isSpearKineticReady();

                    int barW = 54;
                    int bx2 = cx - barW / 2;
                    int by2 = cy + 15;
                    if (onCd) {
                        float pctCd = MathHelper.clamp(cdElapsed / (float) Math.max(1L, cdTotalMs), 0.0f, 1.0f);
                        ctx.fill(bx2, by2, bx2 + barW, by2 + 3, 0xAA160C0C);
                        ctx.fill(bx2, by2, bx2 + (int) Math.round(barW * pctCd), by2 + 3, 0xFFFF5A38);
                        String cdTxt = String.format(Locale.ROOT, "穿刺CD %.1fs", (cdTotalMs - cdElapsed) / 1000.0);
                        ctx.drawText(mc.textRenderer, cdTxt, cx - mc.textRenderer.getWidth(cdTxt) / 2, by2 + 5, 0xFFFF8860, true);
                    } else if (inSweet) {
                        ctx.fill(bx2, by2, bx2 + barW, by2 + 3, 0xFF38FF90);
                        String swTxt = "⚡ 最佳出伤甜点";
                        ctx.drawText(mc.textRenderer, swTxt, cx - mc.textRenderer.getWidth(swTxt) / 2, by2 + 5, 0xFFFFE44D, true);
                    }
                }

                String cancelHint = cancelLockKey.get().isSet() ? cancelLockKey.get().toString() : "中键";
                String kineticHint = getSpearKineticStatusTag();
                double relBps = getRelativeClosingSpeedBps(currentTarget);
                double minRng = getSpearMinRange();
                boolean fireEnvelope = dist >= minRng && dist <= attackRange.get() && relBps >= 7.5 && isSpearKineticReady() && currentTarget.hurtTime <= 2;
                String relTag = relBps >= 7.5
                    ? String.format(Locale.ROOT, "直冲+%.0fm/s", relBps)
                    : (smoothedSpeedBps >= 14.0
                        ? String.format(Locale.ROOT, "侧滑%.0fm/s(对正准星)", relBps)
                        : String.format(Locale.ROOT, "直冲%+.0fm/s(慢)", relBps));
                String prefix = fireEnvelope ? "⚡FIRE" : (dist < minRng ? "过近盲区" : (inRng ? "SHOOT" : "LOCKED"));
                String lockTag = String.format(Locale.ROOT, "%s %.1fm %s %s [%s取消]", prefix, dist, relTag, kineticHint, cancelHint);
                int tagColor = fireEnvelope ? 0xFFFFE040 : (dist < minRng ? 0xFFFF8830 : (relBps >= 7.5 ? 0xFFFF384C : 0xFFFFA830));
                ctx.drawText(mc.textRenderer, lockTag, sx - mc.textRenderer.getWidth(lockTag) / 2, sy - 24, tagColor, true);

                // Side Tactical Readout next to red diamond: Height Delta (▲+12m / ▼-8m) & Time-to-Intercept (TTI 0.6s)
                double dyBlocks = ty - mc.player.getEyeY();
                String altDiffStr = Math.abs(dyBlocks) < 1.0
                    ? "═0m"
                    : String.format(Locale.ROOT, "%s%.0fm", dyBlocks > 0 ? "▲+" : "▼", dyBlocks);
                int altDiffCol = Math.abs(dyBlocks) < 1.0 ? 0xFF68FF98 : (dyBlocks > 0 ? 0xFF60F0FF : 0xFFFFA840);
                int sideX = Math.min(sw - 48, sx + 20);
                ctx.drawText(mc.textRenderer, altDiffStr, sideX, sy - 6, altDiffCol, true);
                if (relBps >= 3.0 && dist > 0.5) {
                    double ttiSec = Math.min(9.9, dist / relBps);
                    String ttiStr = String.format(Locale.ROOT, "TTI %.1fs", ttiSec);
                    int ttiCol = ttiSec <= 0.8 ? 0xFFFFE040 : (ttiSec <= 2.0 ? 0xFFFF8C30 : 0xFFD0DCE8);
                    ctx.drawText(mc.textRenderer, ttiStr, sideX, sy + 4, ttiCol, true);
                }

                // Real-time Enemy Intent Tactical Pill right below the red rotating lock box!
                if (enemyIntentAlerts.get()) {
                    String[] intent = detectEnemyIntent(currentTarget);
                    if (intent != null) {
                        String iText = intent[0];
                        int iCol = Integer.parseUnsignedInt(intent[1], 16);
                        int iw = mc.textRenderer.getWidth(iText);
                        int ix = sx - iw / 2;
                        int iy = sy + 21;
                        ctx.fill(ix - 4, iy - 2, ix + iw + 4, iy + 10, 0xCC120A10);
                        drawBoxOutline(ctx, ix - 4, iy - 2, iw + 8, 12, iCol);
                        ctx.drawText(mc.textRenderer, iText, ix, iy, iCol, true);
                    }
                }
            } else {
                // Target is OFF-SCREEN — keep tracking it and show a RED edge-of-screen directional arrow!
                Vec3d eye = mc.player.getEyePos();
                double tYaw = Math.toDegrees(Math.atan2(tz - eye.z, tx - eye.x)) - 90.0;
                double yawDiff = MathHelper.wrapDegrees((float) (tYaw - mc.player.getYaw()));
                double hDist = Math.hypot(tx - eye.x, tz - eye.z);
                double tPitch = -Math.toDegrees(Math.atan2(ty - eye.y, Math.max(hDist, 0.05)));
                double pitchDiff = tPitch - mc.player.getPitch();

                double angRad = Math.atan2(pitchDiff, yawDiff);
                int pad = 26;
                int ex2 = MathHelper.clamp((int) Math.round(cx + Math.cos(angRad) * (sw / 2.0 - pad)), pad, sw - pad);
                int ey2 = MathHelper.clamp((int) Math.round(cy + Math.sin(angRad) * (sh / 2.0 - pad)), pad + 18, sh - pad);

                String arrow = Math.abs(yawDiff) >= Math.abs(pitchDiff)
                    ? (yawDiff < 0 ? "◀" : "▶")
                    : (pitchDiff < 0 ? "▲" : "▼");
                String offTag = String.format(Locale.ROOT, "%s LOCK %.0fm", arrow, dist);
                int ow = mc.textRenderer.getWidth(offTag);
                int ox = MathHelper.clamp(ex2 - ow / 2, 6, sw - ow - 6);
                ctx.fill(ox - 3, ey2 - 5, ox + ow + 3, ey2 + 7, 0xB820080C);
                drawBoxOutline(ctx, ox - 3, ey2 - 5, ow + 6, 12, 0xFFFF384C);
                ctx.drawText(mc.textRenderer, offTag, ox, ey2 - 3, 0xFFFF4055, true);
            }
        } else if (rememberedLockUuid != null && rememberedLastPos != null) {
            // 3) Target left render distance -> show 2D holographic HUD tag / edge arrow pointing to Last-Known Beacon!
            long remMs = 60000L - (System.currentTimeMillis() - rememberedLockLostMs);
            if (remMs > 0L) {
                double bx = rememberedLastPos.x;
                double by = rememberedLastPos.y;
                double bz = rememberedLastPos.z;
                double bDist = mc.player.getEyePos().distanceTo(rememberedLastPos);
                int remSec = (int) Math.ceil(remMs / 1000.0);
                String shortName = rememberedLockName.length() > 10 ? rememberedLockName.substring(0, 10) + ".." : rememberedLockName;

                hudTarget2d.set(bx, by, bz);
                boolean proj = NametagUtils.to2D(hudTarget2d, 1.0, false);
                int sx = (int) Math.round(hudTarget2d.x / scaleFac);
                int sy = (int) Math.round(hudTarget2d.y / scaleFac);
                boolean onScr = proj && sx >= 14 && sx <= sw - 14 && sy >= 14 && sy <= sh - 14;

                if (onScr) {
                    String bTag = String.format(Locale.ROOT, "⌖ 失踪点:%s %.0fm (%ds)", shortName, bDist, remSec);
                    int bw = mc.textRenderer.getWidth(bTag);
                    int tx2 = MathHelper.clamp(sx - bw / 2, 6, sw - bw - 6);
                    int ty2 = MathHelper.clamp(sy - 16, 14, sh - 16);
                    ctx.fill(tx2 - 4, ty2 - 2, tx2 + bw + 4, ty2 + 10, 0xB8200E08);
                    drawBoxOutline(ctx, tx2 - 4, ty2 - 2, bw + 8, 12, 0xFFFF8830);
                    ctx.drawText(mc.textRenderer, bTag, tx2, ty2, 0xFFFFB848, true);
                } else {
                    Vec3d eye = mc.player.getEyePos();
                    double tYaw = Math.toDegrees(Math.atan2(bz - eye.z, bx - eye.x)) - 90.0;
                    double yawDiff = MathHelper.wrapDegrees((float) (tYaw - mc.player.getYaw()));
                    double hDist = Math.hypot(bx - eye.x, bz - eye.z);
                    double tPitch = -Math.toDegrees(Math.atan2(by - eye.y, Math.max(hDist, 0.05)));
                    double pitchDiff = tPitch - mc.player.getPitch();

                    double angRad = Math.atan2(pitchDiff, yawDiff);
                    int pad = 26;
                    int ex2 = MathHelper.clamp((int) Math.round(cx + Math.cos(angRad) * (sw / 2.0 - pad)), pad, sw - pad);
                    int ey2 = MathHelper.clamp((int) Math.round(cy + Math.sin(angRad) * (sh / 2.0 - pad)), pad + 18, sh - pad);

                    String arrow = Math.abs(yawDiff) >= Math.abs(pitchDiff)
                        ? (yawDiff < 0 ? "◀" : "▶")
                        : (pitchDiff < 0 ? "▲" : "▼");
                    String offTag = String.format(Locale.ROOT, "%s 失踪点 %.0fm", arrow, bDist);
                    int ow = mc.textRenderer.getWidth(offTag);
                    int ox = MathHelper.clamp(ex2 - ow / 2, 6, sw - ow - 6);
                    ctx.fill(ox - 3, ey2 - 5, ox + ow + 3, ey2 + 7, 0xB8201008);
                    drawBoxOutline(ctx, ox - 3, ey2 - 5, ow + 6, 12, 0xFFFF8830);
                    ctx.drawText(mc.textRenderer, offTag, ox, ey2 - 3, 0xFFFFB848, true);
                }
            }
        }
    }

    /** Returns live 1.21.11 Spear KineticWeapon exact damage-window countdown so player never hits with an expired knockback-only window! */
    private String getSpearKineticStatusTag() {
        if (mc.player == null || !isHoldingSpear()) return "";
        KineticWeaponComponent kw = mc.player.getMainHandStack().get(DataComponentTypes.KINETIC_WEAPON);
        if (kw == null) return "";
        if (!mc.player.isUsingItem()) return "[按住右键举矛]";
        int used = mc.player.getItemUseTime();
        int delay = kw.delayTicks();
        int maxDur = kw.damageConditions().map(KineticWeaponComponent.Condition::maxDurationTicks).orElse(60);
        if (used < delay) {
            return String.format(Locale.ROOT, "[蓄力 %.1fs]", (delay - used) / 20.0);
        }
        int remTicks = (delay + maxDur) - used;
        if (remTicks >= 0) {
            return String.format(Locale.ROOT, "[⚡出伤窗 %.1fs]", remTicks / 20.0);
        }
        return "[⚠窗口过期·松手重举]";
    }

    private void drawBoxOutline(DrawContext ctx, int x, int y, int w, int h, int col) {
        ctx.fill(x, y, x + w, y + 1, col);
        ctx.fill(x, y + h - 1, x + w, y + h, col);
        ctx.fill(x, y, x + 1, y + h, col);
        ctx.fill(x + w - 1, y, x + w, y + h, col);
    }

    /** Dynamic color-shifting Fighter & Fire-Control status panel in the bottom-right corner (no chat spam). */
    private void renderBottomRightStatusHud(DrawContext ctx, int sw, int sh) {
        long now = System.currentTimeMillis();
        double tSec = now / 1000.0;

        // Smooth color theme: blazing Combat Orange/Gold when Enemy Lock Mode is ON in flight, dynamic neon cycle otherwise
        boolean combatOrange = isCombatOrangeActive();
        float hue = (float) ((tSec * 0.18) % 1.0);
        float orangePulse = (float) (0.5 + 0.5 * Math.sin(tSec * 4.5));
        int rgbCycle = combatOrange
            ? ((0xFF << 24) | (0xFF << 16) | ((int) (142 + 64 * orangePulse) << 8) | (int) (24 + 34 * orangePulse))
            : hsvToArgb(hue, 0.82f, 1.0f, 255);
        int rgbCycleSoft = combatOrange
            ? 0xFFFFBA42
            : hsvToArgb((hue + 0.14f) % 1.0f, 0.72f, 1.0f, 255);
        int borderCol = combatOrange
            ? 0xDDFF941C
            : hsvToArgb(hue, 0.85f, 1.0f, 210);

        boolean fighterOn = wAngleFlight.get();
        String fighterKeyName = fighterModeKey.get().isSet() ? fighterModeKey.get().toString() : "0";
        String cancelKeyName = cancelLockKey.get().isSet() ? cancelLockKey.get().toString() : "中键";

        String rawApKey = autopilotKey.get().isSet() ? autopilotKey.get().toString() : "·";
        String apKeyName = (rawApKey.equalsIgnoreCase("GRAVE_ACCENT") || rawApKey.equals("`") || rawApKey.equals("~")) ? "·" : rawApKey;
        String line1 = autopilotActive
            ? (currentTarget != null ? ("✈ 自动驾驶: 尾随追踪 [" + apKeyName + "]") : ("✈ 自动驾驶: 巡航前进 [" + apKeyName + "]"))
            : (fighterOn
                ? ("✈ 战机模式: 开启 [" + fighterKeyName + "]")
                : ("✈ 战机模式: 关闭 [" + fighterKeyName + "]"));

        String radarKeyName = radarToggleKey.get().isSet() ? radarToggleKey.get().toString() : "Z";
        String line2;
        int line2Col;
        if (!mc.player.isGliding()) {
            line2 = "◎ 火控雷达: 待机 [起飞后按" + radarKeyName + "切换]";
            line2Col = 0xFF8898AC;
        } else if (!autoLockThrust.get()) {
            line2 = "◎ 火控雷达: 已关闭 [" + radarKeyName + "开启]";
            line2Col = 0xFF8898AC;
        } else if (lockPaused) {
            line2 = "◎ 火控雷达: 已暂停 [中键恢复]";
            line2Col = 0xFFFFB84D;
        } else if (currentTarget != null && currentTarget.isAlive()) {
            String tName = currentTarget.getName().getString();
            if (tName.length() > 10) tName = tName.substring(0, 10) + "..";
            line2 = passBreakTicks > 0
                ? ("◎ 穿插拉距中: " + tName + " [" + cancelKeyName + "取消]")
                : ("◎ 火控锁定: " + tName + " [" + cancelKeyName + "取消]");
            // Pulsing red-magenta alert color when locked
            float pulse = (float) (0.5 + 0.5 * Math.sin(tSec * 7.0));
            int g = (int) (35 + 45 * pulse);
            int b = (int) (55 + 65 * pulse);
            line2Col = (0xFF << 24) | (0xFF << 16) | (g << 8) | b;
        } else if (acquiringTarget != null && acquiringTarget.isAlive()) {
            double rem = Math.max(0.0, getRequiredGazeSeconds(acquiringTarget) - gazeAccumSec);
            line2 = String.format(Locale.ROOT, "◎ 正在锁定: %.1fs...", rem);
            // Pulsing orange-gold color while gazing
            float pulse = (float) (0.5 + 0.5 * Math.sin(tSec * 9.0));
            int g = (int) (145 + 75 * pulse);
            line2Col = (0xFF << 24) | (0xFF << 16) | (g << 8) | 0x20;
        } else if (rememberedLockUuid != null) {
            String mName = rememberedLockName.length() > 10 ? rememberedLockName.substring(0, 10) + ".." : rememberedLockName;
            line2 = "◎ 雷达记忆: " + mName + " [回视野秒重锁]";
            line2Col = 0xFF55E0FF;
        } else {
            line2 = "◎ 火控雷达: 扫描中 [" + radarKeyName + "关闭]";
            line2Col = rgbCycleSoft;
        }

        String obKeyName = obstacleToggleKey.get().isSet() ? obstacleToggleKey.get().toString() : "B";
        String ghKeyName = ghostToggleKey.get().isSet() ? ghostToggleKey.get().toString() : "N";
        String wmKeyName = wingmanAddKey.get().isSet() ? wingmanAddKey.get().toString() : "C";
        String hotkeyLine = String.format(Locale.ROOT, "[%s]战机 [%s]火控 [%s]巡航 [%s]避障:%s [%s]虚影:%s [%s]僚机 [%s]解锁",
            fighterKeyName, radarKeyName, apKeyName,
            obKeyName, obstacleAvoidance.get() ? "开" : "关",
            ghKeyName, airEscapeGhost.get() ? "开" : "关",
            wmKeyName,
            cancelKeyName);

        long noticeAge = now - hudNoticeTimeMs;
        boolean showNotice = !hudNoticeText.isEmpty() && noticeAge >= 0 && noticeAge < 2800L;
        String line3 = showNotice ? ("▸ " + hudNoticeText) : null;

        int maxW = Math.max(mc.textRenderer.getWidth(line1), mc.textRenderer.getWidth(line2));
        maxW = Math.max(maxW, mc.textRenderer.getWidth(hotkeyLine));
        if (line3 != null) maxW = Math.max(maxW, mc.textRenderer.getWidth(line3));

        int padX = 8;
        int padY = 6;
        int boxW = maxW + padX * 2 + 4;
        int boxH = padY * 2 + (line3 != null ? 45 : 34);

        int x = sw - boxW - 8;
        int y = sh - boxH - 8;

        float scale = statusPanelScale.get().floatValue();
        ctx.getMatrices().pushMatrix();
        if (Math.abs(scale - 1.0f) > 0.01f) {
            float anchorX = sw - 8.0f;
            float anchorY = sh - 8.0f;
            ctx.getMatrices().translate(anchorX, anchorY);
            ctx.getMatrices().scale(scale, scale);
            ctx.getMatrices().translate(-anchorX, -anchorY);
        }

        // Translucent dark cockpit glass card + dynamic color-shifting border & left neon bar
        ctx.fill(x, y, x + boxW, y + boxH, 0xB80B1018);
        drawBoxOutline(ctx, x, y, boxW, boxH, borderCol);
        ctx.fill(x, y, x + 3, y + boxH, rgbCycle);

        int line1Col = fighterOn ? rgbCycle : 0xFFAAB8C8;
        ctx.drawText(mc.textRenderer, line1, x + padX + 2, y + padY, line1Col, true);
        ctx.drawText(mc.textRenderer, line2, x + padX + 2, y + padY + 11, line2Col, true);

        // Subtle divider + live Flight Hotkey Legend strip (only visible while flying!)
        ctx.fill(x + padX, y + padY + 21, x + boxW - padX, y + padY + 22, combatOrange ? 0x55FF941C : 0x4460D8FF);
        int hotkeyCol = combatOrange ? 0xFFFFD088 : 0xFFAAD8EE;
        ctx.drawText(mc.textRenderer, hotkeyLine, x + padX + 2, y + padY + 24, hotkeyCol, true);

        if (line3 != null) {
            float fade = noticeAge > 2100L ? MathHelper.clamp((2800L - noticeAge) / 700.0f, 0.0f, 1.0f) : 1.0f;
            int alpha = Math.max(20, (int) (255 * fade));
            int noticeCol = hsvToArgb((hue + 0.35f) % 1.0f, 0.65f, 1.0f, alpha);
            ctx.drawText(mc.textRenderer, line3, x + padX + 2, y + padY + 35, noticeCol, true);
        }
        ctx.getMatrices().popMatrix();
    }

    /** Fighter-Jet RWR Warning System:
     *  1. Rear / blind-spot high-speed enemy approach alert
     *  2. Ground proximity PULL UP alert during fast dives
     *  3. Low Elytra durability alert (<15%)
     */
    private void renderRwrWarnings2D(DrawContext ctx, int sw, int sh) {
        long now = System.currentTimeMillis();
        boolean flash = ((now / 180L) % 2L) == 0L;
        int cx = sw / 2;
        int cy = sh / 2;

        // 1) Rear / Blind-Spot Enemy Approach Alert
        PlayerEntity rearThreat = null;
        double rearDist = 28.0;
        double rearYawDiff = 0.0;
        Vec3d myEye = mc.player.getEyePos();
        Vec3d myVel = getRealVelocity(mc.player);

        for (Entity e : mc.world.getEntities()) {
            if (!(e instanceof PlayerEntity p) || p == mc.player || !p.isAlive() || p.isSpectator() || p.isCreative()) continue;
            if (isWingman(p)) continue;
            double d = mc.player.distanceTo(p);
            if (d > rearDist) continue;
            double ang = getAngleFromCrosshair(p);
            if (ang < 65.0) continue; // Only warn for blind-spot / rear threats!
            Vec3d toMe = myEye.subtract(p.getBoundingBox().getCenter()).normalize();
            double closingBps = getRealVelocity(p).subtract(myVel).dotProduct(toMe) * 20.0;
            if (closingBps >= 6.0 || d <= 12.0) {
                rearDist = d;
                rearThreat = p;
                Vec3d tc = p.getBoundingBox().getCenter();
                double tYaw = Math.toDegrees(Math.atan2(tc.z - myEye.z, tc.x - myEye.x)) - 90.0;
                rearYawDiff = MathHelper.wrapDegrees((float) (tYaw - mc.player.getYaw()));
            }
        }

        if (rearThreat != null) {
            String dirLbl = Math.abs(rearYawDiff) > 135.0 ? "正后方" : (rearYawDiff < 0 ? "左后方" : "右后方");
            String warn = String.format(Locale.ROOT, "⚠ RWR 敌机逼近 · %s %.0fm [%s]", dirLbl, rearDist, rearThreat.getName().getString());
            int ww = mc.textRenderer.getWidth(warn);
            int wx = cx - ww / 2;
            int wy = sh - 54;
            int bg = flash ? 0xCC3A0810 : 0xAA1C060A;
            int fg = flash ? 0xFFFF3A4E : 0xFFFF8894;
            ctx.fill(wx - 7, wy - 3, wx + ww + 7, wy + 11, bg);
            drawBoxOutline(ctx, wx - 7, wy - 3, ww + 14, 14, fg);
            ctx.drawText(mc.textRenderer, warn, wx, wy, fg, true);

            if (radarLockSound.get() && now - lastRwrBeepMs >= 1100L) {
                lastRwrBeepMs = now;
                mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 1.55f, radarSoundVolume.get().floatValue() * 0.85f));
            }
        }

        // 2) Real Fighter-Jet F-16/F-22 GPWS Ground Collision Avoidance ("Break X" + ▲▲ PULL UP ▲▲ + Human Voice "WHOOP-WHOOP! PULL UP!")
        // Triggers whenever gliding downward within <= 30 blocks above ground!
        if (mc.player.isGliding() && smoothedVertBps < -4.5) {
            BlockPos base = mc.player.getBlockPos();
            int groundGap = -1;
            for (int dy = 1; dy <= 30; dy++) {
                BlockPos check = base.down(dy);
                if (!mc.world.getBlockState(check).isAir()) {
                    groundGap = dy;
                    break;
                }
            }
            if (groundGap > 0) {
                double diveRate = Math.max(0.1, Math.abs(smoothedVertBps));
                double ttiSec = groundGap / diveRate;

                // Flashing GPWS "▲▲ PULL UP ▲▲" + AGL & Time-to-Impact readout (no red Break-X!)
                String pullTitle = "▲▲  PULL UP · TERRAIN  ▲▲";
                String pullSub = String.format(Locale.ROOT, "拉起拉起  |  AGL %dm  |  %.1fs", groundGap, ttiSec);
                int tw = mc.textRenderer.getWidth(pullTitle);
                int sw2 = mc.textRenderer.getWidth(pullSub);
                int bw = Math.max(tw, sw2) + 16;
                int bx = cx - bw / 2;
                int by = cy + 32;
                int fg = flash ? 0xFFFF2A40 : 0xFFFFB038;
                int bg = flash ? 0xD038060C : 0xB818080A;
                ctx.fill(bx, by, bx + bw, by + 23, bg);
                drawBoxOutline(ctx, bx, by, bw, 23, fg);
                ctx.drawText(mc.textRenderer, pullTitle, cx - tw / 2, by + 3, fg, true);
                ctx.drawText(mc.textRenderer, pullSub, cx - sw2 / 2, by + 13, 0xFFFFE4E8, true);

                // Crisp, clean electronic "di-di" (beep-beep) GPWS terrain alarm (non-intrusive volume)
                if (radarLockSound.get()) {
                    long elapsed = now - lastPullUpBeepMs;
                    float vol = radarSoundVolume.get().floatValue() * 0.65f;
                    if (pullUpBeepStep == 0 && elapsed >= 900L) {
                        lastPullUpBeepMs = now;
                        pullUpBeepStep = 1;
                        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 1.25f, vol));
                    } else if (pullUpBeepStep == 1 && elapsed >= 140L) {
                        pullUpBeepStep = 2;
                        mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 1.45f, vol));
                    } else if (pullUpBeepStep == 2 && elapsed >= 280L) {
                        pullUpBeepStep = 0;
                    }
                }
            } else {
                pullUpBeepStep = 0;
            }
        } else {
            pullUpBeepStep = 0;
        }

        // 2b) End / Overworld Void-Floor Auto Pull-Up Emergency Banner
        if (voidPullUpActive) {
            String vTitle = String.format(Locale.ROOT, "▲▲ 虚空防坠 · 自动拉升保命中 (Y=%d) ▲▲", (int) Math.floor(mc.player.getY()));
            int vw = mc.textRenderer.getWidth(vTitle);
            int vx = cx - vw / 2;
            int vy2 = cy + 32;
            int fg = flash ? 0xFFFF2E44 : 0xFFFFD84A;
            int bg = flash ? 0xD838060C : 0xC0201008;
            ctx.fill(vx - 8, vy2 - 3, vx + vw + 8, vy2 + 11, bg);
            drawBoxOutline(ctx, vx - 8, vy2 - 3, vw + 16, 14, fg);
            ctx.drawText(mc.textRenderer, vTitle, vx, vy2, fg, true);
        }

        // 3) Low Fuel (Elytra Durability <=15% or <=45) Alert
        ItemStack chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        if (chest.isOf(Items.ELYTRA) && chest.getMaxDamage() > 0) {
            int rem = chest.getMaxDamage() - chest.getDamage();
            int pct = Math.max(0, Math.round((rem * 100.0f) / chest.getMaxDamage()));
            if (pct <= 15 || rem <= 45) {
                String elyWarn = String.format(Locale.ROOT, "⚠ BINGO FUEL · 低油量告警: %d%% (%d)", pct, rem);
                int ew = mc.textRenderer.getWidth(elyWarn);
                int ex = cx - ew / 2;
                int ey = sh - 69;
                int col = (pct <= 6 || flash) ? 0xFFFF3A4E : 0xFFFFC03A;
                ctx.fill(ex - 5, ey - 2, ex + ew + 5, ey + 10, 0xB01C1208);
                drawBoxOutline(ctx, ex - 5, ey - 2, ew + 10, 12, col);
                ctx.drawText(mc.textRenderer, elyWarn, ex, ey, col, true);
            }
        }

        // 4) Relentless Totem-Pop Combo Chase Cue (when totemFinishTicks > 0)
        if (totemFinishTicks > 0 && currentTarget != null && currentTarget.isAlive()) {
            String cue = "⚡ 破图腾连击 · 全程死咬!";
            int cw = mc.textRenderer.getWidth(cue);
            int boxW = Math.max(cw + 12, 128);
            int bx = cx - boxW / 2;
            int by = cy + 68;
            ctx.fill(bx, by, bx + boxW, by + 14, 0xB820080C);
            drawBoxOutline(ctx, bx, by, boxW, 14, 0xFFFF4255);
            ctx.drawText(mc.textRenderer, cue, cx - cw / 2, by + 3, 0xFFFFD84A, true);
        }
        // 5) Forward Obstacle Avoidance / Heading Recovery HUD Banner
        if (obstacleAvoidance.get() && !obstacleAvoidHint.isEmpty()) {
            int ow = mc.textRenderer.getWidth(obstacleAvoidHint);
            int ox = cx - ow / 2;
            int oy = cy - 42;
            boolean recovering = (obstacleHitPos == null);
            int col = recovering ? 0xFF45F0C8 : (flash ? 0xFFFF3A4E : 0xFFFFB038);
            int bg = recovering ? 0xB8081C18 : 0xCC24080C;
            ctx.fill(ox - 6, oy - 2, ox + ow + 6, oy + 10, bg);
            drawBoxOutline(ctx, ox - 6, oy - 2, ow + 12, 12, col);
            ctx.drawText(mc.textRenderer, obstacleAvoidHint, ox, oy, col, true);
        }
    }

    /** Top-Right Fighter-Jet Fuel Drum (油桶) Gauge showing Elytra durability as % fuel (油量). */
    private void renderElytraFuelGauge2D(DrawContext ctx, int sw, int sh) {
        ItemStack chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        boolean hasElytra = chest.isOf(Items.ELYTRA) && chest.getMaxDamage() > 0;
        int maxDur = hasElytra ? chest.getMaxDamage() : 432;
        int remDur = hasElytra ? Math.max(0, maxDur - chest.getDamage()) : 0;
        int pct = hasElytra ? MathHelper.clamp(Math.round((remDur * 100.0f) / maxDur), 0, 100) : 0;

        long now = System.currentTimeMillis();
        boolean lowFlash = ((now / 220L) % 2L) == 0L;

        int fuelCol;
        int fuelTopCol;
        if (!hasElytra) {
            fuelCol = 0xFF607084;
            fuelTopCol = 0xFF8898AC;
        } else if (pct > 50) {
            fuelCol = 0xFF1EE8A8;
            fuelTopCol = 0xFF8CFFE0;
        } else if (pct > 20) {
            fuelCol = 0xFFFFB830;
            fuelTopCol = 0xFFFFE488;
        } else {
            fuelCol = lowFlash ? 0xFFFF2E44 : 0xFFB82032;
            fuelTopCol = 0xFFFF8894;
        }

        int cardW = 86;
        int cardH = 38;
        int x = sw - cardW - 8;
        int y = 8;

        // Translucent cockpit card
        boolean combatOrange = isCombatOrangeActive();
        ctx.fill(x, y, x + cardW, y + cardH, 0xB80B1018);
        drawBoxOutline(ctx, x, y, cardW, cardH, (hasElytra && pct <= 20 && lowFlash) ? 0xFFFF3A4E : (combatOrange ? 0xAAFF941C : 0x6640E8C8));

        // --- Draw crisp 2D Fuel Drum (油桶) on the left side of the card ---
        int dx = x + 7;
        int dy = y + 4;
        int drumW = 20;
        int drumH = 26;
        int bodyY = dy + 4;

        // Top filler cap + side handle (油桶盖 + 提手)
        ctx.fill(dx + 3, dy, dx + 8, dy + 4, 0xFFD0DCE8);        // cap neck
        ctx.fill(dx + 2, dy, dx + 9, dy + 2, 0xFFFFFFFF);        // cap rim
        ctx.fill(dx + 11, dy + 1, dx + 18, dy + 2, 0xFF9CB0C4);  // top handle bar
        ctx.fill(dx + 17, dy + 1, dx + 18, dy + 4, 0xFF9CB0C4);  // handle post

        // Drum dark interior cavity
        ctx.fill(dx + 1, bodyY + 1, dx + drumW - 1, bodyY + drumH - 1, 0xDD141C26);

        // Liquid fuel level rising from bottom to top
        int innerH = drumH - 2;
        int fillH = hasElytra ? Math.round(innerH * (pct / 100.0f)) : 0;
        if (fillH > 0) {
            int fy = bodyY + drumH - 1 - fillH;
            ctx.fill(dx + 1, fy, dx + drumW - 1, bodyY + drumH - 1, fuelCol);
            // Bright liquid meniscus highlight on top surface
            ctx.fill(dx + 1, fy, dx + drumW - 1, Math.min(fy + 1, bodyY + drumH - 1), fuelTopCol);
        }

        // Metallic drum outer frame + two classic horizontal oil-drum ribs (加强筋)
        drawBoxOutline(ctx, dx, bodyY, drumW, drumH, 0xFFD2E0EE);
        int rib1 = bodyY + 8;
        int rib2 = bodyY + 17;
        ctx.fill(dx - 1, rib1, dx + drumW + 1, rib1 + 2, 0xBB90A8C0);
        ctx.fill(dx - 1, rib2, dx + drumW + 1, rib2 + 2, 0xBB90A8C0);

        // --- Right side text: 油量 + 百分比 + 剩余耐久 ---
        int tx = dx + drumW + 7;
        ctx.drawText(mc.textRenderer, "油量", tx, y + 5, 0xFFB8CCE0, true);
        String pctStr = hasElytra ? (pct + "%") : "空";
        ctx.drawText(mc.textRenderer, pctStr, tx, y + 16, fuelCol, true);
        String durStr = hasElytra ? (remDur + "/" + maxDur) : "未装鞘翅";
        ctx.drawText(mc.textRenderer, durStr, tx, y + 27, 0xFF8AA0B8, true);
    }

    /** Counts total Totems of Undying in player inventory + offhand and renders a sleek top-right card below the Fuel Drum. */
    private void renderTotemCounter2D(DrawContext ctx, int sw, int sh) {
        int totalTotems = 0;
        var inv = mc.player.getInventory();
        for (int i = 0; i < inv.size(); i++) {
            ItemStack s = inv.getStack(i);
            if (s.isOf(Items.TOTEM_OF_UNDYING)) {
                totalTotems += s.getCount();
            }
        }
        ItemStack off = mc.player.getOffHandStack();
        if (off.isOf(Items.TOTEM_OF_UNDYING) && inv.size() <= 36) {
            totalTotems += off.getCount();
        }
        boolean offhandHasTotem = off.isOf(Items.TOTEM_OF_UNDYING);

        long now = System.currentTimeMillis();
        boolean flash = ((now / 220L) % 2L) == 0L;

        int cardW = 86;
        int cardH = 24;
        int x = sw - cardW - 8;
        int y = showElytraFuel.get() ? 50 : 8;

        int borderCol;
        int countCol;
        if (totalTotems == 0) {
            borderCol = flash ? 0xFFFF2E44 : 0xAA88202C;
            countCol = flash ? 0xFFFF3A4E : 0xFFFF8894;
        } else if (totalTotems <= 3) {
            borderCol = 0xAAFFB830;
            countCol = 0xFFFFC840;
        } else {
            borderCol = 0x66FFD84A;
            countCol = 0xFF4EFFA8;
        }

        ctx.fill(x, y, x + cardW, y + cardH, 0xB80B1018);
        drawBoxOutline(ctx, x, y, cardW, cardH, borderCol);

        // Actual crisp Totem icon on the left
        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(x + 5.0f, y + 4.0f);
        ctx.getMatrices().scale(0.95f, 0.95f);
        ctx.drawItem(TOTEM_ICON_STACK, 0, 0);
        ctx.getMatrices().popMatrix();

        int tx = x + 25;
        String label = offhandHasTotem ? "图腾(副)" : "图腾";
        ctx.drawText(mc.textRenderer, label, tx, y + 3, 0xFFB8CCE0, true);
        String val = totalTotems == 0 ? "已耗尽!" : ("×" + totalTotems);
        ctx.drawText(mc.textRenderer, val, tx, y + 13, countCol, true);
    }

    /** Real Aircraft Attitude Director Indicator (ADI / 战机斜度姿态仪) in the bottom-left corner:
     *  - Dynamic sky (blue) / ground (amber-brown) horizon that shifts with pitch & banks with yaw turn rate
     *  - Crisp top roll-angle scale arc (-45°..+45°) with moving bank pointer
     *  - Fixed center aircraft wings symbol (--v--) + digital pitch & bank readout
     */
    private void renderAttitudeIndicator2D(DrawContext ctx, int sw, int sh) {
        int size = 66;
        int footH = 12;
        int x = 10;
        int y = sh - size - footH - 10;
        int midX = x + size / 2;
        int midY = y + size / 2;

        double nosePitch = MathHelper.clamp(-mc.player.getPitch(), -60.0, 60.0); // +deg = nose up
        double rollDeg = MathHelper.clamp(smoothedRollDeg, -45.0, 45.0);
        double rollRad = Math.toRadians(rollDeg);
        double pitchShiftPx = nosePitch * 0.42; // px per degree inside instrument

        // Outer metallic avionics bezel (shifts to Combat Orange when Enemy Lock Mode is ON in flight)
        boolean combatOrange = isCombatOrangeActive();
        ctx.fill(x - 2, y - 2, x + size + 2, y + size + footH + 2, 0xCC090E16);
        drawBoxOutline(ctx, x - 2, y - 2, size + 4, size + footH + 4, combatOrange ? 0xCCFF941C : 0x8848E8C8);

        // Render tilted Sky (blue) & Ground (earth brown) column-by-column inside [x..x+size, y..y+size]
        double tanRoll = Math.tan(rollRad);
        int skyCol = 0xD812528C;
        int gndCol = 0xD86B421C;
        int horizonCol = 0xFFFFFFFF;
        for (int col = 0; col < size; col++) {
            double dx = (col - size / 2.0);
            int horY = (int) Math.round(midY + pitchShiftPx + dx * tanRoll);
            int clampedHor = MathHelper.clamp(horY, y, y + size);
            if (clampedHor > y) {
                ctx.fill(x + col, y, x + col + 1, clampedHor, skyCol);
            }
            if (clampedHor < y + size) {
                ctx.fill(x + col, clampedHor, x + col + 1, y + size, gndCol);
            }
            if (horY >= y && horY < y + size) {
                ctx.fill(x + col, horY, x + col + 1, horY + 1, horizonCol);
            }
        }

        // Subtle inner pitch rungs (+15° / -15° / +30° / -30°) rotated with bank angle
        double cosR = Math.cos(rollRad);
        double sinR = Math.sin(rollRad);
        double scaleFac = mc.getWindow().getScaleFactor();
        Renderer2D.COLOR.begin();
        Color rungCol = new Color(235, 245, 255, 195);
        int[] rungDegs = { -30, -15, 15, 30 };
        for (int deg : rungDegs) {
            double localY = (nosePitch - deg) * 0.42;
            if (Math.abs(localY) > size * 0.42) continue;
            double halfLen = (Math.abs(deg) == 30) ? 10.0 : 6.5;
            double x1 = midX + (-halfLen * cosR - localY * sinR);
            double y1 = midY + (-halfLen * sinR + localY * cosR);
            double x2 = midX + (halfLen * cosR - localY * sinR);
            double y2 = midY + (halfLen * sinR + localY * cosR);
            if (x1 >= x + 2 && x1 <= x + size - 2 && x2 >= x + 2 && x2 <= x + size - 2
                && y1 >= y + 4 && y1 <= y + size - 4 && y2 >= y + 4 && y2 <= y + size - 4) {
                Renderer2D.COLOR.line(x1 * scaleFac, y1 * scaleFac, x2 * scaleFac, y2 * scaleFac, rungCol);
            }
        }
        // Top bank-angle tick marks (-45°, -30°, -15°, 0°, +15°, +30°, +45°)
        int[] bankTicks = { -45, -30, -15, 0, 15, 30, 45 };
        double arcR = size / 2.0 - 4.0;
        for (int bt : bankTicks) {
            double a = Math.toRadians(bt - 90.0);
            double rIn = (bt == 0) ? arcR - 5.0 : arcR - 3.0;
            double ax1 = midX + Math.cos(a) * rIn;
            double ay1 = midY + Math.sin(a) * rIn;
            double ax2 = midX + Math.cos(a) * arcR;
            double ay2 = midY + Math.sin(a) * arcR;
            Color tc = (bt == 0) ? new Color(255, 220, 60, 255) : new Color(215, 235, 250, 200);
            Renderer2D.COLOR.line(ax1 * scaleFac, ay1 * scaleFac, ax2 * scaleFac, ay2 * scaleFac, tc);
        }
        // Moving roll pointer dot on top arc
        double ptrA = Math.toRadians(rollDeg - 90.0);
        double px1 = midX + Math.cos(ptrA) * (arcR - 7.0);
        double py1 = midY + Math.sin(ptrA) * (arcR - 7.0);
        double px2 = midX + Math.cos(ptrA) * (arcR - 1.5);
        double py2 = midY + Math.sin(ptrA) * (arcR - 1.5);
        Renderer2D.COLOR.line(px1 * scaleFac, py1 * scaleFac, px2 * scaleFac, py2 * scaleFac, new Color(255, 220, 45, 255));
        Renderer2D.COLOR.render();

        // Fixed center miniature fighter wings reference symbol (--v--)
        int wingCol = 0xFFFFD83A;
        ctx.fill(midX - 13, midY, midX - 4, midY + 2, wingCol);
        ctx.fill(midX - 5, midY, midX - 3, midY + 4, wingCol);
        ctx.fill(midX - 1, midY, midX + 1, midY + 2, 0xFF00F0FF);
        ctx.fill(midX + 4, midY, midX + 13, midY + 2, wingCol);
        ctx.fill(midX + 3, midY, midX + 5, midY + 4, wingCol);

        // Inner glass border
        drawBoxOutline(ctx, x, y, size, size, combatOrange ? 0xCCFFB840 : 0xAA88B8D8);

        // Bottom digital readout strip: Pitch + Bank angle
        String bankDir = Math.abs(rollDeg) < 2.0 ? "0°" : String.format(Locale.ROOT, "%s%.0f°", rollDeg > 0 ? "R" : "L", Math.abs(rollDeg));
        String read = String.format(Locale.ROOT, "%+.0f° | %s", nosePitch, bankDir);
        int rw = mc.textRenderer.getWidth(read);
        ctx.drawText(mc.textRenderer, read, midX - rw / 2, y + size + 3, combatOrange ? 0xFFFFB838 : 0xFF70F4FF, true);
    }

    /** Ultra-Compact Top-Right Wingman ([F]) Status Panel right below Totem Counter (max 5 wingmen, tiny 0.72x footprint!).
     *  Shows each wingman's held item icon, name, and real-time health + mini HP bar without ever crowding the right edge!
     */
    private void renderWingmanRosterCard2D(DrawContext ctx, int sw, int sh) {
        String myName = mc.player != null ? mc.player.getName().getString() : "";
        List<String> list = new ArrayList<>();
        for (String n : wingmanWhitelist.get()) {
            if (n != null && !n.isEmpty() && !n.equalsIgnoreCase(myName)) {
                list.add(n);
            }
        }
        int count = Math.min(MAX_WINGMEN, list.size());
        if (count <= 0) return;

        float scale = 0.72f;
        int logicalW = 119; // 119 * 0.72 = 85.7px actual width (aligns cleanly with 86px Fuel Drum & Totem Counter!)
        int rowH = 13;
        int headerH = 12;
        int logicalH = headerH + count * rowH + 2;

        boolean fuel = showElytraFuel.get();
        boolean totem = showTotemCounter.get();
        int startY = (fuel && totem) ? 78 : (fuel ? 50 : (totem ? 36 : 8));
        int anchorX = sw - 8;

        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate((float) anchorX, (float) startY);
        ctx.getMatrices().scale(scale, scale);

        int x = -logicalW;
        int y = 0;

        // Sleek dark emerald-glass backdrop
        ctx.fill(x, y, x + logicalW, y + logicalH, 0xB807120C);
        drawBoxOutline(ctx, x, y, logicalW, logicalH, 0x882BFF88);
        ctx.fill(x, y, x + 2, y + logicalH, 0xFF2BFF88);

        // Compact header
        String hdr = String.format(Locale.ROOT, "✦ 僚机 [F] (%d/%d)", count, MAX_WINGMEN);
        ctx.drawText(mc.textRenderer, hdr, x + 5, y + 2, 0xFF48FF9E, true);
        ctx.fill(x + 4, y + headerH - 1, x + logicalW - 4, y + headerH, 0x442BFF88);

        for (int i = 0; i < count; i++) {
            String name = list.get(i);
            if (name == null || name.isEmpty()) continue;
            int ry = y + headerH + i * rowH;

            PlayerEntity found = null;
            for (PlayerEntity p : mc.world.getPlayers()) {
                if (p != mc.player && p.getName().getString().equalsIgnoreCase(name)) {
                    found = p;
                    break;
                }
            }

            String shortName = name.length() > 8 ? name.substring(0, 7) + "…" : name;
            if (found != null && found.isAlive()) {
                // Mini held item icon (9x9)
                ItemStack held = found.getMainHandStack();
                if (!held.isEmpty()) {
                    ctx.getMatrices().pushMatrix();
                    ctx.getMatrices().translate(x + 4.0f, ry + 1.0f);
                    ctx.getMatrices().scale(0.56f, 0.56f);
                    ctx.drawItem(held, 0, 0);
                    ctx.getMatrices().popMatrix();
                } else {
                    ctx.drawText(mc.textRenderer, "•", x + 6, ry + 2, 0xFF48FF9E, false);
                }

                // Wingman name
                ctx.drawText(mc.textRenderer, shortName, x + 15, ry + 2, 0xFFD8FFE8, true);

                // HP number + mini 2px HP bar
                float hp = found.getHealth() + found.getAbsorptionAmount();
                float maxHp = Math.max(20.0f, found.getMaxHealth());
                float hpPct = MathHelper.clamp(hp / maxHp, 0.0f, 1.0f);
                int hpCol = hp <= 8.0f ? 0xFFFF4055 : (hp <= 14.0f ? 0xFFFFC840 : 0xFF38FF98);
                String hpStr = String.format(Locale.ROOT, "%.0f♥", hp);
                int hw = mc.textRenderer.getWidth(hpStr);
                ctx.drawText(mc.textRenderer, hpStr, x + logicalW - hw - 4, ry + 2, hpCol, true);

                int barX = x + 15;
                int barW = logicalW - 19;
                ctx.fill(barX, ry + 11, barX + barW, ry + 12, 0x6612241A);
                ctx.fill(barX, ry + 11, barX + (int) Math.round(barW * hpPct), ry + 12, hpCol);
            } else {
                // Out of render distance / offline
                ctx.drawText(mc.textRenderer, "•", x + 6, ry + 2, 0xFF6A7A8C, false);
                ctx.drawText(mc.textRenderer, shortName, x + 15, ry + 2, 0xFF8898AA, false);
                String far = "远距";
                ctx.drawText(mc.textRenderer, far, x + logicalW - mc.textRenderer.getWidth(far) - 4, ry + 2, 0xFF6A7A8C, false);
            }
        }

        ctx.getMatrices().popMatrix();
    }

    /** Permanent Emerald-Green Wingman ([F]) 2D HUD markers + 5-second C-hold Whitelist Authorization progress bar. */
    private void renderWingmen2D(DrawContext ctx, int sw, int sh, float tickDelta) {
        double scaleFac = mc.getWindow().getScaleFactor();
        int cx = sw / 2;
        int cy = sh / 2;

        // 1) Permanent Green Wingman markers for all whitelisted friends
        for (PlayerEntity wp : mc.world.getPlayers()) {
            if (wp == mc.player || !wp.isAlive() || !isWingman(wp)) continue;
            double dist = mc.player.distanceTo(wp);
            if (dist > 256.0) continue;

            double wx = MathHelper.lerp(tickDelta, wp.lastX, wp.getX());
            double wy = MathHelper.lerp(tickDelta, wp.lastY, wp.getY()) + wp.getHeight() * 0.5;
            double wz = MathHelper.lerp(tickDelta, wp.lastZ, wp.getZ());
            projTemp2d.set(wx, wy, wz);
            boolean proj = NametagUtils.to2D(projTemp2d, 1.0, false);
            int sx = (int) Math.round(projTemp2d.x / scaleFac);
            int sy = (int) Math.round(projTemp2d.y / scaleFac);
            boolean onScr = proj && sx >= 10 && sx <= sw - 10 && sy >= 10 && sy <= sh - 10;

            if (onScr) {
                int greenCol = 0xFF2BFF88;
                int r = 12;
                int arm = 5;
                ctx.fill(sx - r, sy - r, sx - r + arm, sy - r + 1, greenCol);
                ctx.fill(sx - r, sy - r, sx - r + 1, sy - r + arm, greenCol);
                ctx.fill(sx + r - arm, sy - r, sx + r, sy - r + 1, greenCol);
                ctx.fill(sx + r - 1, sy - r, sx + r, sy - r + arm, greenCol);
                ctx.fill(sx - r, sy + r - 1, sx - r + arm, sy + r, greenCol);
                ctx.fill(sx - r, sy + r - arm, sx - r + 1, sy + r, greenCol);
                ctx.fill(sx + r - arm, sy + r - 1, sx + r, sy + r, greenCol);
                ctx.fill(sx + r - 1, sy + r - arm, sx + r, sy + r, greenCol);

                String tag = String.format(Locale.ROOT, "✦ 僚机 [F] %s %.0fm", wp.getName().getString(), dist);
                int tw = mc.textRenderer.getWidth(tag);
                int tx = MathHelper.clamp(sx - tw / 2, 4, sw - tw - 4);
                int ty = MathHelper.clamp(sy - r - 11, 8, sh - 14);
                ctx.fill(tx - 3, ty - 1, tx + tw + 3, ty + 9, 0x99061A10);
                ctx.drawText(mc.textRenderer, tag, tx, ty, greenCol, true);
            } else if (mc.player.isGliding() && dist <= 160.0) {
                Vec3d eye = mc.player.getEyePos();
                double tYaw = Math.toDegrees(Math.atan2(wz - eye.z, wx - eye.x)) - 90.0;
                double yawDiff = MathHelper.wrapDegrees((float) (tYaw - mc.player.getYaw()));
                double hDist = Math.hypot(wx - eye.x, wz - eye.z);
                double tPitch = -Math.toDegrees(Math.atan2(wy - eye.y, Math.max(hDist, 0.05)));
                double pitchDiff = tPitch - mc.player.getPitch();

                double angRad = Math.atan2(pitchDiff, yawDiff);
                int pad = 26;
                int ex2 = MathHelper.clamp((int) Math.round(cx + Math.cos(angRad) * (sw / 2.0 - pad)), pad, sw - pad);
                int ey2 = MathHelper.clamp((int) Math.round(cy + Math.sin(angRad) * (sh / 2.0 - pad)), pad + 18, sh - pad);
                String offTag = String.format(Locale.ROOT, "◆ 僚机[F] %.0fm", dist);
                int ow = mc.textRenderer.getWidth(offTag);
                int ox = MathHelper.clamp(ex2 - ow / 2, 6, sw - ow - 6);
                ctx.fill(ox - 3, ey2 - 4, ox + ow + 3, ey2 + 7, 0x99061A10);
                drawBoxOutline(ctx, ox - 3, ey2 - 4, ow + 6, 11, 0xFF2BFF88);
                ctx.drawText(mc.textRenderer, offTag, ox, ey2 - 2, 0xFF2BFF88, true);
            }
        }

        // 2) Live 5-second C-hold Wingman Authorization Progress Bar
        if (wingmanHoldSec > 0.05 && currentTarget instanceof PlayerEntity lp && lp.isAlive()) {
            float pct = (float) MathHelper.clamp(wingmanHoldSec / 5.0, 0.0, 1.0);
            double rem = Math.max(0.0, 5.0 - wingmanHoldSec);
            String wmKey = wingmanAddKey.get().isSet() ? wingmanAddKey.get().toString() : "C";
            String lbl = String.format(Locale.ROOT, "✦ 长按[%s]发起僚机申请: %s  %d%% (%.1fs)",
                wmKey, lp.getName().getString(), Math.round(pct * 100.0f), rem);
            int lw = mc.textRenderer.getWidth(lbl);
            int boxW = Math.max(lw + 14, 150);
            int bx = cx - boxW / 2;
            int by = cy + 44;
            ctx.fill(bx, by, bx + boxW, by + 18, 0xCC061810);
            drawBoxOutline(ctx, bx, by, boxW, 18, 0xFF2BFF88);
            ctx.drawText(mc.textRenderer, lbl, cx - lw / 2, by + 3, 0xFF48FF9E, true);
            int barX = bx + 6;
            int barW = boxW - 12;
            ctx.fill(barX, by + 13, barX + barW, by + 15, 0x88103020);
            ctx.fill(barX, by + 13, barX + (int) Math.round(barW * pct), by + 15, 0xFF2BFF88);
        }
        // 3) Wingman SOS Distress Banner (top-center below compass, live direction + distance for 4.5s!)
        if (wingmanSosTimeMs > 0L && !wingmanSosName.isEmpty()) {
            long sosAge = System.currentTimeMillis() - wingmanSosTimeMs;
            if (sosAge >= 0L && sosAge < 4500L) {
                boolean sosFlash = ((System.currentTimeMillis() / 190L) % 2L) == 0L;
                String dirPart = "";
                if (wingmanSosUuid != null) {
                    PlayerEntity sosP = mc.world.getPlayerByUuid(wingmanSosUuid);
                    if (sosP != null && sosP.isAlive()) {
                        double sd = mc.player.distanceTo(sosP);
                        Vec3d eye = mc.player.getEyePos();
                        Vec3d pc = sosP.getBoundingBox().getCenter();
                        double tYaw = Math.toDegrees(Math.atan2(pc.z - eye.z, pc.x - eye.x)) - 90.0;
                        double yawDiff = MathHelper.wrapDegrees((float) (tYaw - mc.player.getYaw()));
                        String arrow = Math.abs(yawDiff) < 30.0 ? "▲" : (Math.abs(yawDiff) > 150.0 ? "▼" : (yawDiff < 0 ? "◀" : "▶"));
                        dirPart = String.format(Locale.ROOT, " · %s %.0fm", arrow, sd);
                    }
                }
                String sosTxt = String.format(Locale.ROOT, "⚠ 僚机 %s 遇险 (%s)%s", wingmanSosName, wingmanSosReason, dirPart);
                int sw3 = mc.textRenderer.getWidth(sosTxt);
                int sx3 = cx - sw3 / 2;
                int sy3 = 44;
                int bg = sosFlash ? 0xCC2A0A10 : 0xB8081C12;
                int bd = sosFlash ? 0xFFFF3A4E : 0xFF2BFF88;
                int fg = sosFlash ? 0xFFFFD84A : 0xFF60FFB0;
                ctx.fill(sx3 - 8, sy3 - 2, sx3 + sw3 + 8, sy3 + 11, bg);
                drawBoxOutline(ctx, sx3 - 8, sy3 - 2, sw3 + 16, 13, bd);
                ctx.drawText(mc.textRenderer, sosTxt, sx3, sy3, fg, true);
            }
        }
    }

    /** Renders:
     *  1) Blazing Crimson-Red Hexagonal Honeycomb Ring around the outer screen rim when taking damage (0.62s)
     *  2) Low-HP "战机受损" warning banner + repeating aircraft damage alarm chime (<= 8.0♥ / 4 hearts)
     */
    private void renderSelfDamageAlerts2D(DrawContext ctx, int sw, int sh) {
        long now = System.currentTimeMillis();

        // 1) Self-Hit Red Hexagonal Honeycomb Perimeter Ring (normalized widescreen elliptical rim — all 4 edges vivid, center 100% clear!)
        long hitAge = now - selfHitHoneycombStartMs;
        if (selfHitHoneycombStartMs > 0L && hitAge >= 0L && hitAge < 750L) {
            float fade = hitAge < 80L
                ? (hitAge / 80.0f)
                : MathHelper.clamp((750.0f - hitAge) / 670.0f, 0.0f, 1.0f);
            double scaleFac = mc.getWindow().getScaleFactor();
            double fcx = Math.max(1.0, (sw / 2.0) * scaleFac);
            double fcy = Math.max(1.0, (sh / 2.0) * scaleFac);

            // Subtle crimson perimeter flash tint behind the honeycomb rim
            int rimTintA = MathHelper.clamp((int) (fade * 52.0f), 0, 56);
            if (rimTintA > 3) {
                int bandH = Math.max(14, (int) Math.round(sh * 0.11));
                int bandW = Math.max(16, (int) Math.round(sw * 0.09));
                int tintCol = (rimTintA << 24) | 0xA00814;
                ctx.fill(0, 0, sw, bandH, tintCol);
                ctx.fill(0, sh - bandH, sw, sh, tintCol);
                ctx.fill(0, bandH, bandW, sh - bandH, tintCol);
                ctx.fill(sw - bandW, bandH, sw, sh - bandH, tintCol);
            }

            double hexR = 22.0 * scaleFac;
            double dxStep = hexR * 1.5;
            double dyStep = hexR * Math.sqrt(3.0);
            int cols = (int) Math.ceil((sw * scaleFac) / dxStep) + 2;
            int rows = (int) Math.ceil((sh * scaleFac) / dyStep) + 2;

            Renderer2D.COLOR.begin();
            for (int c = -1; c <= cols; c++) {
                double hx = c * dxStep;
                double yOff = ((c & 1) != 0) ? (dyStep * 0.5) : 0.0;
                for (int r = -1; r <= rows; r++) {
                    double hy = r * dyStep + yOff;
                    // Normalized elliptical distance: 0 at center, 1.0 along ALL 4 edges (top/bottom/left/right), 1.41 at corners!
                    double nx = (hx - fcx) / fcx;
                    double ny = (hy - fcy) / fcy;
                    double ellipDist = Math.hypot(nx, ny);
                    if (ellipDist < 0.64) continue; // Keep entire central 64% PvP sight 100% clear!

                    double rim = MathHelper.clamp((ellipDist - 0.64) / 0.42, 0.0, 1.0);
                    double intensity = Math.pow(rim, 1.15) * fade;
                    int alpha = MathHelper.clamp((int) (intensity * 245.0), 18, 250);
                    int cg = (int) (24 + 56 * (1.0 - rim));
                    int cb = (int) (36 + 34 * (1.0 - rim));
                    Color hexCol = new Color(255, cg, cb, alpha);

                    double prevX = hx + hexR;
                    double prevY = hy;
                    for (int k = 1; k <= 6; k++) {
                        double a = k * (Math.PI / 3.0);
                        double nx2 = hx + Math.cos(a) * hexR;
                        double ny2 = hy + Math.sin(a) * hexR;
                        Renderer2D.COLOR.line(prevX, prevY, nx2, ny2, hexCol);
                        // Crisp double-weight stroke on outer rim hexagons so they really pop!
                        if (rim > 0.45) {
                            Renderer2D.COLOR.line(prevX + 1.0, prevY + 1.0, nx2 + 1.0, ny2 + 1.0, hexCol);
                        }
                        prevX = nx2;
                        prevY = ny2;
                    }
                }
            }
            Renderer2D.COLOR.render();
        }

        // 2) Low-HP "战机受损" Hull Damage Alert + Warning Chime (<= 8.0 HP = 4 hearts)
        if (!mc.player.isCreative() && !mc.player.isSpectator() && mc.player.isAlive() && mc.player.getHealth() <= 8.0f) {
            boolean flash = ((now / 200L) % 2L) == 0L;
            float hp = mc.player.getHealth();
            String dmgTxt = String.format(Locale.ROOT, "⚠ 战机受损 · 机身重创 (%.1f♥) · 请立即补充血量! ⚠", hp);
            int dw = mc.textRenderer.getWidth(dmgTxt);
            int dx = sw / 2 - dw / 2;
            int dy = sh - 86;
            int bg = flash ? 0xD43C060E : 0xB81E060A;
            int fg = flash ? 0xFFFF384C : 0xFFFFD84A;
            ctx.fill(dx - 8, dy - 3, dx + dw + 8, dy + 11, bg);
            drawBoxOutline(ctx, dx - 8, dy - 3, dw + 16, 14, fg);
            ctx.drawText(mc.textRenderer, dmgTxt, dx, dy, fg, true);

            if (radarLockSound.get() && now - lastLowHpAlarmMs >= 1350L) {
                lastLowHpAlarmMs = now;
                float vol = radarSoundVolume.get().floatValue() * 0.72f;
                mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 0.85f, vol));
                mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), 1.18f, vol * 0.85f));
            }
        }
    }

    /** Cinematic Pursuit-Mode Peripheral Background Dimming: softly darkens outer screen borders while keeping the center 100% clear! */
    private void renderPursuitFocusDim2D(DrawContext ctx, int sw, int sh, float strength) {
        int layers = 8;
        int maxBandH = Math.max(24, (int) Math.round(sh * 0.24));
        int maxBandW = Math.max(30, (int) Math.round(sw * 0.22));
        for (int i = 0; i < layers; i++) {
            float frac = 1.0f - (i / (float) layers);
            int alpha = MathHelper.clamp((int) (strength * frac * frac * 112.0f), 2, 118);
            int col = (alpha << 24) | 0x06080E;
            int bh = Math.max(2, (int) Math.round(maxBandH * ((i + 1.0) / layers)));
            int bw = Math.max(2, (int) Math.round(maxBandW * ((i + 1.0) / layers)));
            int prevH = (i == 0) ? 0 : Math.max(2, (int) Math.round(maxBandH * (i / (float) layers)));
            int prevW = (i == 0) ? 0 : Math.max(2, (int) Math.round(maxBandW * (i / (float) layers)));

            ctx.fill(0, prevH, sw, bh, col);
            ctx.fill(0, sh - bh, sw, sh - prevH, col);
            ctx.fill(prevW, bh, bw, sh - bh, col);
            ctx.fill(sw - bw, bh, sw - prevW, sh - bh, col);
        }
    }

    /** Dynamic Outer-Edge G-Force Vignette during high-G turns / pull-ups (>=4.0G), never obstructs center PvP sight! */
    private void renderGForceVignette2D(DrawContext ctx, int sw, int sh) {
        double intensity = MathHelper.clamp((smoothedGForce - 4.0) / 4.8, 0.0, 1.0);
        if (intensity <= 0.02) return;

        int layers = 6;
        int maxBandH = Math.max(12, (int) Math.round(sh * (0.07 + 0.08 * intensity)));
        int maxBandW = Math.max(14, (int) Math.round(sw * (0.06 + 0.07 * intensity)));
        boolean redTint = smoothedGForce >= 6.2;
        int rgb = redTint ? 0x260608 : 0x04060A;

        for (int i = 0; i < layers; i++) {
            float frac = 1.0f - (i / (float) layers);
            int alpha = MathHelper.clamp((int) (intensity * frac * frac * (redTint ? 92.0 : 78.0)), 3, 96);
            int col = (alpha << 24) | rgb;
            int bh = Math.max(2, (int) Math.round(maxBandH * ((i + 1.0) / layers)));
            int bw = Math.max(2, (int) Math.round(maxBandW * ((i + 1.0) / layers)));
            int prevH = (i == 0) ? 0 : Math.max(2, (int) Math.round(maxBandH * (i / (float) layers)));
            int prevW = (i == 0) ? 0 : Math.max(2, (int) Math.round(maxBandW * (i / (float) layers)));

            // Top & Bottom perimeter bands
            ctx.fill(0, prevH, sw, bh, col);
            ctx.fill(0, sh - bh, sw, sh - prevH, col);
            // Left & Right perimeter bands (clipped between top & bottom to avoid double-alpha corner seams)
            ctx.fill(prevW, bh, bw, sh - bh, col);
            ctx.fill(sw - bw, bh, sw - prevW, sh - bh, col);
        }
    }

    /** Dramatic Fighter-Jet Supersonic Radial Airflow Lines around outer screen perimeter (>=18 m/s, never blocks center!). */
    private void renderSupersonicSpeedLines2D(int sw, int sh) {
        double intensity = MathHelper.clamp((smoothedSpeedBps - 18.0) / 30.0, 0.15, 1.0);
        double scaleFac = mc.getWindow().getScaleFactor();
        double fcx = (sw / 2.0) * scaleFac;
        double fcy = (sh / 2.0) * scaleFac;
        double maxR = Math.hypot(fcx, fcy);
        double tSec = System.currentTimeMillis() / 1000.0;

        int streakCount = (int) (26 + 34 * intensity);
        Renderer2D.COLOR.begin();
        for (int i = 0; i < streakCount; i++) {
            double seed = i * 1.61803398875;
            double ang = (seed * 2.0 * Math.PI) % (2.0 * Math.PI);
            double phase = (tSec * (3.2 + (i % 5) * 0.65) + seed * 3.7) % 1.0;

            // Keep center 50% completely clear; bold streaks shoot outward to 1.08*maxR
            double innerNorm = 0.50 + phase * 0.38;
            double lenNorm = (0.12 + 0.18 * intensity) * (0.65 + 0.35 * phase);
            double outerNorm = Math.min(1.08, innerNorm + lenNorm);

            double cos = Math.cos(ang);
            double sin = Math.sin(ang);
            double x1 = fcx + cos * (maxR * innerNorm);
            double y1 = fcy + sin * (maxR * innerNorm);
            double x2 = fcx + cos * (maxR * outerNorm);
            double y2 = fcy + sin * (maxR * outerNorm);

            double lifeAlpha = Math.sin(phase * Math.PI);
            int alpha = MathHelper.clamp((int) (lifeAlpha * intensity * 215.0), 16, 225);
            Color col = (i % 4 == 0)
                ? new Color(120, 245, 255, alpha)
                : ((i % 4 == 1) ? new Color(245, 252, 255, alpha)
                : ((i % 4 == 2) ? new Color(75, 195, 255, (int) (alpha * 0.9))
                : new Color(185, 125, 255, (int) (alpha * 0.78))));
            Renderer2D.COLOR.line(x1, y1, x2, y2, col);
            // Double-thick bold outer streak
            Renderer2D.COLOR.line(x1 + 1.2, y1 + 1.2, x2 + 1.2, y2 + 1.2, new Color(col.r, col.g, col.b, alpha / 2));
        }
        Renderer2D.COLOR.render();
    }

    /** High-End Tactical Totem Pop Combat Banner (only triggers at >= 3 consecutive totem pops). */
    private void renderTotemPopBanner2D(DrawContext ctx, int sw, int sh) {
        if (lastPopCount < 3 || lastPopPlayerName.isEmpty()) return;
        long age = System.currentTimeMillis() - lastPopTimeMs;
        if (age < 0L || age >= 3200L) return;

        float fade;
        if (age < 160L) {
            fade = age / 160.0f;
        } else if (age > 2500L) {
            fade = MathHelper.clamp((3200L - age) / 700.0f, 0.0f, 1.0f);
        } else {
            fade = 1.0f;
        }
        int alpha = Math.max(18, (int) (255 * fade));
        int bgAlpha = Math.max(10, (int) (188 * fade));

        String msg = String.format(Locale.ROOT, "%s 你已经被bulu的空战雷达锁定，连续爆掉了%d个图腾咯喵", lastPopPlayerName, lastPopCount);

        int tw = mc.textRenderer.getWidth(msg);
        int boxW = tw + 24;
        int boxH = 18;
        int cx = sw / 2;
        int bx = cx - boxW / 2;
        int by = (int) Math.round(sh * 0.25);

        double tSec = System.currentTimeMillis() / 1000.0;
        float hue = (float) ((tSec * 0.22) % 1.0);
        int accentCol = hsvToArgb(hue, 0.78f, 1.0f, alpha);
        int textCol = (alpha << 24) | 0x00F4F8FF;

        // Sleek obsidian glass backdrop + dynamic color-shifting hairlines
        ctx.fill(bx, by, bx + boxW, by + boxH, (bgAlpha << 24) | 0x0A0E16);
        ctx.fill(bx, by, bx + boxW, by + 1, accentCol);
        ctx.fill(bx, by + boxH - 1, bx + boxW, by + boxH, accentCol);
        ctx.fill(bx, by, bx + 2, by + boxH, accentCol);
        ctx.fill(bx + boxW - 2, by, bx + boxW, by + boxH, accentCol);

        ctx.drawText(mc.textRenderer, msg, cx - tw / 2, by + 5, textCol, true);
    }

    /** Triggers upgraded Level-Up sound fanfare + Kill Banner once per slain target. */
    private void triggerKillConfirmation(LivingEntity slain) {
        if (slain == null || !celebratedKillIds.add(slain.getId())) return;
        sessionKillStreak++;
        lastKillTargetName = slain.getName().getString();
        lastKillTimeMs = System.currentTimeMillis();
        pushHudNotice(String.format(Locale.ROOT, "已击落目标：%s，%d连杀", lastKillTargetName, sessionKillStreak));

        // Upgraded Minecraft Level-Up fanfare layered with crisp chime + XP harmonic!
        if (radarLockSound.get()) {
            float vol = Math.min(1.0f, radarSoundVolume.get().floatValue() * 1.15f);
            mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.12f, vol));
            mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_CHIME.value(), 1.65f, vol * 0.85f));
            mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1.45f, vol * 0.75f));
        }
    }

    /** Clean Kill Banner (3.6s with 0.22s slam-in scale animation): 已击落目标：xxx，x连杀 */
    private void renderKillBanner2D(DrawContext ctx, int sw, int sh) {
        if (lastKillTimeMs <= 0L || lastKillTargetName.isEmpty()) return;
        long age = System.currentTimeMillis() - lastKillTimeMs;
        if (age < 0L || age >= 3600L) return;

        float fade;
        if (age < 150L) {
            fade = age / 150.0f;
        } else if (age > 2900L) {
            fade = MathHelper.clamp((3600L - age) / 700.0f, 0.0f, 1.0f);
        } else {
            fade = 1.0f;
        }
        int alpha = Math.max(18, (int) (255 * fade));
        int bgAlpha = Math.max(12, (int) (205 * fade));

        String msg = String.format(Locale.ROOT, "已击落目标：%s，%d连杀", lastKillTargetName, sessionKillStreak);

        int tw = mc.textRenderer.getWidth(msg);
        int boxW = tw + 26;
        int boxH = 20;
        int cx = sw / 2;
        int bx = cx - boxW / 2;
        int by = (int) Math.round(sh * 0.17);

        // 0.22s dramatic slam-in scale animation (1.42x -> 1.0x)
        float slamT = MathHelper.clamp(age / 220.0f, 0.0f, 1.0f);
        float slamEase = 1.0f - (1.0f - slamT) * (1.0f - slamT) * (1.0f - slamT);
        float scale = 1.42f - 0.42f * slamEase;

        int goldBorder = (alpha << 24) | 0x00FFB828;
        int orangeAccent = (alpha << 24) | 0x00FF6A1A;
        int textCol = (alpha << 24) | 0x00FFE45C;

        ctx.getMatrices().pushMatrix();
        if (Math.abs(scale - 1.0f) > 0.005f) {
            ctx.getMatrices().translate(cx, by + boxH / 2.0f);
            ctx.getMatrices().scale(scale, scale);
            ctx.getMatrices().translate(-cx, -(by + boxH / 2.0f));
        }

        // Sleek dark amber-obsidian glass backdrop + double wing border
        ctx.fill(bx, by, bx + boxW, by + boxH, (bgAlpha << 24) | 0x160C06);
        ctx.fill(bx, by, bx + boxW, by + 2, goldBorder);
        ctx.fill(bx, by + boxH - 2, bx + boxW, by + boxH, orangeAccent);
        ctx.fill(bx, by, bx + 3, by + boxH, goldBorder);
        ctx.fill(bx + boxW - 3, by, bx + boxW, by + boxH, goldBorder);

        ctx.drawText(mc.textRenderer, msg, cx - tw / 2, by + 6, textCol, true);
        ctx.getMatrices().popMatrix();
    }

    /** Renders animated center Fighter-Jet Hit Marker (×) + 3D-projected floating damage numbers! */
    private void renderHitEffects2D(DrawContext ctx, int sw, int sh) {
        long now = System.currentTimeMillis();
        int cx = sw / 2;
        int cy = sh / 2;
        double scaleFac = mc.getWindow().getScaleFactor();

        // 1) Animated Center Hit Marker (×) for 280ms after landing a hit
        long hitAge = now - lastHitMarkerMs;
        if (lastHitMarkerMs > 0L && hitAge >= 0L && hitAge < 280L) {
            float t = hitAge / 280.0f;
            float alphaF = 1.0f - t * t;
            int alpha = MathHelper.clamp((int) (alphaF * 255.0f), 16, 255);
            boolean heavy = lastHitMarkerDmg >= 10.0f;
            Color hmCol = heavy ? new Color(255, 215, 55, alpha) : new Color(255, 58, 72, alpha);

            double gap = (4.5 + (1.0 - t) * 4.0) * scaleFac;
            double len = (6.5 + (heavy ? 2.5 : 0.0)) * scaleFac;
            double fcx = cx * scaleFac;
            double fcy = cy * scaleFac;

            Renderer2D.COLOR.begin();
            for (double off = -0.6; off <= 0.6; off += 0.6) {
                // 4 diagonal ticks around center crosshair
                Renderer2D.COLOR.line(fcx - gap + off, fcy - gap, fcx - gap - len + off, fcy - gap - len, hmCol);
                Renderer2D.COLOR.line(fcx + gap + off, fcy - gap, fcx + gap + len + off, fcy - gap - len, hmCol);
                Renderer2D.COLOR.line(fcx - gap + off, fcy + gap, fcx - gap - len + off, fcy + gap + len, hmCol);
                Renderer2D.COLOR.line(fcx + gap + off, fcy + gap, fcx + gap + len + off, fcy + gap + len, hmCol);
            }
            Renderer2D.COLOR.render();

            if (lastHitMarkerDmg >= 0.5f) {
                String cDmg = String.format(Locale.ROOT, "-%.1f", lastHitMarkerDmg);
                int cCol = heavy ? ((alpha << 24) | 0x00FFD84A) : ((alpha << 24) | 0x00FF5266);
                ctx.drawText(mc.textRenderer, cDmg, cx + 14, cy - 12, cCol, true);
            }
        }

        // 2) On-Screen 2D Damage Readout Stack (right next to crosshair — always readable even at 50 m/s fly-by!)
        var it = damagePopups.iterator();
        java.util.List<DamagePopup> activePops = new java.util.ArrayList<>();
        while (it.hasNext()) {
            DamagePopup p = it.next();
            long age = now - p.createdMs;
            if (age < 0L || age >= 1500L) {
                it.remove();
            } else {
                activePops.add(p);
            }
        }
        int shown = 0;
        for (int i = activePops.size() - 1; i >= 0 && shown < 4; i--) {
            DamagePopup p = activePops.get(i);
            long age = now - p.createdMs;
            float prog = age / 1500.0f;
            float alphaF = age < 100L ? (age / 100.0f) : (prog > 0.68f ? MathHelper.clamp((1.0f - prog) / 0.32f, 0.0f, 1.0f) : 1.0f);
            int alpha = MathHelper.clamp((int) (alphaF * 255.0f), 14, 255);
            int bgAlpha = MathHelper.clamp((int) (alphaF * 165.0f), 10, 170);

            boolean heavy = p.damage >= 10.0f;
            String txt = p.damage >= 0.5f
                ? String.format(Locale.ROOT, (heavy ? "✦ 暴击伤害 -%.1f ♥" : "▸ 命中伤害 -%.1f ♥"), p.damage)
                : "▸ 命中目标!";
            int tw = mc.textRenderer.getWidth(txt);
            int bx = cx + 18;
            int by = cy - 18 - shown * 14 - (int) Math.round(prog * 8.0f);
            int col = heavy ? ((alpha << 24) | 0x00FFD84A) : ((alpha << 24) | 0x00FF5868);

            ctx.fill(bx - 4, by - 2, bx + tw + 4, by + 10, (bgAlpha << 24) | 0x0C1018);
            ctx.fill(bx - 4, by - 2, bx - 2, by + 10, col);
            ctx.drawText(mc.textRenderer, txt, bx, by, col, true);
            shown++;
        }
    }

    /** Iron-Man / J.A.R.V.I.S. Hexagonal Honeycomb Boot-Up / Weapons-Hot / Reverse-Retract Ripple Animation (0.00s -> 1.05s). */
    private void renderIronManHoneycombBoot2D(DrawContext ctx, int sw, int sh, long bootAgeMs, boolean orangeCombat, boolean reverseRetract) {
        double scaleFac = mc.getWindow().getScaleFactor();
        double fcx = (sw / 2.0) * scaleFac;
        double fcy = (sh / 2.0) * scaleFac;
        double maxR = Math.hypot(fcx, fcy);

        // Wave expands outward normally, OR collapses inward from edges to center when exiting Combat-Orange mode!
        float prog = MathHelper.clamp(bootAgeMs / 920.0f, 0.0f, 1.0f);
        double waveR = reverseRetract ? ((1.0 - prog) * (maxR * 1.18)) : (prog * (maxR * 1.25));
        double bandHalfW = maxR * 0.26; // Glowing honeycomb wave band thickness

        double hexR = 22.0 * scaleFac;
        double dxStep = hexR * 1.5;
        double dyStep = hexR * Math.sqrt(3.0);

        int cols = (int) Math.ceil((sw * scaleFac) / dxStep) + 2;
        int rows = (int) Math.ceil((sh * scaleFac) / dyStep) + 2;

        // Global fade-out at the very end so it dissolves cleanly
        float globalFade = bootAgeMs > 760L ? MathHelper.clamp((1050.0f - bootAgeMs) / 290.0f, 0.0f, 1.0f) : 1.0f;

        Renderer2D.COLOR.begin();
        for (int c = -1; c <= cols; c++) {
            double hx = c * dxStep;
            double yOff = ((c & 1) != 0) ? (dyStep * 0.5) : 0.0;
            for (int r = -1; r <= rows; r++) {
                double hy = r * dyStep + yOff;
                double dist = Math.hypot(hx - fcx, hy - fcy);
                double delta = Math.abs(dist - waveR);
                if (delta > bandHalfW) continue;

                // Brightest right on the wave crest, fading smoothly behind & ahead
                double crest = 1.0 - (delta / bandHalfW);
                double intensity = crest * crest * globalFade;
                int alpha = MathHelper.clamp((int) (intensity * (orangeCombat ? 210.0 : 195.0)), 8, 215);
                int cr, cg, cb;
                if (reverseRetract) {
                    // Smoothly morphs from Combat Orange at outer edge -> Arc-Reactor Cyan as it retracts inward!
                    double coolBlend = MathHelper.clamp(prog * 1.25, 0.0, 1.0);
                    double orR = 255.0, orG = 115.0 + 125.0 * crest, orB = 18.0 + 78.0 * crest;
                    double cyR = 40.0 + 180.0 * crest, cyG = 215.0 + 40.0 * crest, cyB = 255.0;
                    cr = (int) Math.round(orR + (cyR - orR) * coolBlend);
                    cg = (int) Math.round(orG + (cyG - orG) * coolBlend);
                    cb = (int) Math.round(orB + (cyB - orB) * coolBlend);
                } else if (orangeCombat) {
                    cr = 255;
                    cg = (int) (115 + 125 * crest);
                    cb = (int) (18 + 78 * crest);
                } else {
                    cr = (int) (40 + 180 * crest);
                    cg = (int) (215 + 40 * crest);
                    cb = 255;
                }
                Color hexCol = new Color(cr, cg, cb, alpha);

                // Draw the 6 edges of this regular hexagon
                double prevX = hx + hexR;
                double prevY = hy;
                for (int k = 1; k <= 6; k++) {
                    double a = k * (Math.PI / 3.0);
                    double nx = hx + Math.cos(a) * hexR;
                    double ny = hy + Math.sin(a) * hexR;
                    Renderer2D.COLOR.line(prevX, prevY, nx, ny, hexCol);
                    prevX = nx;
                    prevY = ny;
                }
            }
        }

        // Central spinning Arc-Reactor segmented ring (expands on boot/weapons-hot, contracts & winds down on retract!)
        if (bootAgeMs < 680L) {
            float rt = bootAgeMs / 680.0f;
            float rEase = 1.0f - (1.0f - rt) * (1.0f - rt);
            double ringR = reverseRetract
                ? ((52.0 - 38.0 * rEase) * scaleFac)
                : ((16.0 + 34.0 * rEase) * scaleFac);
            double spin = reverseRetract ? (-rt * Math.PI * 1.6) : (rt * Math.PI * 1.4);
            int rAlpha = MathHelper.clamp((int) ((1.0f - rt) * 235.0f), 14, 240);
            Color ringCol;
            if (reverseRetract) {
                int rr = (int) Math.round(255 + (90 - 255) * rt);
                int rg = (int) Math.round(165 + (245 - 165) * rt);
                int rb = (int) Math.round(45 + (255 - 45) * rt);
                ringCol = new Color(rr, rg, rb, rAlpha);
            } else {
                ringCol = orangeCombat ? new Color(255, 178, 45, rAlpha) : new Color(90, 245, 255, rAlpha);
            }
            int segs = 24;
            for (int i = 0; i < segs; i++) {
                if (i % 4 == 3) continue; // Segmented Iron-Man HUD arc gaps
                double a1 = spin + (2.0 * Math.PI * i) / segs;
                double a2 = spin + (2.0 * Math.PI * (i + 1)) / segs;
                Renderer2D.COLOR.line(
                    fcx + Math.cos(a1) * ringR, fcy + Math.sin(a1) * ringR,
                    fcx + Math.cos(a2) * ringR, fcy + Math.sin(a2) * ringR,
                    ringCol
                );
            }
            if (orangeCombat || reverseRetract) {
                // Extra counter-spinning inner ring
                double innerRingR = reverseRetract
                    ? ((31.0 - 21.0 * rEase) * scaleFac)
                    : ((10.0 + 21.0 * rEase) * scaleFac);
                double spin2 = reverseRetract ? (rt * Math.PI * 2.0) : (-rt * Math.PI * 2.0);
                Color innerRingCol = reverseRetract ? new Color(80, 225, 255, rAlpha) : new Color(255, 88, 38, rAlpha);
                for (int i = 0; i < 16; i++) {
                    if (i % 2 == 1) continue;
                    double a1 = spin2 + (2.0 * Math.PI * i) / 16;
                    double a2 = spin2 + (2.0 * Math.PI * (i + 1)) / 16;
                    Renderer2D.COLOR.line(
                        fcx + Math.cos(a1) * innerRingR, fcy + Math.sin(a1) * innerRingR,
                        fcx + Math.cos(a2) * innerRingR, fcy + Math.sin(a2) * innerRingR,
                        innerRingCol
                    );
                }
            }
        }
        Renderer2D.COLOR.render();

        // Crisp J.A.R.V.I.S. / Iron-Man Boot-Up / Retract Progress Text
        float txtFade = bootAgeMs > 740L ? MathHelper.clamp((1050.0f - bootAgeMs) / 310.0f, 0.0f, 1.0f) : 1.0f;
        int txtAlpha = MathHelper.clamp((int) (txtFade * 255.0f), 16, 255);
        int pct = MathHelper.clamp((int) Math.round((bootAgeMs / 520.0) * 100.0), 0, 100);
        String bootTxt;
        int txtRgb;
        if (reverseRetract) {
            bootTxt = pct < 100
                ? String.format(Locale.ROOT, "◈ 武器火控撤收中... %d%% ◈", pct)
                : "◈ CRUISE MODE · 巡航模式已恢复 ◈";
            txtRgb = 0x0060F8FF;
        } else if (orangeCombat) {
            bootTxt = pct < 100
                ? String.format(Locale.ROOT, "◈ 武器火控蜂巢加载中... %d%% ◈", pct)
                : "◈ WEAPONS HOT · 敌方锁定模式就绪 ◈";
            txtRgb = 0x00FFB838;
        } else {
            bootTxt = pct < 100
                ? String.format(Locale.ROOT, "◈ 座舱初始化中... %d%% ◈", pct)
                : "◈ HUD ONLINE · 战机系统上线 ◈";
            txtRgb = 0x0060F8FF;
        }
        int bw = mc.textRenderer.getWidth(bootTxt);
        ctx.drawText(mc.textRenderer, bootTxt, sw / 2 - bw / 2, sh / 2 - 24, (txtAlpha << 24) | txtRgb, true);
    }

    /** Distinct Avionics Horizontal Visor-Collapse Power-Down Animation on Landing (completely different from Honeycomb!).
     *  - Phase 1 (0.00s -> 0.48s): Dual glowing top & bottom shutter scanlines sweep inward to center horizon
     *  - Phase 2 (0.48s -> 0.90s): Center horizon line collapses horizontally into a bright power-off spark & fades out
     */
    private void renderLandingShutdown2D(DrawContext ctx, int sw, int sh, long landAgeMs) {
        int cx = sw / 2;
        int cy = sh / 2;
        boolean combatOrange = isCombatOrangeActive();

        int rCol = combatOrange ? 255 : 130;
        int gCol = combatOrange ? 170 : 225;
        int bCol = combatOrange ? 65 : 255;

        if (landAgeMs < 480L) {
            // Phase 1: Dual top/bottom horizontal visor shutters closing toward center horizon
            float t = landAgeMs / 480.0f;
            float ease = t * t * (3.0f - 2.0f * t);
            int halfGap = (int) Math.round((sh / 2.0) * (1.0 - ease));
            int topY = cy - halfGap;
            int botY = cy + halfGap;

            int lineAlpha = MathHelper.clamp((int) (220 * (0.45f + 0.55f * t)), 30, 235);
            int trailAlpha = MathHelper.clamp((int) (75 * (1.0f - 0.35f * t)), 12, 85);
            int lineCol = (lineAlpha << 24) | (rCol << 16) | (gCol << 8) | bCol;
            int trailCol = (trailAlpha << 24) | (rCol << 16) | (gCol << 8) | bCol;

            // Subtle closing scan bands + crisp leading scanlines
            ctx.fill(0, Math.max(0, topY - 8), sw, topY, trailCol);
            ctx.fill(0, topY, sw, topY + 2, lineCol);
            ctx.fill(0, botY - 1, sw, botY + 1, lineCol);
            ctx.fill(0, botY + 1, sw, Math.min(sh, botY + 9), trailCol);

            // Crisp side corner bracket markers tracking the closing shutters
            int mLen = 22;
            ctx.fill(14, topY, 14 + mLen, topY + 2, 0xFFFFFFFF);
            ctx.fill(sw - 14 - mLen, topY, sw - 14, topY + 2, 0xFFFFFFFF);
            ctx.fill(14, botY - 1, 14 + mLen, botY + 1, 0xFFFFFFFF);
            ctx.fill(sw - 14 - mLen, botY - 1, sw - 14, botY + 1, 0xFFFFFFFF);
        } else {
            // Phase 2: Horizon line collapses horizontally from left & right edges into a bright center spark!
            float t = MathHelper.clamp((landAgeMs - 480.0f) / 420.0f, 0.0f, 1.0f);
            float ease = 1.0f - (1.0f - t) * (1.0f - t) * (1.0f - t);
            int halfW = (int) Math.round((sw / 2.0) * (1.0 - ease));
            int alpha = MathHelper.clamp((int) ((1.0f - t) * 255.0f), 14, 255);
            int coreCol = (alpha << 24) | 0x00FFFFFF;
            int glowCol = (Math.max(12, alpha * 2 / 3) << 24) | (rCol << 16) | (gCol << 8) | bCol;

            if (halfW > 1) {
                ctx.fill(cx - halfW, cy - 2, cx + halfW, cy + 2, glowCol);
                ctx.fill(cx - halfW, cy - 1, cx + halfW, cy + 1, coreCol);
            }
            // Bright center power-off spark diamond
            int sparkR = Math.max(1, (int) Math.round(6.0 * (1.0 - t)));
            ctx.fill(cx - sparkR, cy - 1, cx + sparkR + 1, cy + 2, coreCol);
            ctx.fill(cx - 1, cy - sparkR, cx + 2, cy + sparkR + 1, coreCol);
        }

        // Shutdown status text
        float txtFade = landAgeMs > 620L ? MathHelper.clamp((900.0f - landAgeMs) / 280.0f, 0.0f, 1.0f) : 1.0f;
        int txtAlpha = MathHelper.clamp((int) (txtFade * 255.0f), 16, 255);
        String txt = landAgeMs < 480L ? "◈ 战机系统关机中... ◈" : "◈ TOUCHDOWN · 座舱已待机 ◈";
        int tw = mc.textRenderer.getWidth(txt);
        int txtRgb = (rCol << 16) | (gCol << 8) | bCol;
        ctx.drawText(mc.textRenderer, txt, cx - tw / 2, cy - 20, (txtAlpha << 24) | txtRgb, true);
    }

    private static int hsvToArgb(float h, float s, float v, int alpha) {
        float hh = ((h % 1.0f) + 1.0f) % 1.0f * 6.0f;
        int sector = (int) Math.floor(hh);
        float f = hh - sector;
        float p = v * (1.0f - s);
        float q = v * (1.0f - s * f);
        float t = v * (1.0f - s * (1.0f - f));
        float r, g, b;
        switch (sector % 6) {
            case 0 -> { r = v; g = t; b = p; }
            case 1 -> { r = q; g = v; b = p; }
            case 2 -> { r = p; g = v; b = t; }
            case 3 -> { r = p; g = q; b = v; }
            case 4 -> { r = t; g = p; b = v; }
            default -> { r = v; g = p; b = q; }
        }
        int ir = MathHelper.clamp((int) (r * 255.0f), 0, 255);
        int ig = MathHelper.clamp((int) (g * 255.0f), 0, 255);
        int ib = MathHelper.clamp((int) (b * 255.0f), 0, 255);
        return ((alpha & 0xFF) << 24) | (ir << 16) | (ig << 8) | ib;
    }
}
